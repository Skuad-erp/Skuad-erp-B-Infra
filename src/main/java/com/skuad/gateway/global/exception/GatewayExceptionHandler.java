package com.skuad.gateway.global.exception;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.support.TimeoutException;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.PrematureCloseException;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

// Gateway 요청 처리 중 발생한 예외를 종류별로 처리하고, HTTP 상태 코드와 공통 오류 응답을 클라이언트에 반환
// @Slf4j(Lombok): 컴파일 시 이 클래스 이름으로 조회한 Logger를 log 필드로 생성
// Logger(SLF4J 제공): 로그 남기는 도구
@Slf4j
@Component
@Order(-2) // Spring Boot 기본 오류 처리보다 먼저 적용
@RequiredArgsConstructor
public class GatewayExceptionHandler implements WebExceptionHandler {

    // 오류 응답 작성 도구: 상태 코드와 공통 JSON 본문 반환
    private final ErrorResponseWriter responseWriter;

    // Gateway 처리 중 발생한 예외를 공통 오류 응답으로 변환 (대상 서비스가 보낸 오류 응답은 예외가 아니라 변환 대상 아님)
    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable failure) {

        // HTTP 응답이 이미 확정되었는지 확인
        if (exchange.getResponse().isCommitted()) {
            // 상태 코드와 본문을 변경할 수 없으므로 기존 예외 전달
            return Mono.error(failure);
        }

        // JWKS 조회 또는 응답 해석 실패의 공통 503 반환
        if (failure instanceof JwksUnavailableException) {
            return responseWriter.write(
                    exchange.getResponse(),
                    ErrorCode.GATEWAY_SERVICE_UNAVAILABLE
            );
        }

        // 서비스 토큰 발급 실패, 세션 확인 API 장애, 응답 형식 오류, 1초 초과 중 하나로 판정된 경우 공통 503 반환
        if (failure instanceof SessionVerificationUnavailableException) {
            return responseWriter.write(
                    exchange.getResponse(),
                    ErrorCode.AUTH_SESSION_SERVICE_UNAVAILABLE
            );
        }

        // HTTP 상태 코드가 지정된 예외인지 확인
        if (failure instanceof ResponseStatusException exception) {
            // HTTP 상태 코드가 404인지 확인 (미등록 경로 또는 외부 미공개 경로 등)
            if (exception.getStatusCode().equals(HttpStatus.NOT_FOUND)) {
                // 공통 오류 응답 작성 및 반환 (ENDPOINT_NOT_FOUND)
                return responseWriter.write(exchange.getResponse(), ErrorCode.ENDPOINT_NOT_FOUND);
            }
        }

        // 요청에 대한 라우트가 선택되었는지 확인
        if (exchange.getAttribute(GATEWAY_ROUTE_ATTR) != null) {
            // 대상 서비스 연결 오류, 응답 전 연결 종료 또는 응답 시간 초과 확인
            if (isUpstreamFailure(failure)) {
                // 공통 오류 응답 작성 및 반환 (GATEWAY_SERVICE_UNAVAILABLE)
                return responseWriter.write(exchange.getResponse(), ErrorCode.GATEWAY_SERVICE_UNAVAILABLE);
            }
        }

        // HTTP 상태 코드가 지정된 예외인지 확인
        if (failure instanceof ResponseStatusException exception) {
            // 앞에서 처리한 404 외의 4xx 요청 오류인지 확인
            if (exception.getStatusCode().is4xxClientError()) {
                // 기존 예외를 Spring Boot 기본 오류 처리에 전달 (상태 코드와 Allow 등의 헤더 유지)
                return Mono.error(failure);
            }
        }

        // 예상하지 못한 오류의 원인과 스택 트레이스를 서버 로그에 기록
        log.error("Gateway에서 요청 처리 중 오류가 발생했습니다.", failure);
        // 공통 오류 응답 작성 및 반환 (INTERNAL_SERVER_ERROR, 내부 예외 정보 미노출)
        return responseWriter.write(exchange.getResponse(), ErrorCode.INTERNAL_SERVER_ERROR);
    }

    // 대상 서비스 예외 및 원인 확인 (연결 실패, 호스트 조회 실패, 조기 연결 종료, 응답 시간 초과)
    private boolean isUpstreamFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConnectException
                    || cause instanceof NoRouteToHostException
                    || cause instanceof UnknownHostException
                    || cause instanceof PrematureCloseException
                    || cause instanceof TimeoutException) {
                return true;
            }
        }
        return false;
    }
}
