package com.skuad.gateway;

import com.skuad.gateway.global.config.SecurityConfig;
import com.skuad.gateway.global.security.SecurityExceptionHandler;
import com.skuad.gateway.global.security.SessionVerificationClient;
import com.skuad.gateway.support.TestAuthServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

// 등록 경로의 CORS 허용과 외부 미공개 경로 차단 검증
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "CORS_ALLOWED_ORIGINS=http://localhost:5173, https://web.example.test"
)
class GatewayCorsTest {

    // 허용된 로컬 웹 Origin
    private static final String WEB_ORIGIN = "http://localhost:5173";

    // 사용자 인증이 필요한 웹 로그아웃 경로
    private static final String LOGOUT_PATH = "/api/auth/web/logout";

    // 테스트 User/Auth 인증 서버: Access 토큰 서명, 공개키, 서비스 토큰 발급과 로그인 세션 확인 응답
    private static final TestAuthServer AUTH = new TestAuthServer();

    // 대상 서비스가 받은 요청의 HTTP 메서드 기록
    private static final Queue<String> RECEIVED = new ConcurrentLinkedQueue<>();

    // 테스트용 User/Auth 서버: 응답의 인증 헤더와 CORS 노출 설정 검증
    private static final DisposableServer USER_AUTH = HttpServer.create()
            .port(0)
            .handle((request, response) -> {
                RECEIVED.add(request.method().name());
                return response.status(401)
                        .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                        .send();
            })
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
        registry.add("USER_AUTH_URI", () -> "http://localhost:" + USER_AUTH.port());
    }

    @AfterAll
    static void stopService() {
        USER_AUTH.disposeNow();
        AUTH.close();
    }

    @BeforeEach
    void setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
        RECEIVED.clear();
        AUTH.reset();
    }

    // 쉼표로 구분한 허용 Origin의 사전 요청 처리와 대상 서비스 및 로그인 세션 확인 미호출 검증
    @ParameterizedTest
    @ValueSource(strings = {WEB_ORIGIN, "https://web.example.test"})
    @DisplayName("허용 Origin의 사전 요청 처리와 대상 서비스 미전달")
    void 허용_Origin의_사전_요청_처리와_대상_서비스_미전달(String origin) {
        client.options().uri(LOGOUT_PATH)
                .header(HttpHeaders.ORIGIN, origin)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization, Content-Type, Accept, X-Client")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin)
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true")
                .expectHeader().value(
                        HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS,
                        methods -> assertThat(methods)
                                .contains("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                )
                .expectHeader().value(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, headers ->
                        assertThat(headers).contains("Authorization", "Content-Type", "Accept", "X-Client"));

        assertThat(RECEIVED).isEmpty();
        assertThat(AUTH.sessionRequests()).isEmpty();
    }

    // 대상 서비스의 401과 인증 헤더 전달, 브라우저의 인증 헤더 접근 허용 검증
    @Test
    @DisplayName("실제 요청의 CORS 응답과 인증 헤더 노출")
    void 실제_요청의_CORS_응답과_인증_헤더_노출() {
        client.post().uri(LOGOUT_PATH)
                .headers(headers -> headers.setBearerAuth(AUTH.token()))
                .header(HttpHeaders.ORIGIN, WEB_ORIGIN)
                .header("X-Client", "web")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, WEB_ORIGIN)
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true")
                .expectHeader().value(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, headers ->
                        assertThat(headers).contains("WWW-Authenticate", "Allow"));

        assertThat(RECEIVED).containsExactly("POST");
    }

    // Origin, 메서드, 헤더 중 하나라도 허용 목록에 없으면 사전 요청 거부
    @ParameterizedTest
    @CsvSource({
            "https://other.example.test, POST, X-Client",
            WEB_ORIGIN + ", HEAD, X-Client",
            WEB_ORIGIN + ", POST, X-Unknown"
    })
    @DisplayName("미허용 Origin, 메서드와 헤더의 사전 요청 거부")
    void 미허용_Origin_메서드와_헤더의_사전_요청_거부(String origin, String method, String header) {
        client.options().uri(LOGOUT_PATH)
                .header(HttpHeaders.ORIGIN, origin)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, method)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, header)
                .exchange()
                .expectStatus().isForbidden()
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);

        assertThat(RECEIVED).isEmpty();
    }

    // 허용 Origin을 보낸 일반 요청과 사전 요청의 미공개 경로 및 미등록 경로 404 검증
    @ParameterizedTest
    @ValueSource(strings = {
            "/internal/auth/sessions/verify",
            "/oauth2/jwks",
            "/actuator/health/readiness",
            "/api/inventory/dashboard/extra"
    })
    @DisplayName("외부 미공개 경로와 미등록 경로의 일반 요청 및 사전 요청 차단")
    void 외부_미공개_경로와_미등록_경로의_일반_요청_및_사전_요청_차단(String path) {
        client.get().uri(path)
                .header(HttpHeaders.ORIGIN, WEB_ORIGIN)
                .exchange()
                .expectStatus().isNotFound()
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);

        client.options().uri(path)
                .header(HttpHeaders.ORIGIN, WEB_ORIGIN)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                .exchange()
                .expectStatus().isNotFound()
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)
                .expectBody()
                .jsonPath("$.error.code").isEqualTo("ENDPOINT_NOT_FOUND");

        assertThat(RECEIVED).isEmpty();
    }

    // 허용 Origin에 와일드카드가 있으면 보안 설정의 애플리케이션 컨텍스트 시작 실패
    @Test
    @DisplayName("와일드카드 Origin 설정의 기동 실패")
    void 와일드카드_Origin_설정의_기동_실패() {
        new ReactiveWebApplicationContextRunner()
                .withUserConfiguration(SecurityConfig.class)
                .withBean(RouteLocator.class, () -> Flux::empty)
                .withBean(SecurityExceptionHandler.class, () -> mock(SecurityExceptionHandler.class))
                .withBean(SessionVerificationClient.class, () -> mock(SessionVerificationClient.class))
                .withPropertyValues("app.cors.allowed-origins=" + WEB_ORIGIN + ", *")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure()
                        .hasRootCauseInstanceOf(IllegalStateException.class)
                        .hasRootCauseMessage("CORS_ALLOWED_ORIGINS에는 와일드카드를 사용할 수 없습니다."));
    }
}
