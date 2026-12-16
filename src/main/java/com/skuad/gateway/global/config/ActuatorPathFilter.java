package com.skuad.gateway.global.config;

import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

// Gateway의 Actuator 공개 경로를 전체 상태 조회로 제한
@Component
// WebFilter: HTTP 요청을 중간에 가로채 처리할 수 있도록 제공하는 인터페이스 (웹 프레임워크 Spring WebFlux)
public class ActuatorPathFilter implements WebFilter {

    // 제한 대상: 루트와 하위 경로를 포함하는 Actuator 경로
    private static final PathPattern ACTUATOR_PATH =
            PathPatternParser.defaultInstance.parse("/actuator/**");

    // 외부 허용 대상: 전체 상태를 조회하는 Actuator 경로
    private static final PathPattern HEALTH_PATH =
            PathPatternParser.defaultInstance.parse("/actuator/health");

    // HTTP 요청 경로 검사 (허용되지 않은 Actuator 경로는 404 반환)
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        PathContainer path = exchange.getRequest()  // 현재 HTTP 요청 객체 조회
                .getPath()                          // 요청의 경로 정보 조회
                .pathWithinApplication();           // 애플리케이션 기본 경로를 제외한 내부 요청 경로 추출

        // Actuator 경로인 경우에만 검사
        if (ACTUATOR_PATH.matches(path)) {
            // 허용된 경로가 아니면 차단
            if (!HEALTH_PATH.matches(path)) {
                return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND));
            }
        }
        // 차단 조건에 해당하지 않는 요청은 다음 필터로 전달
        return chain.filter(exchange);
    }
}
