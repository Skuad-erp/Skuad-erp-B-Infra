package com.skuad.gateway.global.security;

import com.nimbusds.jwt.SignedJWT;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.text.ParseException;
import java.util.Map;

// Access 토큰의 JWT Validator(검증기): Gateway의 인증과 계정 상태 검사에 필요한 클레임 확인
public class UserJwtValidator implements OAuth2TokenValidator<Jwt> {

    // 유효하지 않은 클레임의 인증 오류 (토큰 원문 미포함)
    private static final OAuth2Error INVALID = new OAuth2Error(
            OAuth2ErrorCodes.INVALID_TOKEN,
            "Access 토큰이 올바르지 않습니다.",
            null
    );

    // 백엔드 서비스 토큰 배제와 사번, 계정 상태, 세션 ID 및 시각 확인
    @Override
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        // 원본 클레임: JWT 본문에서 읽은 클레임 Map
        Map<String, Object> claims;

        // sub의 원래 자료형과 iat 누락 여부를 검사하기 위해 서명된 JWT 본문을 다시 읽음
        try {
            claims = SignedJWT.parse(jwt.getTokenValue()).getPayload().toJSONObject();
        } catch (ParseException exception) {
            // JWT 형식을 파싱하지 못한 경우 검증 실패 반환
            return OAuth2TokenValidatorResult.failure(INVALID);
        }

        // JWT 본문을 JSON 객체로 읽을 수 없으면 검증 실패 반환
        if (claims == null) {
            return OAuth2TokenValidatorResult.failure(INVALID);
        }

        // sid(로그인 세션 ID)와 status(계정 상태) 조회
        Object sid = claims.get("sid");
        Object status = claims.get("status");

        boolean valid =
                // client_id(호출 서비스): Access 토큰에는 미포함
                !claims.containsKey("client_id")

                // sub(사번): 문자열, 빈 값 금지, 최대 32자
                && claims.get("sub") instanceof String subject
                && !subject.isBlank()
                && subject.length() <= 32

                // status(계정 상태): PENDING 또는 ACTIVE
                && ("PENDING".equals(status) || "ACTIVE".equals(status))

                // sid(로그인 세션 ID): 0보다 큰 int64 정수
                && (sid instanceof Long || sid instanceof Integer)
                && ((Number) sid).longValue() > 0

                // iat(발급 시각)와 exp(만료 시각): 필수값, 발급 시각은 만료 시각보다 이전
                && claims.get("iat") != null
                && jwt.getIssuedAt() != null
                && jwt.getExpiresAt() != null
                && jwt.getIssuedAt().isBefore(jwt.getExpiresAt());

        // 클레임 검증 통과 시 성공 결과, 실패 시 invalid_token 오류 반환
        return valid ? OAuth2TokenValidatorResult.success() : OAuth2TokenValidatorResult.failure(INVALID);
    }
}
