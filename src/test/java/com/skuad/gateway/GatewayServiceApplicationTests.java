package com.skuad.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

// User/Auth(JWKS, 서비스 토큰 발급)와 연결되지 않은 상태에서 Gateway 기동 검증 (서비스 토큰은 요청 시점에 발급)
@SpringBootTest(properties = {
        "AUTH_ISSUER_URI=http://user-auth:8080",
        "AUTH_JWKS_URI=http://127.0.0.1:1/oauth2/jwks"
})
class GatewayServiceApplicationTests {

	@Test
	void contextLoads() {
	}

}
