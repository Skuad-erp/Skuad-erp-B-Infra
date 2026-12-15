package com.skuad.gateway.global.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

// Gateway 공통 API 오류 Enum (HTTP 상태, 기본 안내 문구)
@Getter
@RequiredArgsConstructor
public enum ErrorCode {

    // Access 토큰 누락 또는 검증 실패
    AUTH_ACCESS_TOKEN_INVALID(HttpStatus.UNAUTHORIZED, "인증이 필요합니다. 다시 로그인해 주세요."),

    // 비밀번호 변경이 필요한 사용자의 업무 요청
    AUTH_PASSWORD_CHANGE_REQUIRED(HttpStatus.FORBIDDEN, "비밀번호를 변경한 후 이용해 주세요."),

    // 서비스 토큰 발급 또는 로그인 세션 확인 장애로 세션 유효 여부 판정 불가
    AUTH_SESSION_SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "로그인 상태를 확인할 수 없습니다. 잠시 후 다시 시도해 주세요."),

    // 등록된 라우트 또는 공개 주소 없음
    ENDPOINT_NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 주소를 찾을 수 없습니다."),

    // 대상 서비스 연결 실패, 응답 시간 초과 또는 JWKS 조회 장애
    GATEWAY_SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "서비스에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요."),

    // 예상하지 못한 Gateway 내부 오류
    INTERNAL_SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 오류가 발생했습니다.");

    // HTTP 상태: 오류 응답의 상태 코드
    private final HttpStatus status;

    // 기본 안내 문구: 오류 응답의 message에 사용
    private final String message;
}
