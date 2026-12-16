package com.skuad.gateway.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.AuthorizedClientServiceReactiveOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.ReactiveOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.ReactiveOAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.ReactiveOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;

// Gateway의 백엔드 서비스 토큰 발급 설정 (User/Auth 로그인 세션 확인 호출에 사용)
@Configuration
public class OAuth2ClientConfig {

    // Client Credentials 방식의 서비스 토큰 발급과 재사용 구성
    // 사용자 요청과 무관하게 동작하도록 요청 정보 대신 발급된 토큰 저장소(AuthorizedClientService) 기반 관리자 사용
    @Bean
    public ReactiveOAuth2AuthorizedClientManager authorizedClientManager(
            ReactiveClientRegistrationRepository clientRegistrations,   // application.yaml의 client 등록 정보
            ReactiveOAuth2AuthorizedClientService authorizedClients     // 발급된 서비스 토큰 저장소 (메모리)
    ) {
        AuthorizedClientServiceReactiveOAuth2AuthorizedClientManager manager =
                new AuthorizedClientServiceReactiveOAuth2AuthorizedClientManager(
                        clientRegistrations,
                        authorizedClients
                );

        // 유효한 토큰은 재사용하고, 만료 60초 전(기본 허용 오차)부터는 Client Credentials로 새로 발급
        manager.setAuthorizedClientProvider(ReactiveOAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials()
                .build());
        return manager;
    }
}
