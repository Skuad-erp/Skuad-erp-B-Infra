package com.skuad.gateway.global.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.skuad.gateway.global.exception.ErrorResponse;

// Gateway의 공통 API 응답 (성공 여부, 데이터, 오류)
// null 필드도 JSON 응답에 포함 (Jackson 기본 설정에서도 포함되지만, 전역 설정 변경에 대비해 명시)
@JsonInclude(JsonInclude.Include.ALWAYS)
// success: 요청 성공 여부
// data: 성공 시 반환할 데이터 (Gateway는 실패 응답만 생성하므로 항상 null)
// error: 실패 시 반환할 오류 정보
public record CommonResponse<T>(boolean success, T data, ErrorResponse error) {

    // 실패 응답 (data 없음)
    // 오류 정보를 error에 담고 data를 비운 실패 응답 생성
    public static CommonResponse<Void> failure(ErrorResponse error) {
        return new CommonResponse<>(
                false,
                null,
                error
        );
    }
}
