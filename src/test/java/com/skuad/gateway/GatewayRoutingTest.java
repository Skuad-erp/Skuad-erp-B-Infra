package com.skuad.gateway;

import com.skuad.gateway.support.TestAuthServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import java.net.URI;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.assertj.core.api.Assertions.assertThat;

// 서비스별 경로 그룹 라우팅 검증 (대상 서비스는 테스트용 HTTP 서버로 대체)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "CORS_ALLOWED_ORIGINS="
)
class GatewayRoutingTest {

    // 대상 서비스의 404 응답 본문 (Gateway가 변경 없이 전달하는지 확인)
    private static final String NOT_FOUND_BODY =
            "{\"success\":false,\"data\":null,\"error\":{\"code\":\"ENDPOINT_NOT_FOUND\"}}";

    // 대상 서비스가 받은 요청 기록: "서비스 메서드 경로와 쿼리"
    private static final Queue<String> RECEIVED = new ConcurrentLinkedQueue<>();

    // 테스트 User/Auth 인증 서버: Access 토큰 서명, 공개키, 서비스 토큰 발급과 로그인 세션 확인 응답
    private static final TestAuthServer AUTH = new TestAuthServer();

    // 대상 서비스 5개: 서비스 이름별 테스트용 HTTP 서버 (임의 포트)
    private static final Map<String, DisposableServer> SERVICES = Map.of(
            "user-auth", startService("user-auth"),
            "item", startService("item"),
            "inventory", startService("inventory"),
            "procurement", startService("procurement"),
            "sales", startService("sales")
    );

    // Gateway 실행 포트 (RANDOM_PORT)
    @LocalServerPort
    private int port;

    // Gateway 호출 클라이언트
    private WebTestClient client;

    // 테스트 인증 서버 주소와 서비스별 라우트의 대상 주소 등록
    @DynamicPropertySource
    static void serviceUris(DynamicPropertyRegistry registry) {
        AUTH.registerProperties(registry);
        registry.add("USER_AUTH_URI", () -> uri("user-auth"));
        registry.add("ITEM_URI", () -> uri("item"));
        registry.add("INVENTORY_URI", () -> uri("inventory"));
        registry.add("PROCUREMENT_URI", () -> uri("procurement"));
        registry.add("SALES_URI", () -> uri("sales"));
    }

    @AfterAll
    static void stopServices() {
        SERVICES.values().forEach(DisposableServer::disposeNow);
        AUTH.close();
    }

