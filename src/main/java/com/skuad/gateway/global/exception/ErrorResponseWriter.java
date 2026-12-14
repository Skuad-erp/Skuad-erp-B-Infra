package com.skuad.gateway.global.exception;

import com.skuad.gateway.global.response.CommonResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

// Gateway가 생성한 오류의 HTTP 상태와 공통 JSON 응답 작성
@Component
@RequiredArgsConstructor
public class ErrorResponseWriter {

    // JSON 변환 도구: 공통 오류 응답을 응답 본문으로 변환
    private final ObjectMapper objectMapper;

    // 공통 오류 응답 작성 (기존 인증 안내 헤더 유지)
    public Mono<Void> write(
            ServerHttpResponse response,    // 응답 객체 (HTTP 상태 코드, 헤더, 본문 작성)
            ErrorCode errorCode             // 반환할 오류의 종류와 HTTP 상태 및 안내 문구
    ) {
        // 공통 오류 응답을 JSON 바이트 배열로 변환
        byte[] body = objectMapper.writeValueAsBytes(   // 3. 완성된 Java 객체를 UTF-8 JSON 형식의 바이트 배열로 변환
                CommonResponse.failure(                 // 2. 오류 객체를 프로젝트의 공통 응답 형식으로 감싸기
                        ErrorResponse.of(errorCode)     // 1. errorCode로 오류 객체 생성
                )
        );

        // ErrorCode에 정의된 HTTP 상태 코드를 실제 응답에 설정
        response.setStatusCode(errorCode.getStatus());

        // 응답 데이터 형식을 JSON으로 설정
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        // 새 오류 본문에 기존 길이가 적용되지 않도록 Content-Length 헤더 제거
        response.getHeaders().remove(HttpHeaders.CONTENT_LENGTH);

        // JSON 바이트 배열을 DataBuffer로 변환하여 HTTP 응답 본문 작성
        return response.writeWith(
                Mono.just(response.bufferFactory().wrap(body)));
    }
}
