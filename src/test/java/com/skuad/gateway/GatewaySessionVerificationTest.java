package com.skuad.gateway;

import com.skuad.gateway.support.TestAuthServer;
import com.skuad.gateway.support.TestAuthServer.RecordedRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.client.ReactiveOAuth2AuthorizedClientService;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.assertj.core.api.Assertions.assertThat;

// 보호 요청의 로그인 세션 확인과 Gateway 백엔드 서비스 토큰 발급 및 재사용 검증
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "CORS_ALLOWED_ORIGINS="
)
class GatewaySessionVerificationTest {

    // ACTIVE 계정에 허용되는 보호 경로
    private static final String PROTECTED_PATH = "/api/users";

    // 테스트 User/Auth 인증 서버: Access 토큰 서명, 공개키, 서비스 토큰 발급과 로그인 세션 확인 응답
    private static final TestAuthServer AUTH = new TestAuthServer();

    // 대상 서비스가 받은 요청의 Authorization 헤더 기록
    private static final Queue<String> RECEIVED = new ConcurrentLinkedQueue<>();

    // 대상 서비스: 받은 요청을 기록하고 204 응답
    private static final DisposableServer UPSTREAM = HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .handle((request, response) -> {
                RECEIVED.add(request.requestHeaders().get(HttpHeaders.AUTHORIZATION, ""));
                return response.status(204).send();
            })
            .bindNow();

    // Gateway 실행 포트 (RANDOM_PORT)
    @LocalServerPort
    private int port;

