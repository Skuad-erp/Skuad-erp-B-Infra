package com.skuad.gateway;

import com.skuad.gateway.support.TestAuthServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import java.math.BigInteger;
import java.time.Instant;
import java.util.Date;
import java.util.stream.Stream;

// 서명된 Access 토큰과 실제 JWKS 조회를 사용하는 Gateway 인증 검증
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "CORS_ALLOWED_ORIGINS="
)
class GatewayAuthenticationTest {

    // ACTIVE 계정에 허용되는 보호 경로
    private static final String PROTECTED_PATH = "/api/users";

    // 테스트 User/Auth 인증 서버: Access 토큰 서명, 공개키, 서비스 토큰 발급과 로그인 세션 확인 응답
    private static final TestAuthServer AUTH = new TestAuthServer();

    // 대상 서비스: 요청을 전달받은 경우만 204 응답
    private static final DisposableServer UPSTREAM = HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .handle((request, response) -> response.status(204).send())
            .bindNow();

    // Gateway 실행 포트 (RANDOM_PORT)
    @LocalServerPort
    private int port;

    // Gateway 호출 클라이언트
    private WebTestClient client;

    // 테스트 인증 서버 주소와 User/Auth 라우트의 대상 주소 등록
    @DynamicPropertySource
    static void serviceUris(DynamicPropertyRegistry registry) {
        AUTH.registerProperties(registry);
        registry.add("USER_AUTH_URI", () -> "http://127.0.0.1:" + UPSTREAM.port());
    }

    @AfterAll
    static void stopServices() {
        UPSTREAM.disposeNow();
        AUTH.close();
    }

