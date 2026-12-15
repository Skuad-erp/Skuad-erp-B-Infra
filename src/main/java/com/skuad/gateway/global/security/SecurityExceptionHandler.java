package com.skuad.gateway.global.security;

import com.skuad.gateway.global.exception.ErrorCode;
import com.skuad.gateway.global.exception.ErrorResponseWriter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

// Gateway의 사용자 인증 실패와 PENDING 접근 제한 응답
@Component
@RequiredArgsConstructor
public class SecurityExceptionHandler implements ServerAuthenticationEntryPoint, ServerAccessDeniedHandler {

    // Bearer 인증 안내 (인증 정보가 없는 요청)
    private static final String BEARER_CHALLENGE = "Bearer";

    // Bearer 인증 오류 안내 (유효하지 않은 Access 토큰)
    private static final String INVALID_TOKEN_CHALLENGE = BEARER_CHALLENGE + " error=\"invalid_token\"";

    // 오류 응답 작성 도구: 상태 코드와 공통 JSON 본문 반환
    private final ErrorResponseWriter responseWriter;

    // 토큰 누락과 무효 토큰을 인증 헤더에서 구분하고 공통 401 응답 반환
    @Override
    public Mono<Void> commence(ServerWebExchange exchange, AuthenticationException exception) {
        // OAuth2 예외의 오류 코드를 확인해 invalid_token일 때만 Bearer 헤더에 오류 정보 포함
        String challenge = exception instanceof OAuth2AuthenticationException oauthException
                && OAuth2ErrorCodes.INVALID_TOKEN.equals(oauthException.getError().getErrorCode())
                ? INVALID_TOKEN_CHALLENGE
                : BEARER_CHALLENGE;

        // 선택한 Bearer 안내를 WWW-Authenticate 응답 헤더에 설정
        exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, challenge);

        // 토큰 누락과 무효 토큰 모두 AUTH_ACCESS_TOKEN_INVALID의 공통 401 응답 작성
        return responseWriter.write(
                exchange.getResponse(),
                ErrorCode.AUTH_ACCESS_TOKEN_INVALID
        );
    }

    // PENDING 계정의 허용 경로 외 요청에 공통 403 응답 반환
    @Override
    public Mono<Void> handle(ServerWebExchange exchange, AccessDeniedException exception) {
        return responseWriter.write(
                exchange.getResponse(),
                ErrorCode.AUTH_PASSWORD_CHANGE_REQUIRED
        );
    }
}