    // 발급된 서비스 토큰 저장소: 테스트마다 저장된 토큰을 지워 발급부터 검증
    @Autowired
    private ReactiveOAuth2AuthorizedClientService authorizedClients;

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
        RECEIVED.clear();
        AUTH.reset();
        authorizedClients.removeAuthorizedClient("user-auth", "gateway").block();
    }

    // 유효 세션의 요청 전달과 토큰 발급, 세션 확인, 대상 서비스 요청의 Authorization 헤더 구분
    @Test
    @DisplayName("유효 세션의 요청 전달과 내부 요청 및 업무 요청의 인증 헤더 구분")
    void 유효_세션의_요청_전달과_내부_요청_및_업무_요청의_인증_헤더_구분() {
        String userToken = AUTH.token();
        requestProtected(userToken).expectStatus().isNoContent();

        // 토큰 발급: HTTP Basic client 인증과 Client Credentials, scope 요청
        RecordedRequest tokenRequest = AUTH.tokenRequests().peek();
        String basic = Base64.getEncoder().encodeToString("gateway:test-gateway-secret".getBytes(StandardCharsets.UTF_8));
        assertThat(tokenRequest.authorization()).containsExactly("Basic " + basic);
        assertThat(tokenRequest.body()).contains("grant_type=client_credentials", "scope=user-auth");

        // 세션 확인: Gateway 서비스 토큰만 담은 Authorization 헤더 하나와 sid, 사번 본문
        RecordedRequest sessionRequest = AUTH.sessionRequests().peek();
        assertThat(sessionRequest.authorization()).containsExactly("Bearer service-token-1");
        assertThat(sessionRequest.body()).contains("\"sid\":1", "\"employeeNumber\":\"BR002\"");

        // 대상 서비스: 원래 사용자 Access 토큰 전달
        assertThat(RECEIVED).containsExactly("Bearer " + userToken);
    }

    // 무효 세션은 무효 Access 토큰과 같은 401 응답, 대상 서비스 미전달
    @Test
    @DisplayName("무효 세션의 공통 401 응답과 요청 미전달")
    void 무효_세션의_공통_401_응답과_요청_미전달() {
        AUTH.setSessionResponse(200, TestAuthServer.INVALID_SESSION);

        requestProtected(AUTH.token())
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"")
                .expectBody()
                .jsonPath("$.error.code").isEqualTo("AUTH_ACCESS_TOKEN_INVALID");

        assertThat(RECEIVED).isEmpty();
    }

    // 서비스 토큰 발급 실패, 세션 확인 API 오류와 잘못된 응답 형식은 503 응답, 대상 서비스 미전달
    @ParameterizedTest
    @ValueSource(strings = {
            "토큰 발급 401",
            "세션 확인 401",
            "세션 확인 500",
            "세션 확인 200 빈 본문",
            "세션 확인 202 유효 세션 본문",
            "valid 누락",
            "valid 문자열",
            "success false"
    })
    @DisplayName("세션 확인 불가의 공통 503 응답과 요청 미전달")
    void 세션_확인_불가의_공통_503_응답과_요청_미전달(String reason) {
        switch (reason) {
            case "토큰 발급 401" -> AUTH.setServiceTokenResponse(401, 300);
            case "세션 확인 401" -> AUTH.setSessionResponse(401, "{\"success\":false,\"data\":null,\"error\":null}");
            case "세션 확인 500" -> AUTH.setSessionResponse(500, "{\"success\":false,\"data\":null,\"error\":null}");
            case "세션 확인 200 빈 본문" -> AUTH.setSessionResponse(200, "");
            case "세션 확인 202 유효 세션 본문" -> AUTH.setSessionResponse(202, TestAuthServer.VALID_SESSION);
            case "valid 누락" -> AUTH.setSessionResponse(200, "{\"success\":true,\"data\":{},\"error\":null}");
            case "valid 문자열" -> AUTH.setSessionResponse(
                    200,
                    "{\"success\":true,\"data\":{\"valid\":\"true\"},\"error\":null}"
            );
            case "success false" -> AUTH.setSessionResponse(
                    200,
                    "{\"success\":false,\"data\":{\"valid\":true},\"error\":null}"
            );
            default -> throw new IllegalArgumentException(reason);
        }

        expectSessionServiceUnavailable();
    }

    // 토큰 발급과 세션 확인이 각각 1초 안이어도 합계가 1초를 넘으면 503 응답
    @Test
    @DisplayName("토큰 발급과 세션 확인 합계 1초 초과의 공통 503 응답")
    void 토큰_발급과_세션_확인_합계_1초_초과의_공통_503_응답() {
        AUTH.setServiceTokenDelay(Duration.ofMillis(600));
        AUTH.setSessionDelay(Duration.ofMillis(600));

        expectSessionServiceUnavailable();

        assertThat(AUTH.tokenRequests()).hasSize(1);
        assertThat(AUTH.sessionRequests()).hasSize(1);
    }

    // 유효한 서비스 토큰은 재사용하고, 만료 60초 전부터는 재발급, 사용자 세션은 요청마다 확인
    @Test
    @DisplayName("서비스 토큰 재사용과 만료 전 재발급 및 요청마다 세션 확인")
    void 서비스_토큰_재사용과_만료_전_재발급_및_요청마다_세션_확인() {
        // 유효기간 30초: 기본 허용 오차 60초 안이라 다음 요청에서 재발급
        AUTH.setServiceTokenResponse(200, 30);
        requestProtected(AUTH.token()).expectStatus().isNoContent();
        requestProtected(AUTH.token()).expectStatus().isNoContent();

        // 유효기간 300초: 재발급 후 다음 요청에서 재사용
        AUTH.setServiceTokenResponse(200, 300);
        requestProtected(AUTH.token()).expectStatus().isNoContent();
        requestProtected(AUTH.token()).expectStatus().isNoContent();

        assertThat(AUTH.tokenRequests()).hasSize(3);
        assertThat(AUTH.sessionRequests())
                .extracting(RecordedRequest::authorization)
                .containsExactly(
                        List.of("Bearer service-token-1"),
                        List.of("Bearer service-token-2"),
                        List.of("Bearer service-token-3"),
                        List.of("Bearer service-token-3")
                );
    }

    // PENDING 계정의 허용 경로도 로그인 세션 확인 후 전달
    @Test
    @DisplayName("PENDING 허용 경로의 세션 확인 후 전달")
    void PENDING_허용_경로의_세션_확인_후_전달() {
        String token = AUTH.token(claims -> claims.claim("status", "PENDING"), TestAuthServer.KEY_ID);
        client.post().uri("/api/auth/web/logout")
                .headers(headers -> headers.setBearerAuth(token))
                .exchange()
                .expectStatus().isNoContent();

        assertThat(AUTH.sessionRequests()).hasSize(1);
    }

    // 공개 로그인, 헬스 체크, 미등록 경로와 PENDING 접근 제한 요청은 세션 확인 미호출
    @Test
    @DisplayName("세션 확인 대상이 아닌 요청의 세션 확인 생략")
    void 세션_확인_대상이_아닌_요청의_세션_확인_생략() {
        client.post().uri("/api/auth/web/login")
                .exchange()
                .expectStatus().isNoContent();

        client.get().uri("/actuator/health")
                .exchange()
                .expectStatus().isOk();

        client.get().uri("/unknown/path")
                .headers(headers -> headers.setBearerAuth(AUTH.token()))
                .exchange()
                .expectStatus().isNotFound();

        requestProtected(AUTH.token(claims -> claims.claim("status", "PENDING"), TestAuthServer.KEY_ID))
                .expectStatus().isForbidden();

        assertThat(AUTH.tokenRequests()).isEmpty();
        assertThat(AUTH.sessionRequests()).isEmpty();
    }

    // Bearer 헤더를 포함한 보호 API 호출
    private WebTestClient.ResponseSpec requestProtected(String token) {
        return client.get().uri(PROTECTED_PATH)
                .headers(headers -> headers.setBearerAuth(token))
                .exchange();
    }

    // 세션 확인 불가의 공통 503 응답과 대상 서비스 미전달 검증
    private void expectSessionServiceUnavailable() {
        requestProtected(AUTH.token())
                .expectStatus().isEqualTo(503)
                .expectHeader().doesNotExist(HttpHeaders.WWW_AUTHENTICATE)
                .expectBody()
                .jsonPath("$.error.code").isEqualTo("AUTH_SESSION_SERVICE_UNAVAILABLE");

        assertThat(RECEIVED).isEmpty();
    }
}
