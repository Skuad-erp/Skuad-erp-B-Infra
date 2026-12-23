package com.skuad.gateway.global.security;

import com.skuad.gateway.global.logging.RequestTraceFilter;
import com.skuad.gateway.global.logging.RequestTraceFilter.Stage;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.Optional;

// 인가를 통과한 보호 요청의 로그인 세션 확인 (유효할 때만 대상 서비스로 전달)
// Bean으로 등록하면 보안 필터 체인 밖에서도 전역 WebFilter로 한 번 더 실행되므로 SecurityConfig에서 직접 생성
@RequiredArgsConstructor
public class SessionVerificationFilter implements WebFilter {

    // 세션 확인 API 호출 도구
    private final SessionVerificationClient sessionVerificationClient;

    // 무효 세션의 공통 401 응답 작성 도구
    private final SecurityExceptionHandler exceptionHandler;

    // Access 토큰으로 인증된 요청만 세션 확인, 공개 요청과 미등록 경로는 그대로 전달
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        return ReactiveSecurityContextHolder.getContext()
                .mapNotNull(SecurityContext::getAuthentication)
                .ofType(JwtAuthenticationToken.class)
                // 인증 정보가 없는 요청과 구분하기 위해 Optional로 감싸기
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(token -> token.isPresent()
                        ? verify(exchange, chain, token.get().getToken())
                        : chain.filter(exchange));
    }

    // 로그인 세션 확인 결과에 따라 요청 전달 또는 401 응답
    // 확인 불가(SessionVerificationUnavailableException)는 GatewayExceptionHandler에서 503 응답
    private Mono<Void> verify(ServerWebExchange exchange, WebFilterChain chain, Jwt jwt) {
        // sid는 UserJwtValidator에서 양의 Long 또는 Integer로 검증된 값
        long sid = ((Number) jwt.getClaims().get("sid")).longValue();

        return Mono.deferContextual(context -> {
            RequestTraceFilter.record(context, Stage.TOKEN_VERIFIED);
            return sessionVerificationClient.verify(sid, jwt.getSubject())
                    .doOnNext(valid -> RequestTraceFilter.record(context, Stage.SESSION_VERIFIED))
                    .flatMap(valid -> valid
                            // 유효 세션: 원래 사용자 Authorization 헤더를 유지한 채 대상 서비스로 전달
                            ? chain.filter(exchange)
                            // 무효 세션: 무효 Access 토큰과 같은 401과 invalid_token 인증 헤더 반환
                            : exceptionHandler.commence(
                                    exchange,
                                    new InvalidBearerTokenException("로그인 세션이 유효하지 않습니다.")
                            ));
        });
    }
}
