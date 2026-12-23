package com.skuad.gateway.global.config;

import com.nimbusds.jose.jwk.JWKSet;
import com.skuad.gateway.global.exception.JwksUnavailableException;
import com.skuad.gateway.global.security.UserJwtValidator;
import io.netty.channel.ChannelOption;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

import java.text.ParseException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

// Access 토큰의 서명, 발급자와 필수 클레임 검증 설정
@Configuration
public class JwtConfig {

    // JWKS 공개키를 사용하는 JwtDecoder 구성 (서명 알고리즘 RS256)
    @Bean
    public ReactiveJwtDecoder jwtDecoder(
            @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer,
            @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String jwksUri
    ) {
        // JWKS 조회용 HTTP Client 생성 (연결 2초, 응답 읽기 간격 10초 제한)
        HttpClient jwksHttpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 2000)
                .responseTimeout(Duration.ofSeconds(10));

        // 진행 중인 JWKS 조회: 동시 요청이 각자 조회하지 않고 같은 결과를 함께 기다림
        AtomicReference<Mono<String>> inProgress = new AtomicReference<>();

        // JWKS 조회용 WebClient 생성 (연결 및 응답 읽기 제한 적용)
        WebClient jwksWebClient = WebClient.builder()
                // 앞에서 제한 시간을 설정한 HttpClient를 JWKS 조회에 사용하기 위해 연결
                .clientConnector(new ReactorClientHttpConnector(jwksHttpClient))
                // JWKS 응답 검사와 조회 오류 처리를 위한 필터 연결
                .filter((request, next) -> Mono.defer(() -> inProgress.updateAndGet(current -> current != null
                                ? current
                                // User/Auth에 공개키 조회 요청 전송
                                : next.exchange(request)
                                        // 응답 상태와 JWK Set 형식 검사
                                        .flatMap(this::validateJwksResponse)
                                        // 연결 실패, HTTP 오류와 본문 검사 실패를 JWKS 조회 장애로 변환
                                        .onErrorMap(JwksUnavailableException::new)
                                        // 조회 결과 전달 전 진행 상태 정리 (실패 직후 새 조회 허용)
                                        .doOnTerminate(() -> inProgress.set(null))
                                        // 개별 요청이 대기를 끝내도 공유 조회 유지
                                        .cache()))
                        // 검사한 JWKS 본문을 요청별 응답에 담아 JwtDecoder에 전달
                        .map(body -> ClientResponse.create(HttpStatus.OK).body(body).build()))
                .build();

        // 지정한 JWKS 주소에서 공개키를 조회하는 JwtDecoder 생성
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwksUri)
                // Access 토큰 서명 알고리즘을 RS256으로 제한
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                // 공개키 조회에 앞에서 구성한 JWKS 전용 WebClient 연결 (타임아웃 설정과 응답 검사 필터 적용)
                .webClient(jwksWebClient)
                .build();

        // JWT 검증 규칙 연결
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                // 기본 시간 검증과 발급자 검사 연결
                JwtValidators.createDefaultWithIssuer(issuer),
                // Gateway의 필수 클레임 검사 연결
                new UserJwtValidator()
        ));

        // 최종 Access 토큰을 해석하고 검증하는 JwtDecoder 반환
        return token -> decoder.decode(token)
                // JWT 해석이나 검증 과정에서 오류가 발생하면 propagateJwksFailure()를 실행
                // 실제 예외의 원인을 검사하여 JWKS 조회 장애인지 판단
                .onErrorResume(this::propagateJwksFailure);
    }

    // JWKS 응답 검사 후 읽은 본문 반환 (검사 실패 시 예외 전달)
    private Mono<String> validateJwksResponse(ClientResponse response) {
        // JWKS 서버의 HTTP 4xx와 5xx 응답 확인
        if (response.statusCode().isError()) {
            // HTTP 응답 정보를 포함하는 예외 반환
            return response.createError();
        }

        // JWKS 응답 본문을 문자열로 읽기
        return response.bodyToMono(String.class)
                // 응답 본문이 비어 있으면 조회 실패 예외 전달
                .switchIfEmpty(Mono.error(() -> new IllegalStateException("JWKS 응답 본문이 비어 있습니다.")))
                .flatMap(body -> {
                    // 응답 본문을 JWK Set으로 파싱해 형식 검사
                    try {
                        JWKSet.parse(body);
                    } catch (ParseException exception) {
                        // 파싱 실패 예외 전달 (WebClient 필터에서 JWKS 조회 장애로 변환)
                        return Mono.error(exception);
                    }

                    return Mono.just(body);
                });
    }

    // JwtDecoder가 감싼 JWKS 조회 예외를 찾아 GatewayExceptionHandler에 전달
    private Mono<Jwt> propagateJwksFailure(Throwable failure) {
        // 발생한 예외부터 원인 예외를 따라 순회
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            // 현재 예외가 JWKS 조회 장애인지 확인
            if (cause instanceof JwksUnavailableException jwksFailure) {
                // 찾은 JWKS 조회 예외를 전달해 공통 503 응답 처리
                return Mono.error(jwksFailure);
            }
        }

        // 토큰 형식이나 서명 검증 실패 등 그 밖의 예외는 기존 인증 오류 처리에 전달
        return Mono.error(failure);
    }
}
