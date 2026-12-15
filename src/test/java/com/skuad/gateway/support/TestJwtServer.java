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

import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

// 테스트 Access 토큰 서명과 JWKS 공개키 제공
public class TestJwtServer implements AutoCloseable {

    // 테스트 JWT의 발급자
    public static final String ISSUER = "http://user-auth:8080";

    // JWKS에 등록한 테스트용 서명 키의 ID
    public static final String KEY_ID = "gateway-test-key";

    // 토큰 서명과 JWKS 응답에 사용할 RSA 키
    private final RSAKey key = generateKey();

    // JWKS 응답 상태: 장애 응답 재현에 사용
    private final AtomicInteger responseStatus = new AtomicInteger(200);

    // 테스트용 JWKS 서버 (임의 포트)
    private final DisposableServer server = HttpServer.create()
            .host("127.0.0.1")
            .port(0)
            .handle((request, response) -> {
                int status = responseStatus.get();
                if (status != 200) {
                    return response.status(status).send();
                }
                return response.header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .sendString(Mono.just(new JWKSet(key.toPublicJWK()).toString()));
            })
            .bindNow();

    // Gateway에 테스트 토큰의 발급자와 JWKS 조회 주소 등록
    public void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("AUTH_ISSUER_URI", () -> ISSUER);
        registry.add("AUTH_JWKS_URI", () -> "http://127.0.0.1:" + server.port() + "/oauth2/jwks");
    }

    // 장애 테스트에서 반환할 JWKS HTTP 상태 지정
    public void setResponseStatus(int status) {
        responseStatus.set(status);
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

    // 테스트 종료 후 JWKS 서버 정리
    @Override
    public void close() {
        server.disposeNow();
    }
}