    @BeforeEach
    void setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
        RECEIVED.clear();
    }

    // Path 조건 26개: 조건별 요청이 해당 서비스에 같은 경로로 전달
    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
            "/api/auth/app/login, user-auth",
            "/api/users, user-auth",
            "/api/users/1, user-auth",
            "/api/items, item",
            "/api/items/SKU-001, item",
            "/api/warehouses, inventory",
            "/api/warehouses/1, inventory",
            "/api/tenancies, inventory",
            "/api/tenancies/BR001, inventory",
            "/api/stocks, inventory",
            "/api/stocks/1, inventory",
            "/api/stock-adjustments, inventory",
            "/api/stock-adjustments/1, inventory",
            "/api/stock-movements, inventory",
            "/api/stock-movements/1, inventory",
            "/api/stock-usages, inventory",
            "/api/stock-usages/1, inventory",
            "/api/inventory/dashboard, inventory",
            "/api/vendors, procurement",
            "/api/vendors/1, procurement",
            "/api/purchase-orders, procurement",
            "/api/purchase-orders/1, procurement",
            "/api/procurement/dashboard, procurement",
            "/api/sales-orders, sales",
            "/api/sales-orders/1, sales",
            "/api/sales/dashboard, sales"
    })
    @DisplayName("경로 조건별 대상 서비스 전달")
    void 경로_조건별_대상_서비스_전달(String path, String service) {
        client.get().uri(path)
                .headers(headers -> headers.setBearerAuth(AUTH.token()))
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo(service + " GET " + path);
    }

    // 메서드, 쿼리와 Authorization 헤더를 변경 없이 대상 서비스에 전달
    @Test
    @DisplayName("메서드, 쿼리와 Authorization 헤더의 원형 전달")
    void 메서드_쿼리와_Authorization_헤더의_원형_전달() {
        // 인코딩된 쿼리를 URI 객체로 Gateway에 변형 없이 전송 (객체가 아니라 문자열로 보낼 시 재인코딩으로 인해 %가 %25로 변경)
        URI uri = URI.create("http://localhost:" + port + "/api/users/1/status?reason=a%20b&page=0");
        String token = AUTH.token();
        client.method(HttpMethod.PATCH).uri(uri)
                .headers(headers -> headers.setBearerAuth(token))
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Received-Authorization", "Bearer " + token)
                .expectBody(String.class).isEqualTo("user-auth PATCH /api/users/1/status?reason=a%20b&page=0");
    }

    // 빈 CORS 설정에서 Origin을 포함한 웹 로그인 POST 전달과 CORS 허용 헤더 미포함 검증
    @Test
    @DisplayName("빈 CORS 설정의 웹 로그인 요청 전달")
    void 빈_CORS_설정의_웹_로그인_요청_전달() {
        client.post().uri("/api/auth/web/login")
                .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                .header("X-Client", "web")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS)
                .expectBody(String.class).isEqualTo("user-auth POST /api/auth/web/login");
    }

    // 경로 그룹 안의 404: 대상 서비스의 상태와 본문을 그대로 전달
    @Test
    @DisplayName("대상 서비스가 보낸 404 응답을 그대로 전달")
    void 대상_서비스가_보낸_404_응답을_그대로_전달() {
        client.get().uri("/api/items/missing")
                .headers(headers -> headers.setBearerAuth(AUTH.token()))
                .exchange()
                .expectStatus().isNotFound()
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectBody(String.class).isEqualTo(NOT_FOUND_BODY);
    }

    // 경로 그룹 안의 405: 대상 서비스의 상태와 Allow 헤더를 그대로 전달
    @Test
    @DisplayName("대상 서비스가 보낸 405 응답과 Allow 헤더를 그대로 전달")
    void 대상_서비스가_보낸_405_응답과_Allow_헤더를_그대로_전달() {
        client.delete().uri("/api/auth/app/method-not-allowed")
                .headers(headers -> headers.setBearerAuth(AUTH.token()))
                .exchange()
                .expectStatus().isEqualTo(405)
                .expectHeader().valueEquals(HttpHeaders.ALLOW, "POST");
    }

    // 대시보드는 정확한 경로만 등록: 하위 경로는 대상 서비스에 전달하지 않음
    @Test
    @DisplayName("대시보드 하위 경로의 미전달")
    void 대시보드_하위_경로의_미전달() {
        client.get().uri("/api/inventory/dashboard/extra")
                .exchange()
                .expectStatus().isNotFound();

        assertThat(RECEIVED).isEmpty();
    }

    // 테스트용 대상 서비스: 받은 요청을 기록하고 경로에 따라 200, 404 또는 405 응답
    private static DisposableServer startService(String service) {
        return HttpServer.create()
                .port(0)
                .handle((request, response) -> {
                    RECEIVED.add(service + " " + request.method().name() + " " + request.uri());
                    if (request.uri().endsWith("/missing")) {
                        return response.status(404)
                                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                                .sendString(Mono.just(NOT_FOUND_BODY));
                    }
                    if (request.uri().endsWith("/method-not-allowed")) {
                        return response.status(405)
                                .header(HttpHeaders.ALLOW, "POST")
                                .send();
                    }
                    String authorization = request.requestHeaders().get(HttpHeaders.AUTHORIZATION, "");
                    return response.header("X-Received-Authorization", authorization)
                            .sendString(Mono.just(service + " " + request.method().name() + " " + request.uri()));
                })
                .bindNow();
    }

    // 테스트용 대상 서비스의 주소
    private static String uri(String service) {
        return "http://localhost:" + SERVICES.get(service).port();
    }
}
