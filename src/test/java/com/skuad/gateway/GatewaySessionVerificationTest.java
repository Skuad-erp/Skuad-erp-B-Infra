package com.skuad.gateway;

import com.skuad.gateway.global.security.SessionVerificationClient;
import com.skuad.gateway.support.TestAuthServer;
import com.skuad.gateway.support.TestAuthServer.RecordedRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.ReactiveOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.ReactiveOAuth2AuthorizedClientService;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;
import reactor.test.StepVerifier;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;

// 보호 요청의 로그인 세션 확인과 Gateway 백엔드 서비스 토큰 발급 및 재사용 검증
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "CORS_ALLOWED_ORIGINS="
)
@ExtendWith(OutputCaptureExtension.class)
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

    // 서비스 토큰 관리자 (세션 확인에 사용하는 실제 Gateway 빈)
    @Autowired
    private ReactiveOAuth2AuthorizedClientManager authorizedClientManager;

    // 로그인 세션 확인 클라이언트 (동시 발급 후 요청별 세션 확인에 사용)
    @Autowired
    private SessionVerificationClient sessionVerificationClient;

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

    // 토큰이 없거나 갱신이 필요한 상태에서 동시 요청 100건의 발급 결과 공유
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("동시 요청 100건의 서비스 토큰 발급 또는 갱신 1회")
    void 동시_요청_100건의_서비스_토큰_발급_또는_갱신_1회(boolean renew) {
        OAuth2AuthorizeRequest request = serviceTokenRequest();
        if (renew) {
            AUTH.setServiceTokenResponse(200, 30);
            assertThat(authorizedClientManager.authorize(request).block(Duration.ofSeconds(8))).isNotNull();
            AUTH.setServiceTokenResponse(200, 300);
            AUTH.tokenRequests().clear();
        }

        AUTH.setServiceTokenDelay(Duration.ofMillis(250));
        List<String> tokens = Flux.range(0, 100)
                .flatMap(index -> authorizedClientManager.authorize(request), 100)
                .map(authorized -> authorized.getAccessToken().getTokenValue())
                .collectList()
                .block(Duration.ofSeconds(8));

        assertThat(AUTH.tokenRequests()).hasSize(1);
        assertThat(tokens).hasSize(100).containsOnly(renew ? "service-token-2" : "service-token-1");
    }

    // 같은 등록 ID로 들어온 서로 다른 호출 주체의 발급 결과 분리
    @Test
    @DisplayName("같은 등록 ID의 다른 호출 주체는 발급 결과 분리")
    void 같은_등록_ID의_다른_호출_주체는_발급_결과_분리() {
        AUTH.setServiceTokenDelay(Duration.ofMillis(150));
        OAuth2AuthorizeRequest otherRequest = OAuth2AuthorizeRequest.withClientRegistrationId("user-auth")
                .principal("other-gateway")
                .build();

        List<String> tokens = Flux.just(serviceTokenRequest(), otherRequest)
                .flatMap(authorizedClientManager::authorize)
                .map(authorized -> authorized.getAccessToken().getTokenValue())
                .collectList()
                .block(Duration.ofSeconds(8));

        assertThat(AUTH.tokenRequests()).hasSize(2);
        assertThat(tokens).containsExactlyInAnyOrder("service-token-1", "service-token-2");
    }

    // 동시 발급 결과를 공유한 뒤 세션 ID별 로그인 상태 확인
    @Test
    @DisplayName("공유 발급 성공 후 각 요청의 로그인 세션 확인")
    void 공유_발급_성공_후_각_요청의_로그인_세션_확인() {
        AUTH.setServiceTokenDelay(Duration.ofMillis(150));

        StepVerifier.create(Flux.range(11, 8)
                        .flatMap(sid -> sessionVerificationClient.verify(sid, "BR002")))
                .expectNext(true, true, true, true, true, true, true, true)
                .expectComplete()
                .verify(Duration.ofSeconds(5));

        assertThat(AUTH.tokenRequests()).hasSize(1);
        assertThat(AUTH.sessionRequests())
                .hasSize(8)
                .allSatisfy(request -> assertThat(request.authorization()).containsExactly("Bearer service-token-1"));
        assertThat(AUTH.sessionRequests())
                .extracting(RecordedRequest::body)
                .doesNotHaveDuplicates();
    }

    // 개별 요청의 시간 초과 후에도 공유 발급 완료와 저장된 토큰 재사용
    @Test
    @DisplayName("요청 시간 초과 후 공유 발급 완료 및 기존 토큰 재사용")
    void 요청_시간_초과_후_공유_발급_완료와_토큰_재사용() {
        AUTH.setServiceTokenDelay(Duration.ofMillis(1_600));

        expectSessionServiceUnavailable();
        assertThat(AUTH.sessionRequests()).isEmpty();

        OAuth2AuthorizedClient stored = Flux.interval(Duration.ofMillis(25))
                .concatMap(tick -> authorizedClients.<OAuth2AuthorizedClient>loadAuthorizedClient("user-auth", "gateway"))
                .next()
                .block(Duration.ofSeconds(6));
        assertThat(stored).isNotNull();

        requestProtected(AUTH.token()).expectStatus().isNoContent();

        assertThat(AUTH.tokenRequests()).hasSize(1);
        assertThat(AUTH.sessionRequests())
                .extracting(RecordedRequest::authorization)
                .containsExactly(List.of("Bearer service-token-1"));
    }

    // 첫 실패 신호를 받자마자 요청해도 실패 결과 재사용 없이 재발급
    @Test
    @DisplayName("서비스 토큰 발급 실패 직후 재발급")
    void 서비스_토큰_발급_실패_직후_재발급() {
        OAuth2AuthorizeRequest request = serviceTokenRequest();
        AUTH.setServiceTokenResponse(401, 300);

        StepVerifier.create(authorizedClientManager.authorize(request)
                        .onErrorResume(error -> {
                            AUTH.setServiceTokenResponse(200, 300);
                            return authorizedClientManager.authorize(request);
                        })
                        .map(authorized -> authorized.getAccessToken().getTokenValue()))
                .expectNext("service-token-1")
                .expectComplete()
                .verify(Duration.ofSeconds(8));

        assertThat(AUTH.tokenRequests()).hasSize(2);
    }

    // 공유 발급의 5초 제한 이후 진행 상태 정리와 다음 요청의 정상 처리
    @Test
    @DisplayName("공유 발급 제한 시간 초과 후 재발급")
    void 공유_발급_제한_시간_초과_후_재발급() {
        AUTH.setServiceTokenDelay(Duration.ofSeconds(10));

        StepVerifier.create(authorizedClientManager.authorize(serviceTokenRequest()))
                .expectError(TimeoutException.class)
                .verify(Duration.ofSeconds(8));

        AUTH.setServiceTokenDelay(Duration.ZERO);
        requestProtected(AUTH.token()).expectStatus().isNoContent();

        assertThat(AUTH.tokenRequests()).hasSize(2);
        assertThat(AUTH.sessionRequests())
                .extracting(RecordedRequest::authorization)
                .containsExactly(List.of("Bearer service-token-2"));
    }

    // 요청 ID가 있는 요청은 처리 단계를 순서대로 기록
    @Test
    @DisplayName("요청 ID별 처리 단계 기록")
    void 요청_ID별_처리_단계_기록(CapturedOutput output) {
        requestWithId("trace-1").expectStatus().isNoContent();

        assertThat(output.getOut()).containsSubsequence(
                "requestId=trace-1 stage=RECEIVED",
                "requestId=trace-1 stage=TOKEN_VERIFIED",
                "requestId=trace-1 stage=SESSION_VERIFY_SENT",
                "requestId=trace-1 stage=SESSION_VERIFIED"
        );
    }

    // 요청 ID가 없거나 허용 형식이 아니면 기록 없이 정상 처리
    @Test
    @DisplayName("요청 ID가 없거나 형식이 다른 요청의 기록 생략")
    void 요청_ID가_없거나_형식이_다른_요청의_기록_생략(CapturedOutput output) {
        requestProtected(AUTH.token()).expectStatus().isNoContent();
        requestWithId("trace 2").expectStatus().isNoContent();
        requestWithId("a".repeat(65)).expectStatus().isNoContent();

        assertThat(output.getOut()).doesNotContain("요청 추적");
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

    // 요청 ID를 포함한 보호 API 호출
    private WebTestClient.ResponseSpec requestWithId(String requestId) {
        return client.get().uri(PROTECTED_PATH)
                .headers(headers -> headers.setBearerAuth(AUTH.token()))
                .header("X-Request-ID", requestId)
                .exchange();
    }

    // 세션 확인과 동일한 등록 ID와 호출 주체로 서비스 토큰 요청 구성
    private OAuth2AuthorizeRequest serviceTokenRequest() {
        return OAuth2AuthorizeRequest.withClientRegistrationId("user-auth")
                .principal("gateway")
                .build();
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
