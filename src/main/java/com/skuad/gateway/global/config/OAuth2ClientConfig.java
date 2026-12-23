package com.skuad.gateway.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.AuthorizedClientServiceReactiveOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.ReactiveOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.ReactiveOAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.ReactiveOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Gateway의 백엔드 서비스 토큰 발급 설정 (User/Auth 로그인 세션 확인 호출에 사용)
@Configuration
public class OAuth2ClientConfig {

    // 공유 발급 제한 시간 (개별 요청의 세션 확인 제한 시간 1초와 별도)
    private static final Duration TOKEN_ISSUE_TIMEOUT = Duration.ofSeconds(5);

    // 발급 공유 기준 (Spring Security의 토큰 저장 기준과 동일)
    private record ClientKey(String registrationId, String principalName) {
    }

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

        Map<ClientKey, Mono<OAuth2AuthorizedClient>> inProgress = new ConcurrentHashMap<>();
        return request -> Mono.defer(() -> {
            ClientKey key = new ClientKey(request.getClientRegistrationId(), request.getPrincipal().getName());
            return inProgress.computeIfAbsent(key, ignored -> manager.authorize(request)
                    .timeout(TOKEN_ISSUE_TIMEOUT)
                    // 발급 결과 전달 전 진행 상태 정리 (실패 직후 새 발급 허용)
                    .doOnTerminate(() -> inProgress.remove(key))
                    // 개별 요청이 대기를 끝내도 공유 발급과 토큰 저장 유지
                    .cache());
        });
    }
}
