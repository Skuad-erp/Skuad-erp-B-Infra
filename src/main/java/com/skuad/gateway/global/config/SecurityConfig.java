package com.skuad.gateway.global.config;

import com.skuad.gateway.global.security.SecurityExceptionHandler;
import com.skuad.gateway.global.security.SessionVerificationClient;
import com.skuad.gateway.global.security.SessionVerificationFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.SecurityWebFiltersOrder;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.server.authentication.ServerBearerTokenAuthenticationConverter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.security.web.server.util.matcher.NegatedServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.OrServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsUtils;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebExchangeDecorator;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

// Gateway 보안 설정 (CORS, Access 토큰 인증, 계정 상태별 접근 제한과 로그인 세션 확인)
@Configuration
@EnableWebFluxSecurity // Spring WebFlux 기반 보안 설정 활성화
public class SecurityConfig {

    // 라우트 조건에 따른 CORS와 사용자 인증, 공개 API 및 PENDING 접근 예외, 보호 요청의 로그인 세션 확인 적용
    @Bean
    public SecurityWebFilterChain securityWebFilterChain(
            ServerHttpSecurity http,
            RouteLocator routeLocator,
            SecurityExceptionHandler exceptionHandler,
            SessionVerificationClient sessionVerificationClient,
            @Value("${app.cors.allowed-origins:}") List<String> allowedOrigins
    ) {
        // 빈 항목(공백이나 쉼표만 입력한 값)은 제거
        List<String> origins = allowedOrigins.stream()
                .filter(origin -> !origin.isBlank())
                .toList();

        // 와일드카드 Origin 거부: 정확히 일치하는 Origin만 허용하는 기준에 따라 기동 시 오류
        if (origins.stream().anyMatch(origin -> origin.contains("*"))) {
            throw new IllegalStateException("CORS_ALLOWED_ORIGINS에는 와일드카드를 사용할 수 없습니다.");
        }

        // 공개 API와 미등록 경로는 Bearer 토큰 추출 생략 및 인가 단계에서 허용
        ServerWebExchangeMatcher registeredRoutes = registeredRoutes(routeLocator);
        ServerWebExchangeMatcher requestsWithoutAuthentication = new OrServerWebExchangeMatcher(
                ServerWebExchangeMatchers.pathMatchers(
                        HttpMethod.POST,
                        "/api/auth/app/login",
                        "/api/auth/app/refresh",
                        "/api/auth/web/login",
                        "/api/auth/web/refresh"
                ),
                new NegatedServerWebExchangeMatcher(registeredRoutes)
        );

        // 기본 CORS 필터 비활성화, Origin 설정이 있을 때만 라우트 검사와 함께 적용
        http.cors(cors -> cors.disable());
        if (!origins.isEmpty()) {
            http.addFilterAt(
                    corsFilter(registeredRoutes, origins),
                    SecurityWebFiltersOrder.CORS
            );
        }

        ServerBearerTokenAuthenticationConverter bearerConverter = new ServerBearerTokenAuthenticationConverter();
        http
                // 웹 Refresh 쿠키의 CSRF 방어는 User/Auth의 SameSite=Strict와 X-Client 헤더 검증으로 처리
                .csrf(csrf -> csrf.disable())

                // HTTP 세션에 인증 정보 저장 안 함
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())

                // 인증 전 요청 캐시 비활성화
                .requestCache(cache -> cache.disable())

                .authorizeExchange(exchange -> exchange
                        .matchers(requestsWithoutAuthentication).permitAll()
                        .pathMatchers(HttpMethod.POST, "/api/auth/app/logout", "/api/auth/web/logout")
                        .authenticated()
                        .pathMatchers(HttpMethod.PATCH, "/api/auth/app/password", "/api/auth/web/password")
                        .authenticated()
                        .anyExchange().access((authentication, context) -> authentication
                                .ofType(JwtAuthenticationToken.class)
                                .<AuthorizationResult>map(token -> new AuthorizationDecision(
                                        "ACTIVE".equals(token.getToken().getClaimAsString("status"))
                                ))
                                .defaultIfEmpty(new AuthorizationDecision(false))))

