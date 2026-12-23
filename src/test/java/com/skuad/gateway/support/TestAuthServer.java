package com.skuad.gateway.support;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;
import reactor.netty.http.server.HttpServerRequest;
import reactor.netty.http.server.HttpServerResponse;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

// 테스트용 User/Auth 인증 서버 (Access 토큰 서명, JWKS 공개키, 서비스 토큰 발급과 로그인 세션 확인 응답)
public class TestAuthServer implements AutoCloseable {

    // 테스트 JWT의 발급자
    public static final String ISSUER = "http://user-auth:8080";

    // JWKS에 등록한 테스트용 서명 키의 ID
    public static final String KEY_ID = "gateway-test-key";

    // 유효 세션의 세션 확인 응답 본문
    public static final String VALID_SESSION =
            "{\"success\":true,\"data\":{\"valid\":true,\"expiresAt\":\"2026-12-31T21:00:00+09:00\"},\"error\":null}";

    // 무효 세션의 세션 확인 응답 본문
    public static final String INVALID_SESSION =
            "{\"success\":true,\"data\":{\"valid\":false,\"expiresAt\":null},\"error\":null}";

    // 서비스 토큰 기본 유효기간(초): Gateway가 재사용하는 길이
    private static final long DEFAULT_TOKEN_EXPIRES_IN = 300;

    // 토큰 서명과 JWKS 응답에 사용할 RSA 키
    private final RSAKey key = generateKey();

    // JWKS 응답 상태: 장애 응답 재현에 사용
    private final AtomicInteger jwksStatus = new AtomicInteger(200);

    // JWKS 응답 본문: 지정하지 않으면 테스트용 공개키 반환
    private final AtomicReference<String> jwksBody = new AtomicReference<>();

    // JWKS 응답 지연: 동시 조회와 느린 응답 재현에 사용
    private final AtomicReference<Duration> jwksDelay = new AtomicReference<>(Duration.ZERO);

    // 받은 JWKS 조회 수: 동시 요청의 조회 결과 공유 확인에 사용
    private final AtomicInteger jwksRequests = new AtomicInteger();

    // 서비스 토큰 발급 응답 상태: 발급 실패 재현에 사용
    private final AtomicInteger tokenStatus = new AtomicInteger(200);

    // 발급하는 서비스 토큰의 유효기간(초): 재발급 재현에 사용
    private final AtomicLong tokenExpiresIn = new AtomicLong(DEFAULT_TOKEN_EXPIRES_IN);

    // 서비스 토큰 발급 응답 지연: 전체 대기 시간 제한 재현에 사용
    private final AtomicReference<Duration> tokenDelay = new AtomicReference<>(Duration.ZERO);

    // 발급한 서비스 토큰 수: 토큰 값 구분과 재사용 여부 확인에 사용
    private final AtomicInteger issuedTokens = new AtomicInteger();

    // 세션 확인 응답 상태: 세션 확인 API 오류 재현에 사용
    private final AtomicInteger sessionStatus = new AtomicInteger(200);

    // 세션 확인 응답 본문: 유효, 무효 세션과 잘못된 응답 형식 재현에 사용
    private final AtomicReference<String> sessionBody = new AtomicReference<>(VALID_SESSION);

    // 세션 확인 응답 지연: 전체 대기 시간 제한 재현에 사용
    private final AtomicReference<Duration> sessionDelay = new AtomicReference<>(Duration.ZERO);

    // 받은 서비스 토큰 발급 요청 기록: client 인증 헤더와 요청 본문 확인에 사용
    private final Queue<RecordedRequest> tokenRequests = new ConcurrentLinkedQueue<>();

    // 받은 세션 확인 요청 기록: 서비스 토큰 헤더, 요청 본문과 호출 횟수 확인에 사용
    private final Queue<RecordedRequest> sessionRequests = new ConcurrentLinkedQueue<>();

