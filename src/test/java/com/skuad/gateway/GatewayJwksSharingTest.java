package com.skuad.gateway;

import com.skuad.gateway.global.config.JwtConfig;
import com.skuad.gateway.global.exception.JwksUnavailableException;
import com.skuad.gateway.support.TestAuthServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// 공개키를 받아 두지 않은 Gateway의 동시 JWKS 조회 검증
class GatewayJwksSharingTest {

    // 테스트 User/Auth 인증 서버: Access 토큰 서명과 JWKS 응답
    private static final TestAuthServer AUTH = new TestAuthServer();

    // 공개키 캐시가 비어 있는 JwtDecoder: 테스트마다 새로 생성
    private ReactiveJwtDecoder decoder;

    @AfterAll
    static void stopServer() {
        AUTH.close();
    }

    @BeforeEach
    void setUp() {
        AUTH.reset();
        Map<String, String> properties = new HashMap<>();
        AUTH.registerProperties((name, value) -> properties.put(name, value.get().toString()));
        decoder = new JwtConfig().jwtDecoder(properties.get("AUTH_ISSUER_URI"), properties.get("AUTH_JWKS_URI"));
    }

    // 동시 검증 100건은 조회 한 번을 함께 기다리고, 이후 검증은 받아 둔 공개키 사용
    @Test
    @DisplayName("동시 토큰 검증 100건의 JWKS 1회 조회")
    void 동시_토큰_검증_100건의_JWKS_1회_조회() {
        AUTH.setJwksDelay(Duration.ofMillis(300));
        String token = AUTH.token();

        StepVerifier.create(Flux.range(0, 100).flatMap(index -> decoder.decode(token), 100))
                .expectNextCount(100)
                .expectComplete()
                .verify(Duration.ofSeconds(8));
        StepVerifier.create(decoder.decode(token))
                .expectNextCount(1)
                .expectComplete()
                .verify(Duration.ofSeconds(8));

        assertThat(AUTH.jwksRequests()).isEqualTo(1);
    }

    // 요청 하나가 먼저 대기를 끝내도 진행 중인 조회 유지
    @Test
    @DisplayName("개별 요청의 대기 종료 후 진행 중인 JWKS 조회 유지")
    void 개별_요청의_대기_종료_후_진행_중인_JWKS_조회_유지() {
        AUTH.setJwksDelay(Duration.ofMillis(600));
        String token = AUTH.token();

        StepVerifier.create(decoder.decode(token))
                .thenAwait(Duration.ofMillis(200))
                .thenCancel()
                .verify(Duration.ofSeconds(8));
        StepVerifier.create(decoder.decode(token))
                .expectNextCount(1)
                .expectComplete()
                .verify(Duration.ofSeconds(8));

        assertThat(AUTH.jwksRequests()).isEqualTo(1);
    }

    // 조회 실패를 받은 직후의 요청은 같은 실패를 다시 받지 않고 새로 조회
    @Test
    @DisplayName("JWKS 조회 실패 직후 재조회")
    void JWKS_조회_실패_직후_재조회() {
        AUTH.setJwksResponse(503, null);
        String token = AUTH.token();

        StepVerifier.create(decoder.decode(token)
                        .onErrorResume(JwksUnavailableException.class, failure -> {
                            AUTH.setJwksResponse(200, null);
                            return decoder.decode(token);
                        }))
                .expectNextCount(1)
                .expectComplete()
                .verify(Duration.ofSeconds(8));

        assertThat(AUTH.jwksRequests()).isEqualTo(2);
    }
}
