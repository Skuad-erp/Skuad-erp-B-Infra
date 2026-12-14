package com.skuad.gateway.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;

// Gateway 보안 설정
@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    // CSRF 보호 비활성화와 전체 요청 허용
    @Bean
    public SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http) {
        http
                // CSRF 보호 비활성화: Access 토큰은 CSRF 대상 X, Refresh 쿠키(웹)는 SameSite=Strict와 X-Client 헤더 검증으로 방어
                .csrf(csrf -> csrf.disable())

                // 모든 요청을 인증 없이 대상 서비스로 전달
                .authorizeExchange(exchange -> exchange.anyExchange().permitAll());

        return http.build();
    }
}
