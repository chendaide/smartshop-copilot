package com.smartshop.auth;

import org.springframework.util.StringUtils;

import java.util.Locale;
import java.util.Set;

/**
 * 安全密码与弱口令策略校验器（供管理员引导初始化与管理员重置密码共用）。
 */
public final class PasswordPolicyValidator {

    /** 禁止使用的公开默认密码与常见弱口令黑名单。 */
    private static final Set<String> WEAK_PASSWORDS = Set.of(
            "123456", "12345678", "123456789", "1234567890",
            "admin123", "admin1234", "admin123456", "admin888", "administrator",
            "password", "password123", "pass1234", "p@ssword",
            "qwerty123", "11111111", "00000000", "88888888",
            "smartshop123", "root1234", "changeme", "placeholder"
    );

    private PasswordPolicyValidator() {
    }

    /**
     * 校验独立凭据/临时密码是否满足最小长度、非弱口令且不与用户名相同。
     *
     * @param password    待校验明文密码
     * @param username    关联用户名（可选，用于禁止密码与用户名相同）
     * @param minLength   最小长度（常规临时密码建议 >= 8，生产引导管理员建议 >= 12）
     * @param sceneLabel  场景描述（用于错误提示）
     */
    public static void validateStrongPassword(String password, String username, int minLength, String sceneLabel) {
        if (!StringUtils.hasText(password)) {
            throw new IllegalArgumentException(sceneLabel + "必须显式设置独立密码，禁止留空或使用公开默认值");
        }
        String trimmed = password.trim();
        if (trimmed.length() < minLength) {
            throw new IllegalArgumentException(sceneLabel + "长度不能少于 " + minLength + " 位");
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (WEAK_PASSWORDS.contains(lower)
                || lower.contains("changeme")
                || lower.contains("placeholder")
                || lower.contains("your_password")
                || lower.contains("your-password")
                || lower.contains("请替换")) {
            throw new IllegalArgumentException(sceneLabel + "禁止使用公开默认密码或弱口令，请设置独立强密码");
        }
        if (StringUtils.hasText(username) && lower.equals(username.trim().toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException(sceneLabel + "不能与登录用户名相同");
        }
    }
}
