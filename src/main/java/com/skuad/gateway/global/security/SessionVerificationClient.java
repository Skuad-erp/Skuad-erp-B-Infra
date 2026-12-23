package com.skuad.gateway.global.security;

import com.skuad.gateway.global.exception.SessionVerificationUnavailableException;
import com.skuad.gateway.global.logging.RequestTraceFilter;
import com.skuad.gateway.global.logging.RequestTraceFilter.Stage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.ReactiveOAuth2AuthorizedClientManager;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.Map;

// User/Auth 로그인 세션 확인 API 호출 (Gateway 백엔드 서비스 토큰 사용)
@Component
public class SessionVerificationClient {

    // OAuth2 Client 등록 ID (application.yaml의 registration 이름)
    private static final String CLIENT_REGISTRATION_ID = "user-auth";

    // 서비스 토큰 저장 기준 호출 주체: 사용자와 관계없이 Gateway 하나로 고정해 토큰 재사용
    private static final String PRINCIPAL = "gateway";

    // 세션 확인 제한 시간: 서비스 토큰 발급부터 세션 확인 응답까지 전체 1초
    private static final Duration TIMEOUT = Duration.ofSeconds(1);

    // 서비스 토큰 관리자: 유효한 토큰 재사용과 만료 시 재발급
    private final ReactiveOAuth2AuthorizedClientManager authorizedClientManager;

    // 세션 확인 API 호출 클라이언트
    private final WebClient webClient;

    // 세션 확인 API 주소: POST /internal/auth/sessions/verify
    private final String verifyUri;

    // 생성자: 서비스 토큰 관리자와 세션 확인 주소 주입, 세션 확인용 WebClient 생성
    public SessionVerificationClient(
            ReactiveOAuth2AuthorizedClientManager authorizedClientManager,
            @Value("${app.auth.session-verify-uri}") String verifyUri    // application.yaml에서 주입
    ) {
        this.authorizedClientManager = authorizedClientManager;
        this.webClient = WebClient.builder()
                // 연결 확보 후 요청을 보내기 직전의 시각 기록
                .clientConnector(new ReactorClientHttpConnector(HttpClient.create()
                        .compress(true)
                        .doOnRequest((request, connection) -> RequestTraceFilter.record(
                                request.currentContextView(),
                                Stage.SESSION_VERIFY_SENT
                        ))))
                .build();
        this.verifyUri = verifyUri;
    }

    // 로그인 세션 유효 여부 조회 (확인할 수 없으면 SessionVerificationUnavailableException)
    public Mono<Boolean> verify(long sid, String employeeNumber) {
        // Gateway 서비스 토큰 요청 (저장된 토큰이 유효하면 발급 없이 재사용)
        OAuth2AuthorizeRequest authorizeRequest = OAuth2AuthorizeRequest
                .withClientRegistrationId(CLIENT_REGISTRATION_ID)
                .principal(PRINCIPAL)
                .build();

        return authorizedClientManager.authorize(authorizeRequest)
                // 서비스 토큰을 받지 못하면 세션 확인 불가
                .switchIfEmpty(Mono.error(() -> new IllegalStateException("Gateway 서비스 토큰을 받지 못했습니다.")))
                // 사용자 Access 토큰 대신 Gateway 서비스 토큰만 Authorization 헤더에 담아 세션 확인 요청
                .flatMap(authorizedClient -> webClient.post()
                        .uri(verifyUri)
                        .headers(headers ->
                                headers.setBearerAuth(authorizedClient.getAccessToken().getTokenValue()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .bodyValue(Map.of("sid", sid, "employeeNumber", employeeNumber))
                        // 세션 확인 응답은 HTTP 200일 때만 본문을 읽고, 그 밖의 상태는 오류 처리
                        .exchangeToMono(response -> HttpStatus.OK.equals(response.statusCode())
                                ? response.bodyToMono(JsonNode.class)
                                : response.createError()))
                // HTTP 200 응답의 본문이 비어 있으면 세션 확인 불가
                .switchIfEmpty(Mono.error(() -> new IllegalStateException("세션 확인 응답 본문이 비어 있습니다.")))
                .flatMap(this::validOf)
                // 토큰 발급과 세션 확인을 합친 전체 대기 시간 제한
                .timeout(TIMEOUT)
                // 토큰 발급 실패, 연결 실패, 응답 상태와 본문 오류 및 시간 초과를 세션 확인 불가로 변환
                .onErrorMap(SessionVerificationUnavailableException::new);
    }

    // 공통 성공 응답의 data.valid 조회 (success가 true이고 valid가 불리언인 응답만 판정에 사용)
    private Mono<Boolean> validOf(JsonNode response) {
        JsonNode success = response.path("success");
        JsonNode valid = response.path("data").path("valid");

        // 문자열 "true"처럼 자료형이 다른 값도 형식 오류로 처리
        if (!success.isBoolean() || !success.booleanValue() || !valid.isBoolean()) {
            return Mono.error(new IllegalStateException("세션 확인 응답 형식이 올바르지 않습니다."));
        }
        return Mono.just(valid.booleanValue());
    }
}
