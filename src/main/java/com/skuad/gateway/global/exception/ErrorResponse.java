package com.skuad.gateway.global.exception;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

// API 오류 응답 (코드, 안내 문구, 추가 정보)
// details가 null이어도 JSON 응답에 포함 (Jackson 기본 설정에서도 포함되지만, 전역 설정 변경에 대비해 명시)
@JsonInclude(JsonInclude.Include.ALWAYS)
// code: 클라이언트가 오류를 구분할 때 사용하는 ErrorCode 상수 이름
// message: 사용자에게 표시할 오류 안내 문구
// details: 추가 정보 (Gateway 오류는 상세 정보가 없어 항상 null)
public record ErrorResponse(String code, String message, Map<String, ?> details) {

    // 오류 응답 생성 (기본 안내 문구 사용, details는 null)
    public static ErrorResponse of(ErrorCode errorCode) {
        return new ErrorResponse(
                errorCode.name(),
                errorCode.getMessage(),
                null
        );
    }
}
