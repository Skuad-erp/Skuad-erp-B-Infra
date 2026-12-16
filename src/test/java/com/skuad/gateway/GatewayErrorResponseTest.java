package com.skuad.gateway;

import com.skuad.gateway.support.TestAuthServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import java.time.Duration;

import static org.hamcrest.Matchers.nullValue;

// Gateway 오류 응답, 미공개 경로, 대상 서비스가 보낸 응답의 전달 검증
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.cloud.gateway.server.webflux.httpclient.response-timeout=1s"
)
@Import(GatewayErrorResponseTest.TestErrorConfig.class)
class GatewayErrorResponseTest {

    // 테스트 대상 서비스: 지연 응답, 응답 전 연결 종료 및 대상 서비스의 503과 504 재현
    private static final DisposableServer UPSTREAM = startUpstream();

    // 테스트 User/Auth 인증 서버: Access 토큰 서명, 공개키, 서비스 토큰 발급과 로그인 세션 확인 응답
    private static final TestAuthServer AUTH = new TestAuthServer();

    // Gateway 실행 포트 (RANDOM_PORT)
    @LocalServerPort
    private int port;

    // Gateway 요청과 오류 응답 검증에 사용할 클라이언트
    private WebTestClient client;

    // 테스트 인증 서버 주소와 라우트의 대상 주소 등록 (Item 테스트 서버, Sales 연결 거부 주소)
    @DynamicPropertySource
    static void serviceUris(DynamicPropertyRegistry registry) {
        AUTH.registerProperties(registry);
        registry.add("ITEM_URI", () -> "http://127.0.0.1:" + UPSTREAM.port());
        String closedUri = closedServiceUri();
        registry.add("SALES_URI", () -> closedUri);
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.disposeNow();
        AUTH.close();
    }

    @BeforeEach
    void setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
    }

    // 미등록 경로와 외부 비공개 경로의 공통 404 및 null 필드 확인
    @ParameterizedTest
    @ValueSource(strings = {
            "/missing",
            "/internal/auth/sessions/verify",
            "/internal/oauth2/token",
            "/oauth2/jwks",
            "/swagger-ui.html",
            "/swagger-ui/index.html",
            "/v3/api-docs",
            "/v3/api-docs/swagger-config",
            "/error",
            "/actuator",
            "/actuator/info",
            "/actuator/health/liveness",
            "/actuator/health/readiness"
    })
    @DisplayName("미등록 경로와 외부 비공개 경로의 공통 404")
    void 미등록_경로와_외부_비공개_경로의_공통_404(String path) {
        expectError(path, 404, "ENDPOINT_NOT_FOUND", "요청한 주소를 찾을 수 없습니다.");
    }

    // 상태 그룹 이름은 허용하고 상세 정보와 구성요소는 외부에 숨김
    @Test
    @DisplayName("Gateway 헬스 체크의 상태와 상세 정보 미노출")
    void Gateway_헬스_체크의_상태와_상세_정보_미노출() {
        client.get().uri("/actuator/health")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("UP")
                .jsonPath("$.groups.length()").isEqualTo(2)
                .jsonPath("$.groups[?(@ == 'liveness')]").isNotEmpty()
                .jsonPath("$.groups[?(@ == 'readiness')]").isNotEmpty()
                .jsonPath("$.details").doesNotHaveJsonPath()
                .jsonPath("$.components").doesNotHaveJsonPath();
    }

    // 연결 거부, 응답 시간 초과와 응답 전 연결 종료의 공통 503 확인
    @ParameterizedTest
    @ValueSource(strings = {"/api/sales-orders", "/api/items/slow", "/api/items/close"})
    @DisplayName("대상 서비스의 연결 거부, 응답 시간 초과와 응답 전 연결 종료의 공통 503")
    void 대상_서비스의_연결_거부_응답_시간_초과와_응답_전_연결_종료의_공통_503(String path) {
        expectError(path, 503, "GATEWAY_SERVICE_UNAVAILABLE", "서비스에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요.");
    }

    // 수신한 백엔드 오류의 상태와 헤더 및 본문 유지 확인
    @ParameterizedTest
    @ValueSource(ints = {503, 504})
    @DisplayName("대상 서비스가 보낸 503과 504 응답을 그대로 전달")
    void 대상_서비스가_보낸_503과_504_응답을_그대로_전달(int upstreamStatus) {
        client.get().uri("/api/items/" + upstreamStatus)
                .headers(headers -> headers.setBearerAuth(AUTH.token()))
                .exchange()
                .expectStatus().isEqualTo(upstreamStatus)
                .expectHeader().valueEquals("X-Test-Upstream", "item")
                .expectBody(String.class).isEqualTo("upstream " + upstreamStatus);
    }

    // 예상하지 못한 Gateway 예외는 기본 안내 문구의 500으로 반환
    @Test
    @DisplayName("Gateway 내부 오류의 공통 500")
    void Gateway_내부_오류의_공통_500() {
        expectError("/test-gateway-error", 500, "INTERNAL_SERVER_ERROR", "서버 오류가 발생했습니다.");
    }

    // 오류 코드와 안내 문구 및 공통 null 필드 확인
    private void expectError(String path, int status, String code, String message) {
        WebTestClient.RequestHeadersSpec<?> request = client.get().uri(path);
        if (status == 503) {
            request.headers(headers -> headers.setBearerAuth(AUTH.token()));
        }
        request
                .exchange()
                .expectStatus().isEqualTo(status)
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectBody()
                .json("""
                        {
                          "success": false,
                          "data": null,
                          "error": {"code": "%s", "message": "%s", "details": null}
                        }
                        """.formatted(code, message), JsonCompareMode.STRICT);
    }

    // 지연 응답, 응답 전 연결 종료와 오류 응답을 재현하는 Item 서버
    private static DisposableServer startUpstream() {
        return HttpServer.create()
                .host("127.0.0.1")
                .port(0)
                .handle((request, response) -> {
                    if (request.uri().endsWith("/slow")) {
                        return Mono.delay(Duration.ofSeconds(3))
                                .then(Mono.defer(() -> response.send().then()));
                    }
                    // 요청 수신 후 응답 헤더를 쓰기 전에 연결 종료
                    if (request.uri().endsWith("/close")) {
                        return response.withConnection(connection -> connection.dispose()).neverComplete();
                    }

                    int status = request.uri().endsWith("/504") ? 504 : 503;
                    return response.status(status)
                            .header(HttpHeaders.CONTENT_TYPE, MediaType.TEXT_PLAIN_VALUE)
                            .header("X-Test-Upstream", "item")
                            .sendString(Mono.just("upstream " + status));
                })
                .bindNow();
    }

    // 임의 포트에 바인딩한 서버를 닫아 연결 거부 경로 구성
    private static String closedServiceUri() {
        DisposableServer server = HttpServer.create().host("127.0.0.1").port(0).bindNow();
        int servicePort = server.port();
        server.disposeNow();
        return "http://127.0.0.1:" + servicePort;
    }

    // 실제 Gateway에서 예상하지 못한 오류를 발생시키는 테스트 설정
    @TestConfiguration(proxyBeanMethods = false)
    static class TestErrorConfig {

        // 지정된 테스트 요청에만 내부 예외 발생
        @Bean
        WebFilter testFailure() {
            return (exchange, chain) -> {
                if (exchange.getRequest().getPath().value().equals("/test-gateway-error")) {
                    return Mono.error(new IllegalStateException("테스트 내부 오류 원인"));
                }
                return chain.filter(exchange);
            };
        }
    }
}