    @BeforeEach
    void setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
    }

    // 유효 토큰으로 요청한 이후에도 토큰이 없는 별도 요청은 401 반환
    @Test
    @DisplayName("정상 인증 이후에도 요청마다 Access 토큰 검사")
    void 정상_인증_이후에도_요청마다_Access_토큰_검사() {
        requestProtected(AUTH.token())
                .expectStatus().isNoContent()
                .expectHeader().doesNotExist(HttpHeaders.SET_COOKIE);

        client.get().uri(PROTECTED_PATH)
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                .expectBody()
                .jsonPath("$.error.code").isEqualTo("AUTH_ACCESS_TOKEN_INVALID");
    }

    // 무효한 토큰의 공통 401 응답과 invalid_token 인증 헤더 검증
    @ParameterizedTest
    @ValueSource(strings = {
            "토큰 형식",
            "서명",
            "만료",
            "발급자",
            "client_id",
            "iat 누락",
            "sub 자료형",
            "미등록 키"
    })
    @DisplayName("무효한 Access 토큰의 공통 401 응답")
    void 무효한_Access_토큰의_공통_401_응답(String reason) {
        String token = switch (reason) {
            // Bearer 헤더에서 추출할 수 있지만 JWT로 해석할 수 없는 값
            case "토큰 형식" -> "malformed";
            case "서명" -> AUTH.tokenWithWrongSignature();
            case "만료" -> AUTH.token(
                    claims -> claims
                            .issueTime(Date.from(Instant.now().minusSeconds(3_600)))
                            .expirationTime(Date.from(Instant.now().minusSeconds(120))),
                    TestAuthServer.KEY_ID
            );
            case "발급자" -> AUTH.token(claims -> claims.issuer("http://other-issuer:8080"), TestAuthServer.KEY_ID);
            case "client_id" -> AUTH.token(claims -> claims.claim("client_id", "gateway"), TestAuthServer.KEY_ID);
            case "iat 누락" -> AUTH.tokenWithout("iat");
            case "sub 자료형" -> AUTH.token(claims -> claims.claim("sub", 123), TestAuthServer.KEY_ID);
            case "미등록 키" -> AUTH.token(claims -> {}, "unknown-key");
            default -> throw new IllegalArgumentException(reason);
        };
        expectInvalidToken(token);
    }

    // 세션 ID의 허용 범위와 잘못된 자료형 및 누락 사례
    static Stream<Arguments> sessionIds() {
        return Stream.of(
                Arguments.of("양의 정수", 1L, true),
                Arguments.of("0", 0, false),
                Arguments.of("음수", -1, false),
                Arguments.of("소수", 1.5, false),
                Arguments.of("숫자 문자열", "1", false),
                Arguments.of("null", null, false),
                Arguments.of("누락", null, false),
                Arguments.of("int64 범위 초과", BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE), false)
        );
    }

    // 세션 확인 API에서 사용할 수 있는 양의 int64 세션 ID만 허용
    @ParameterizedTest(name = "{0}")
    @MethodSource("sessionIds")
    @DisplayName("세션 ID 자료형과 양의 int64 범위 검증")
    void 세션_ID_자료형과_양의_int64_범위_검증(String scenario, Object sid, boolean valid) {
        String token = "누락".equals(scenario)
                ? AUTH.tokenWithout("sid")
                : AUTH.token(claims -> claims.claim("sid", sid), TestAuthServer.KEY_ID);

        if (valid) {
            requestProtected(token).expectStatus().isNoContent();
        } else {
            expectInvalidToken(token);
        }
    }

    // 로그아웃과 비밀번호 변경은 PENDING 계정도 호출 가능
    @ParameterizedTest
    @CsvSource({
            "POST, /api/auth/app/logout",
            "POST, /api/auth/web/logout",
            "PATCH, /api/auth/app/password",
            "PATCH, /api/auth/web/password"
    })
    @DisplayName("PENDING 계정의 허용 경로 전달")
    void PENDING_계정의_허용_경로_전달(HttpMethod method, String path) {
        String token = AUTH.token(claims -> claims.claim("status", "PENDING"), TestAuthServer.KEY_ID);
        client.method(method).uri(path)
                .headers(headers -> headers.setBearerAuth(token))
                .exchange()
                .expectStatus().isNoContent();
    }

    // PENDING 계정의 일반 보호 API 요청 차단과 공통 403 응답
    @Test
    @DisplayName("PENDING 계정의 보호 API 접근 제한")
    void PENDING_계정의_보호_API_접근_제한() {
        String token = AUTH.token(claims -> claims.claim("status", "PENDING"), TestAuthServer.KEY_ID);
        requestProtected(token)
                .expectStatus().isForbidden()
                .expectBody()
                .jsonPath("$.error.code").isEqualTo("AUTH_PASSWORD_CHANGE_REQUIRED");
    }

    // 로그인과 재발급 POST의 Bearer 토큰 추출 생략, 같은 경로의 GET 인증 요구 검증
    @ParameterizedTest
    @ValueSource(strings = {
            "/api/auth/app/login",
            "/api/auth/app/refresh",
            "/api/auth/web/login",
            "/api/auth/web/refresh"
    })
    @DisplayName("공개 POST의 Bearer 무시와 같은 경로의 GET 인증 요구")
    void 공개_POST의_Bearer_무시와_같은_경로의_GET_인증_요구(String path) {
        client.post().uri(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer malformed token")
                .exchange()
                .expectStatus().isNoContent();

        client.get().uri(path)
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
    }

    // 미등록 경로와 미공개 운영 경로는 Bearer 값과 관계없이 404 응답
    @ParameterizedTest
    @ValueSource(strings = {"/unknown/path", "/internal/auth/sessions/verify", "/oauth2/jwks", "/actuator/info"})
    @DisplayName("미등록 경로와 미공개 경로의 잘못된 Bearer 요청 404")
    void 미등록_경로와_미공개_경로의_잘못된_Bearer_요청_404(String path) {
        client.get().uri(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer malformed token")
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.error.code").isEqualTo("ENDPOINT_NOT_FOUND");
    }

    // 캐시된 공개키로 검증 성공, 캐시에 없는 공개키의 JWKS 조회 실패 시 503 검증
    @ParameterizedTest
    @CsvSource({"503,", "404,", "200,not a JWK Set"})
    @DisplayName("캐시된 공개키 사용과 JWKS 조회 장애의 공통 503 응답")
    void 캐시된_공개키_사용과_JWKS_조회_장애의_공통_503_응답(int status, String body) {
        String cachedToken = AUTH.token();
        requestProtected(cachedToken).expectStatus().isNoContent();

        AUTH.setJwksResponse(status, body);
        try {
            requestProtected(cachedToken).expectStatus().isNoContent();

            String uncachedToken = AUTH.token(claims -> {}, "uncached-key");
            requestProtected(uncachedToken)
                    .expectStatus().isEqualTo(503)
                    .expectHeader().doesNotExist(HttpHeaders.WWW_AUTHENTICATE)
                    .expectBody()
                    .jsonPath("$.error.code").isEqualTo("GATEWAY_SERVICE_UNAVAILABLE");
        } finally {
            AUTH.setJwksResponse(200, null);
        }
    }

    // Bearer 헤더를 포함한 보호 API 호출
    private WebTestClient.ResponseSpec requestProtected(String token) {
        return client.get().uri(PROTECTED_PATH)
                .headers(headers -> headers.setBearerAuth(token))
                .exchange();
    }

    // 무효 토큰의 공통 오류 코드와 인증 헤더 검증
    private void expectInvalidToken(String token) {
        requestProtected(token)
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"")
                .expectBody()
                .jsonPath("$.error.code").isEqualTo("AUTH_ACCESS_TOKEN_INVALID");
    }
}
