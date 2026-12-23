package com.skuad.gateway.global.logging;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.util.context.ContextView;

import java.util.regex.Pattern;

// X-Request-ID 헤더가 있는 요청의 처리 단계별 시각 기록 (지연 구간 확인에 사용)
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE) // 인증보다 먼저 실행해 요청을 받은 시각부터 기록
public class RequestTraceFilter implements WebFilter {

    // 요청 ID 헤더
    private static final String HEADER = "X-Request-ID";

    // 기록할 요청 ID 형식 (줄바꿈 등으로 로그를 위조하거나 지나치게 긴 값은 제외)
    private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    // Reactor Context에서 요청 ID를 조회할 키
    private static final Class<?> CONTEXT_KEY = RequestTraceFilter.class;

    // 기록하는 처리 단계
    public enum Stage {
        RECEIVED,               // Gateway의 요청 수신
        TOKEN_VERIFIED,         // Access 토큰 검증과 인가 완료
        SESSION_VERIFY_SENT,    // User/Auth 세션 확인 요청 전송 직전
        SESSION_VERIFIED        // User/Auth 세션 확인 응답 수신
    }

    // 요청 ID를 이후 처리 단계에 전달하고 수신 시각 기록
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String requestId = exchange.getRequest().getHeaders().getFirst(HEADER);
        if (requestId == null || !VALID_ID.matcher(requestId).matches()) {
            return chain.filter(exchange);
        }

        return Mono.deferContextual(context -> {
            record(context, Stage.RECEIVED);
            return chain.filter(exchange);
        }).contextWrite(context -> context.put(CONTEXT_KEY, requestId));
    }

    // 요청 ID가 있는 요청만 처리 단계 기록
    public static void record(ContextView context, Stage stage) {
        context.getOrEmpty(CONTEXT_KEY)
                .ifPresent(requestId -> log.info("요청 추적 requestId={} stage={}", requestId, stage));
    }
}
