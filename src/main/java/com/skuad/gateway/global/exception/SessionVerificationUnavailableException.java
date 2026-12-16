package com.skuad.gateway.global.exception;

// 로그인 세션 확인에 필요한 서비스 토큰 발급 또는 User/Auth 세션 확인 API 장애
public class SessionVerificationUnavailableException extends RuntimeException {

    // 생성자: 오류 메시지와 원인 예외를 부모 클래스 생성자에 전달 (확인 실패 원인 보존)
    public SessionVerificationUnavailableException(Throwable cause) {
        super("로그인 세션 확인에 실패했습니다.", cause);
    }
}