    // 테스트용 인증 서버 (임의 포트)
    private final DisposableServer server = HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .route(routes -> routes
                    .get("/oauth2/jwks", (request, response) -> jwks(response))
                    .post("/internal/oauth2/token", this::issueServiceToken)
                    .post("/internal/auth/sessions/verify", this::verifySession))
            .bindNow();

    // 받은 요청의 Authorization 헤더 목록과 본문
    public record RecordedRequest(List<String> authorization, String body) {
    }

    // Gateway에 테스트 발급자, JWKS, 서비스 토큰 발급과 세션 확인 주소 등록
    public void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("AUTH_ISSUER_URI", () -> ISSUER);
        registry.add("AUTH_JWKS_URI", () -> url("/oauth2/jwks"));
        registry.add("AUTH_TOKEN_URI", () -> url("/internal/oauth2/token"));
        registry.add("app.auth.session-verify-uri", () -> url("/internal/auth/sessions/verify"));
    }

    // 장애 테스트에서 반환할 JWKS의 HTTP 상태와 본문 지정
    public void setJwksResponse(int status, String body) {
        jwksStatus.set(status);
        jwksBody.set(body);
    }

    // JWKS 응답 지연 지정
    public void setJwksDelay(Duration delay) {
        jwksDelay.set(delay);
    }

    // 받은 JWKS 조회 수 조회
    public int jwksRequests() {
        return jwksRequests.get();
    }

    // 서비스 토큰 발급 응답의 HTTP 상태와 유효기간(초) 지정
    public void setServiceTokenResponse(int status, long expiresIn) {
        tokenStatus.set(status);
        tokenExpiresIn.set(expiresIn);
    }

    // 서비스 토큰 발급 응답 지연 지정
    public void setServiceTokenDelay(Duration delay) {
        tokenDelay.set(delay);
    }

    // 세션 확인 응답의 HTTP 상태와 본문 지정
    public void setSessionResponse(int status, String body) {
        sessionStatus.set(status);
        sessionBody.set(body);
    }

    // 세션 확인 응답 지연 지정
    public void setSessionDelay(Duration delay) {
        sessionDelay.set(delay);
    }

    // 받은 서비스 토큰 발급 요청 기록 조회
    public Queue<RecordedRequest> tokenRequests() {
        return tokenRequests;
    }

    // 받은 세션 확인 요청 기록 조회
    public Queue<RecordedRequest> sessionRequests() {
        return sessionRequests;
    }

    // 응답 설정, 발급 토큰 번호와 요청 기록을 기본 상태로 초기화 (유효 세션, 정상 발급, 지연 없음)
    public void reset() {
        setJwksResponse(200, null);
        setJwksDelay(Duration.ZERO);
        jwksRequests.set(0);
        issuedTokens.set(0);
        setServiceTokenResponse(200, DEFAULT_TOKEN_EXPIRES_IN);
        setServiceTokenDelay(Duration.ZERO);
        setSessionResponse(200, VALID_SESSION);
        setSessionDelay(Duration.ZERO);
        tokenRequests.clear();
        sessionRequests.clear();
    }

    // ACTIVE 계정의 Access 토큰 서명
    public String token() {
        return sign(claims -> {}, KEY_ID, key, null);
    }

    // 지정한 클레임과 키 ID로 테스트 토큰 서명
    public String token(Consumer<JWTClaimsSet.Builder> customize, String kid) {
        return sign(customize, kid, key, null);
    }

    // 지정한 필수 클레임을 제외한 테스트 토큰 서명
    public String tokenWithout(String claim) {
        return sign(claims -> {}, KEY_ID, key, claim);
    }

    // JWKS에 등록된 키 ID로 다른 RSA 키를 사용해 서명 불일치 재현
    public String tokenWithWrongSignature() {
        return sign(claims -> {}, KEY_ID, generateKey(), null);
    }

    // JWKS 조회 수 기록 후 지정한 지연을 두고 응답
    private Mono<Void> jwks(HttpServerResponse response) {
        jwksRequests.incrementAndGet();
        return Mono.delay(jwksDelay.get()).then(Mono.defer(() -> respondJwks(response)));
    }

    // JWKS 공개키 응답 (지정한 장애 상태가 있으면 본문 없이 해당 상태 반환)
    private Mono<Void> respondJwks(HttpServerResponse response) {
        int status = jwksStatus.get();
        if (status != 200) {
            return response.status(status).send().then();
        }

        // 본문 지정 시 그 값을 사용하고, 없으면 테스트 공개키로 JWK Set 구성
        String body = jwksBody.get();
        if (body == null) {
            body = new JWKSet(key.toPublicJWK()).toString();
        }
        return response.header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .sendString(Mono.just(body))
                .then();
    }

    // 서비스 토큰 발급 요청 기록 후 지정한 지연, 상태와 유효기간으로 응답 (실패 상태는 OAuth2 오류 본문)
    private Mono<Void> issueServiceToken(HttpServerRequest request, HttpServerResponse response) {
        int status = tokenStatus.get();
        String body = status == 200
                ? "{\"access_token\":\"service-token-" + issuedTokens.incrementAndGet() + "\",\"token_type\":\"Bearer\","
                        + "\"expires_in\":" + tokenExpiresIn.get() + ",\"scope\":\"user-auth\"}"
                : "{\"error\":\"invalid_client\"}";
        return respond(
                request,
                response,
                tokenRequests,
                tokenDelay.get(),
                status,
                body
        );
    }

    // 세션 확인 요청 기록 후 지정한 지연, 상태와 본문으로 응답
    private Mono<Void> verifySession(HttpServerRequest request, HttpServerResponse response) {
        return respond(
                request,
                response,
                sessionRequests,
                sessionDelay.get(),
                sessionStatus.get(),
                sessionBody.get()
        );
    }

    // 요청 본문과 Authorization 헤더를 기록하고 지연 후 JSON 응답
    private Mono<Void> respond(
            HttpServerRequest request,
            HttpServerResponse response,
            Queue<RecordedRequest> records,
            Duration delay,
            int status,
            String body
    ) {
        List<String> authorization = request.requestHeaders().getAll(HttpHeaders.AUTHORIZATION);
        return request.receive().aggregate().asString().defaultIfEmpty("")
                .doOnNext(requestBody -> records.add(new RecordedRequest(authorization, requestBody)))
                .then(Mono.delay(delay))
                .then(Mono.defer(() ->
                        response.status(status)
                                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                                .sendString(Mono.just(body))
                                .then()));
    }

    // 테스트 인증 서버의 경로별 주소
    private String url(String path) {
        return "http://127.0.0.1:" + server.port() + path;
    }

    // 기본 Access 토큰에 테스트별 클레임을 적용하고 RS256 서명 (null 클레임도 보존)
    private String sign(
            Consumer<JWTClaimsSet.Builder> customize,
            String kid,
            RSAKey signingKey,
            String omittedClaim
    ) {
        Instant now = Instant.now();
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject("BR002")
                .claim("sid", 1L)
                .claim("status", "ACTIVE")
                .issueTime(Date.from(now.minusSeconds(10)))
                .expirationTime(Date.from(now.plusSeconds(1_800)));
        customize.accept(claims);

        Map<String, Object> payload = claims.build().toJSONObject(true);
        if (omittedClaim != null) {
            payload.remove(omittedClaim);
        }
        JWSObject token = new JWSObject(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(kid).build(),
                new Payload(payload)
        );
        try {
            token.sign(new RSASSASigner(signingKey));
            return token.serialize();
        } catch (JOSEException exception) {
            throw new IllegalStateException("테스트 Access 토큰 서명 실패", exception);
        }
    }

    // 테스트 전용 RSA 키 생성
    private static RSAKey generateKey() {
        try {
            return new RSAKeyGenerator(2_048).keyID(KEY_ID).generate();
        } catch (JOSEException exception) {
            throw new IllegalStateException("테스트 RSA 키 생성 실패", exception);
        }
    }

    // 테스트 종료 후 인증 서버 정리
    @Override
    public void close() {
        server.disposeNow();
    }
}
