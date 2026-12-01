package com.smartshop.auth;

import cn.hutool.crypto.digest.BCrypt;
import com.smartshop.config.SmartShopProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JWT 鉴权与密码哈希单元测试。
 */
class AuthSecurityTest {

    @Test
    void shouldGenerateAndVerifyJwtToken() {
        SmartShopProperties props = new SmartShopProperties();
        JwtTokenService jwtService = new JwtTokenService(props);

        String token = jwtService.generateToken(1L, "demo");
        assertNotNull(token);

        JwtTokenService.TokenPayload payload = jwtService.parseAndVerify(token);
        assertNotNull(payload);
        assertEquals(1L, payload.userId());
        assertEquals("demo", payload.username());

        assertNull(jwtService.parseAndVerify(token + "tampered"));
        assertNull(jwtService.parseAndVerify(""));
    }

    @Test
    void shouldVerifyDemoPasswordBcryptHash() {
        // 与 init.sql 中预置的 demo 账号（密码 123456）哈希保持严格一致
        String initSqlDemoHash = "$2a$10$zzQstqsUZNGa2Hw7.o2nqOi/R5w./lIim.KafdeaRlOwaj4CsLOvS";
        assertTrue(BCrypt.checkpw("123456", initSqlDemoHash));
    }
}
