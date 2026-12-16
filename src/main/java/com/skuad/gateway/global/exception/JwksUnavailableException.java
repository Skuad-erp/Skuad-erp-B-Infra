package com.skuad.gateway.global.exception;

// JWT 서명 검증에 필요한 JWKS 조회 장애
public class JwksUnavailableException extends RuntimeException {

    // 생성자: 오류 메시지와 원인 예외를 부모 클래스 생성자에 전달 (조회 실패 원인 보존)
    public JwksUnavailableException(Throwable cause) {
        super("JWKS 조회에 실패했습니다.", cause);
    }
}
