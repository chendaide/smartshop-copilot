package com.smartshop.auth;

import lombok.AllArgsConstructor;
import lombok.Data;

/**
 * 当前请求的用户与门店多租户上下文（基于 ThreadLocal）。
 *
 * <p>由 {@link AuthInterceptor} 在进入业务 Controller 前写入，
 * 并在请求结束时自动清理，确保并发请求间严格隔离。</p>
 */
public final class UserContext {

    private static final ThreadLocal<SessionInfo> HOLDER = new ThreadLocal<>();

    private UserContext() {
    }

    /**
     * 写入当前登录用户与归属门店上下文。
     */
    public static void set(Long userId, String username, Long storeId) {
        HOLDER.set(new SessionInfo(userId, username, storeId));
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
     * 获取当前请求的门店 ID（若未设置则返回默认演示门店 1L）。
     */
    public static Long getStoreId() {
        SessionInfo info = HOLDER.get();
        return (info == null || info.getStoreId() == null) ? 1L : info.getStoreId();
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
    }
}