                // 토큰이 없는 요청과 PENDING 접근 제한에 공통 오류 응답 적용
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(exceptionHandler)
                        .accessDeniedHandler(exceptionHandler))

                // 공개 API와 미등록 경로에서는 Bearer 토큰 추출 생략
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .bearerTokenConverter(exchange -> requestsWithoutAuthentication.matches(exchange)
                                .flatMap(match -> match.isMatch()
                                        ? Mono.empty()
                                        : bearerConverter.convert(exchange)))
                        .authenticationEntryPoint(exceptionHandler)
                        .jwt(Customizer.withDefaults()));

        // 인가 다음 단계에서 로그인 세션 확인 (CORS 사전 요청, 인증과 인가에서 거부된 요청은 이 단계까지 오지 않음)
        http.addFilterAfter(
                new SessionVerificationFilter(sessionVerificationClient, exceptionHandler),
                SecurityWebFiltersOrder.AUTHORIZATION
        );

        return http.build();
    }

    // === 사용자 정의 WebFilter: CORS 적용 대상 결정 ===
    // 등록 경로에 Spring CORS 필터 적용, 미등록 경로의 사전 요청은 404 반환
    private WebFilter corsFilter(ServerWebExchangeMatcher registeredRoutes, List<String> origins) {
        // 허용 Origin과 CORS 정책을 적용한 Spring CORS 필터 생성
        CorsWebFilter cors = new CorsWebFilter(corsConfigurationSource(origins));

        return (exchange, chain) -> {
            // Origin이 없는 요청(브라우저 외 요청 등)은 CORS 검사 대상이 아니라 그대로 전달
            if (exchange.getRequest().getHeaders().getOrigin() == null) {
                return chain.filter(exchange);
            }

            // 현재 요청과 일치하는 라우트가 등록되어 있는지 검사
            return registeredRoutes.matches(exchange)
                    .flatMap(match -> {
                        // 일치하는 라우트가 있으면 Spring CORS 필터로 요청 전달
                        if (match.isMatch()) {
                            return cors.filter(exchange, chain);
                        }

                        // 미등록 라우트의 사전 요청은 공통 404 오류로 처리 (WebFlux의 200 종료 방지)
                        if (CorsUtils.isPreFlightRequest(exchange.getRequest())) {
                            return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND));
                        }

                        // 미등록 라우트의 일반 요청은 CORS 검사 없이 다음 필터로 전달
                        return chain.filter(exchange);
                    });
        };
    }

    // 같은 요청의 CORS, 토큰 추출과 인가에서 라우트 판정 재사용
    private ServerWebExchangeMatcher registeredRoutes(RouteLocator routeLocator) {
        // 요청 속성에서 라우트 판정을 조회할 키
        String attribute = SecurityConfig.class.getName() + ".routeMatch";
        return exchange -> {
            // 앞선 필터에서 저장한 라우트 판정 조회
            Mono<ServerWebExchangeMatcher.MatchResult> result = exchange.getAttribute(attribute);

            // 이 요청에서 처음 판정하는 경우에만 라우트 조건 검사
            if (result == null) {
                result = matchesRoute(routeLocator, exchange)
                        // 라우트 조건 검사 결과를 Spring Security의 MatchResult로 변환
                        .flatMap(matches -> matches
                                ? ServerWebExchangeMatcher.MatchResult.match()
                                : ServerWebExchangeMatcher.MatchResult.notMatch())
                        // 같은 요청에서 다시 구독해도 라우트 조건을 재검사하지 않도록 결과 보관
                        .cache();

                // 다음 필터에서도 같은 판정을 조회할 수 있도록 요청 속성에 저장
                exchange.getAttributes().put(attribute, result);
            }

            // 현재 요청의 라우트 판정 반환
            return result;
        };
    }

    // === 라우트 조건 검사: 현재 요청과 일치하는 라우트 확인 ===
    // 현재 요청과 일치하는 라우트가 하나라도 있으면 true 반환
    private Mono<Boolean> matchesRoute(RouteLocator routeLocator, ServerWebExchange exchange) {
        // 라우트 조건 검사로 인한 원본 요청 속성 변경을 방지하기 위해 Map 복사
        Map<String, Object> attributes = new HashMap<>(exchange.getAttributes());

        // 검사용 routingExchange(기존 요청과 응답은 원본, attributes는 복사) 생성
        ServerWebExchange routingExchange = new ServerWebExchangeDecorator(exchange) {
            @Override
            public Map<String, Object> getAttributes() {
                return attributes;
            }
        };

        // 등록된 라우트 목록 조회 및 요청 매핑 조건 검사
        return routeLocator.getRoutes()
                .concatMap(route -> route     // 각 라우트의 작업을 순차적으로 수행
                        .getPredicate()             // 해당 라우트에 설정된 요청 매핑 조건 조회
                        .apply(routingExchange))    // 현재 요청이 해당 조건을 충족하는지 검사
                .any(Boolean.TRUE::equals);         // 일치하는 라우트가 하나라도 있으면 true 반환
    }

    // === CORS 설정: 요청 허용 범위와 응답 헤더 노출 ===
    // 허용 Origin, 메서드, 요청 헤더와 응답 헤더 노출 범위 설정 (웹 Refresh 쿠키 전송 허용)
    private UrlBasedCorsConfigurationSource corsConfigurationSource(List<String> origins) {
        // CORS 정책(Origin, 메서드와 헤더 등)을 담을 설정 객체 생성
        CorsConfiguration configuration = new CorsConfiguration();

        // 허용 Origin: 환경변수에 등록된 웹 Origin만 허용
        configuration.setAllowedOrigins(origins);

        // 허용 메서드: 교차 출처 요청에서 사용할 수 있는 HTTP 메서드
        configuration.setAllowedMethods(List.of(
                HttpMethod.GET.name(),
                HttpMethod.POST.name(),
                HttpMethod.PUT.name(),
                HttpMethod.PATCH.name(),
                HttpMethod.DELETE.name(),
                HttpMethod.OPTIONS.name()
        ));

        // 허용 요청 헤더: 교차 출처 요청에 포함할 수 있는 HTTP 헤더
        configuration.setAllowedHeaders(List.of(
                HttpHeaders.AUTHORIZATION,
                HttpHeaders.CONTENT_TYPE,
                HttpHeaders.ACCEPT,
                "X-Client"
        ));

        // 노출 응답 헤더: 웹에서 401의 WWW-Authenticate와 405의 Allow 조회 허용
        configuration.setExposedHeaders(List.of(
                HttpHeaders.WWW_AUTHENTICATE,
                HttpHeaders.ALLOW)
        );

        // Credentials(자격 증명) 허용: 웹 Refresh 쿠키를 포함한 교차 출처 요청 지원
        configuration.setAllowCredentials(true);

        // 요청 경로에 따라 CORS 설정을 조회할 수 있도록 설정 소스 생성
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        // 모든 경로 패턴(/**)에 동일한 설정 등록 (실제 적용 대상은 corsFilter에서 라우트 조건을 확인해 결정)
        source.registerCorsConfiguration("/**", configuration);
        // corsFilter에서 Spring CorsWebFilter를 생성할 때 사용할 설정 소스 반환
        return source;
    }
}
