package com.smartshop.auth;

import cn.hutool.jwt.JWT;
import cn.hutool.jwt.JWTUtil;
import com.smartshop.config.SmartShopProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 无状态 JWT Token 签发与校验服务（复用 Hutool JWTUtil，零额外安全框架依赖）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtTokenService {

    private static final String CLAIM_UID = "uid";
    private static final String CLAIM_USERNAME = "username";
    private static final String CLAIM_EXP = "exp";

    private final SmartShopProperties properties;

    /**
     * 为指定用户签发 JWT Token（默认有效期 7 天）。
     */
    public String generateToken(Long userId, String username) {
        long nowSec = System.currentTimeMillis() / 1000L;
        int expireDays = Math.max(1, properties.getJwt().getExpireDays());
        long expSec = nowSec + expireDays * 86400L;

        Map<String, Object> payload = new HashMap<>();
        payload.put(CLAIM_UID, userId);
        payload.put(CLAIM_USERNAME, username);
        payload.put("iat", nowSec);
        payload.put(CLAIM_EXP, expSec);

        return JWTUtil.createToken(payload, getSecretBytes());
    }

    /**
     * 校验并解析 JWT Token，无效或过期返回 null。
     */
    public TokenPayload parseAndVerify(String token) {
        if (!StringUtils.hasText(token)) {
            return null;
        }
        try {
            if (!JWTUtil.verify(token, getSecretBytes())) {
                return null;
            }
            JWT jwt = JWTUtil.parseToken(token);
            Object expObj = jwt.getPayload(CLAIM_EXP);
            if (expObj == null) {
                return null;
            }
            long expSec = Long.parseLong(String.valueOf(expObj));
            if (System.currentTimeMillis() / 1000L > expSec) {
                return null;
            }
            Object uidObj = jwt.getPayload(CLAIM_UID);
            Object unameObj = jwt.getPayload(CLAIM_USERNAME);
            if (uidObj == null || unameObj == null) {
                return null;
            }
            return new TokenPayload(Long.parseLong(String.valueOf(uidObj)), String.valueOf(unameObj));
        } catch (Exception ex) {
            log.debug("JWT 校验失败: {}", ex.getMessage());
            return null;
        }
    }

    private byte[] getSecretBytes() {
        String secret = properties.getJwt().getSecret();
        if (!StringUtils.hasText(secret)) {
            secret = "smartshop-copilot-dev-jwt-secret-key-2026-huawei-ict";
        }
        return secret.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Token 解析载荷。
     */
    public record TokenPayload(Long userId, String username) {
    }
}
