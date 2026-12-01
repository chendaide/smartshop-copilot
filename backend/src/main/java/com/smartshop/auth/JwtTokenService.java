package com.smartshop.auth;

import cn.hutool.jwt.JWT;
import cn.hutool.jwt.JWTHeader;
import cn.hutool.jwt.JWTUtil;
import cn.hutool.jwt.signers.JWTSigner;
import cn.hutool.jwt.signers.JWTSignerUtil;
import com.smartshop.config.SmartShopProperties;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 无状态 JWT Token 签发与校验服务（固定 HS256 算法 + 生产环境强制独立密钥校验）。
 */
@Slf4j
@Component
public class JwtTokenService {

    private static final String EXPECTED_ALG = "HS256";
    private static final int MIN_SECRET_BYTES = 32;
    private static final String LEGACY_DEV_SECRET = "smartshop-copilot-dev-jwt-secret-key-2026-huawei-ict";
    private static final String CLAIM_UID = "uid";
    private static final String CLAIM_USERNAME = "username";
    private static final String CLAIM_TOKEN_VERSION = "tv";
    private static final String CLAIM_EXP = "exp";

    private final SmartShopProperties properties;
    private final Environment environment;
    private volatile byte[] resolvedSecretBytes;

    @Autowired
    public JwtTokenService(SmartShopProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    /** 便于单元测试直接构造（无 Spring Environment 时按本地开发模式处理）。 */
    public JwtTokenService(SmartShopProperties properties) {
        this(properties, null);
    }

    /**
     * 启动期强校验 JWT 签名密钥：
     * 1. 生产/云端环境（prod/cloud profile 或非本地数据库）必须显式配置至少 32 字节的独立 JWT_SECRET；
     * 2. 本地开发环境若未配置，自动生成进程级 256-bit 随机密钥，绝不回退到公开硬编码开发密钥。
     */
    @PostConstruct
    public void validateAndInitializeSecret() {
        resolvedSecretBytes = resolveSecretBytes();
    }

    /**
     * 为指定用户签发 JWT Token（默认会话版本号为 1，兼容既有调用）。
     */
    public String generateToken(Long userId, String username) {
        return generateToken(userId, username, 1);
    }

    /**
     * 为指定用户签发携带会话版本号的 JWT Token（固定 HS256，默认有效期 7 天）。
     * 重置/修改密码导致数据库 {@code token_version} 自增后，历史 Token 将立即失效。
     */
    public String generateToken(Long userId, String username, Integer tokenVersion) {
        long nowSec = System.currentTimeMillis() / 1000L;
        int expireDays = Math.max(1, properties.getJwt().getExpireDays());
        long expSec = nowSec + expireDays * 86400L;
        int safeVersion = (tokenVersion == null || tokenVersion < 1) ? 1 : tokenVersion;

        Map<String, Object> payload = new HashMap<>();
        payload.put(CLAIM_UID, userId);
        payload.put(CLAIM_USERNAME, username);
        payload.put(CLAIM_TOKEN_VERSION, safeVersion);
        payload.put("iat", nowSec);
        payload.put(CLAIM_EXP, expSec);

        return JWT.create()
                .addPayloads(payload)
                .setSigner(buildHs256Signer())
                .sign();
    }

    /**
     * 校验并解析 JWT Token（强制校验 alg=HS256 并使用固定 HS256 签名器验签），无效或过期返回 null。
     */
    public TokenPayload parseAndVerify(String token) {
        if (!StringUtils.hasText(token)) {
            return null;
        }
        try {
            JWT jwt = JWTUtil.parseToken(token);
            Object algObj = jwt.getHeader(JWTHeader.ALGORITHM);
            if (algObj == null || !EXPECTED_ALG.equals(String.valueOf(algObj))) {
                log.warn("拒绝非 HS256 算法的 JWT Token: alg={}", algObj);
                return null;
            }
            if (!jwt.setSigner(buildHs256Signer()).verify()) {
                return null;
            }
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
            Object tvObj = jwt.getPayload(CLAIM_TOKEN_VERSION);
            int tokenVersion = tvObj == null ? 0 : Integer.parseInt(String.valueOf(tvObj));
            return new TokenPayload(Long.parseLong(String.valueOf(uidObj)), String.valueOf(unameObj), tokenVersion);
        } catch (Exception ex) {
            log.debug("JWT 校验失败: {}", ex.getMessage());
            return null;
        }
    }

    private JWTSigner buildHs256Signer() {
        return JWTSignerUtil.hs256(getSecretBytes());
    }

    private byte[] getSecretBytes() {
        byte[] cached = resolvedSecretBytes;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (resolvedSecretBytes == null) {
                resolvedSecretBytes = resolveSecretBytes();
            }
            return resolvedSecretBytes;
        }
    }

    private byte[] resolveSecretBytes() {
        String rawSecret = properties.getJwt().getSecret();
        String trimmed = rawSecret == null ? "" : rawSecret.trim();
        boolean productionLike = isProductionLikeEnvironment();

        if (!StringUtils.hasText(trimmed)) {
            if (productionLike) {
                throw new IllegalStateException(
                        "安全拦截：生产/云端环境必须通过环境变量 JWT_SECRET 配置至少 32 字节的强随机签名密钥");
            }
            byte[] ephemeral = new byte[MIN_SECRET_BYTES];
            new SecureRandom().nextBytes(ephemeral);
            log.warn("未配置环境变量 JWT_SECRET，已为当前本地开发进程生成临时 256-bit 随机密钥（服务重启后需重新登录）");
            return ephemeral;
        }

        if (productionLike && isPlaceholderOrDefaultSecret(trimmed)) {
            throw new IllegalStateException(
                    "安全拦截：生产/云端环境禁止使用默认开发密钥或公开模板占位值，请通过环境变量 JWT_SECRET 配置独立强随机密钥");
        }

        byte[] bytes = trimmed.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "安全拦截：JWT_SECRET 长度不足（当前 " + bytes.length + " 字节），HS256 至少需要 32 字节强密钥");
        }
        return bytes;
    }

    private boolean isPlaceholderOrDefaultSecret(String secret) {
        if (LEGACY_DEV_SECRET.equals(secret)) {
            return true;
        }
        String lower = secret.toLowerCase(Locale.ROOT);
        return lower.contains("请替换")
                || lower.contains("changeme")
                || lower.contains("placeholder")
                || lower.contains("example")
                || lower.contains("your_secret")
                || lower.contains("your-secret")
                || lower.contains("dev-jwt-secret");
    }

    public boolean isProductionLikeEnvironment() {
        if (environment == null) {
            return false;
        }
        if (environment.acceptsProfiles(Profiles.of("prod", "production", "cloud", "staging"))) {
            return true;
        }
        String dbUrl = environment.getProperty("spring.datasource.url", "");
        if (StringUtils.hasText(dbUrl)) {
            String lower = dbUrl.toLowerCase(Locale.ROOT);
            return !lower.contains("localhost") && !lower.contains("127.0.0.1");
        }
        return false;
    }

    /**
     * Token 解析载荷（含会话版本号，用于密码重置后实时撤销历史会话）。
     */
    public record TokenPayload(Long userId, String username, int tokenVersion) {
    }
}
