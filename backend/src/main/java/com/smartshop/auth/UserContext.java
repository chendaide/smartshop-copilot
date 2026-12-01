package com.smartshop.auth;

import lombok.AllArgsConstructor;
import lombok.Data;

/**
 * 当前请求的用户、RBAC 角色与门店多租户上下文（基于 ThreadLocal）。
 *
 * <p>由 {@link AuthInterceptor} 在进入业务 Controller 前写入，
 * 并在请求结束时自动清理，确保并发请求间严格隔离。</p>
 */
public final class UserContext {

    public static final String ROLE_ADMIN = "ADMIN";
    public static final String ROLE_OWNER = "OWNER";

    private static final ThreadLocal<SessionInfo> HOLDER = new ThreadLocal<>();

    private UserContext() {
    }

    /**
     * 写入当前登录用户与归属门店上下文（默认角色编码 OWNER，兼容既有测试调用）。
     */
    public static void set(Long userId, String username, Long storeId) {
        set(userId, username, storeId, ROLE_OWNER);
    }

    /**
     * 写入当前登录用户、归属门店与 RBAC 角色编码上下文。
     */
    public static void set(Long userId, String username, Long storeId, String roleCode) {
        String normalizedRole = ROLE_ADMIN.equalsIgnoreCase(roleCode) ? ROLE_ADMIN : ROLE_OWNER;
        HOLDER.set(new SessionInfo(userId, username, storeId, normalizedRole));
    }

    /**
     * 获取当前登录用户 ID。
     */
    public static Long getUserId() {
        SessionInfo info = HOLDER.get();
        return info == null ? null : info.getUserId();
    }

    /**
     * 获取当前登录用户名。
     */
    public static String getUsername() {
        SessionInfo info = HOLDER.get();
        return info == null ? null : info.getUsername();
    }

    /**
     * 获取当前登录用户的 RBAC 角色编码（ADMIN / OWNER）。
     */
    public static String getRoleCode() {
        SessionInfo info = HOLDER.get();
        return info == null ? null : info.getRoleCode();
    }

    /**
     * 判断当前登录用户是否为平台超级管理员。
     */
    public static boolean isAdmin() {
        return ROLE_ADMIN.equalsIgnoreCase(getRoleCode());
    }

    /**
     * 强制要求当前用户具备平台超级管理员权限，否则抛出异常（由全局异常处理返回 403）。
     */
    public static void requireAdmin() {
        if (!isAdmin()) {
            throw new IllegalStateException("无权访问平台管理接口");
        }
    }

    /**
     * 获取当前请求的门店 ID（严格要求上下文已绑定有效门店，绝不回退默认门店）。
     */
    public static Long getStoreId() {
        return requireStoreId();
    }

    /**
     * 获取当前请求的门店 ID（未绑定门店时返回 null，供不强依赖门店的接口使用）。
     */
    public static Long getStoreIdOrNull() {
        SessionInfo info = HOLDER.get();
        return info == null ? null : info.getStoreId();
    }

    /**
     * 强制要求当前上下文已绑定有效用户 ID。
     */
    public static Long requireUserId() {
        Long uid = getUserId();
        if (uid == null) {
            throw new IllegalStateException("未检测到有效登录态，请重新登录");
        }
        return uid;
    }

    /**
     * 强制要求当前上下文已绑定有效门店 ID。
     */
    public static Long requireStoreId() {
        SessionInfo info = HOLDER.get();
        if (info == null || info.getStoreId() == null) {
            throw new IllegalStateException("未选择有效门店，请先创建或选择门店");
        }
        return info.getStoreId();
    }

    /**
     * 清理当前线程上下文，避免线程池复用引起数据串店。
     */
    public static void clear() {
        HOLDER.remove();
    }

    @Data
    @AllArgsConstructor
    public static class SessionInfo {
        private Long userId;
        private String username;
        private Long storeId;
        private String roleCode;
    }
}
