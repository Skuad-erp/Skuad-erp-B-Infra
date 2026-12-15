package com.skuad.gateway.global.config;

import com.skuad.gateway.global.exception.JwksUnavailableException;
import com.skuad.gateway.global.security.UserJwtValidator;
import io.netty.channel.ChannelOption;
import io.netty.handler.timeout.ReadTimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.netty.http.client.HttpClient;

import java.time.Duration;

// Access 토큰의 서명, 발급자와 필수 클레임 검증 설정
@Configuration
public class JwtConfig {

    // JWKS 공개키를 사용하는 JwtDecoder 구성 (서명 알고리즘 RS256)
    @Bean
    public ReactiveJwtDecoder jwtDecoder(
            @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer,
            @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String jwksUri
    ) {
        // JWKS 조회 제한: 연결 2초, 응답 읽기 간격 10초
        HttpClient jwksHttpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 2_000)
                .responseTimeout(Duration.ofSeconds(10));

        // JWKS 조회용 WebClient 생성 (연결 및 응답 읽기 제한 적용)
        WebClient jwksWebClient = WebClient.builder()
                // 앞에서 제한 시간을 설정한 HttpClient를 JWKS 조회에 사용
                .clientConnector(new ReactorClientHttpConnector(jwksHttpClient))
                .build();

        // 지정한 JWKS 주소에서 공개키를 조회하는 JwtDecoder 생성
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwksUri)
                // Access 토큰 서명 알고리즘을 RS256으로 제한
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                // 공개키 조회에 JWKS 전용 WebClient 연결
                .webClient(jwksWebClient)
                .build();

        // 기본 시간 검증과 발급자 검사, Gateway의 필수 클레임 검사 연결
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer),
                new UserJwtValidator()
        ));

        // JWKS 조회 장애를 JwksUnavailableException으로 변환 (GatewayExceptionHandler에서 503 반환)
        return token -> decoder.decode(token)
                .onErrorMap(this::isJwksUnavailable, JwksUnavailableException::new);
    }

    // JWKS 조회 중 요청 실패, 응답 읽기 시간 초과 또는 서버 5xx 확인
    private boolean isJwksUnavailable(Throwable failure) {
        // BadJwtException의 기존 무효 토큰 401 응답 유지
        if (failure instanceof BadJwtException) {
            return false;
        }

        // JwtDecoder가 감싼 JWKS 조회 예외까지 확인
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            // 요청 실패, 응답 읽기 시간 초과, 서버 5xx 중 하나면 JWKS 조회 장애로 판정
            if (cause instanceof WebClientRequestException
                    || cause instanceof ReadTimeoutException
                    || (cause instanceof WebClientResponseException response
                    && response.getStatusCode().is5xxServerError())) {
                return true;
            }
        }
        return false;
    }
}
