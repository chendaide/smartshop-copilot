package com.smartshop.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartshop.common.ApiResponse;
import com.smartshop.entity.StoreInfo;
import com.smartshop.entity.SysUser;
import com.smartshop.mapper.StoreInfoMapper;
import com.smartshop.mapper.SysUserMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 全局 JWT 鉴权、RBAC 角色校验与多租户门店归属校验拦截器。
 *
 * <p>核心职责：
 * 1. 校验请求头 {@code Authorization: Bearer <token>}，未登录或过期返回 401；
 * 2. 实时查询用户最新 {@code status} 与 {@code roleCode}，已禁用账号立即拦截；
 * 3. 对 {@code /api/admin/**} 与标注 {@link RequireAdmin} 的接口执行超级管理员 RBAC 校验；
 * 4. 解析请求头 {@code X-Store-Id}，校验该门店确实归属于当前用户（防止跨租户越权）；
 * 5. 请求完成后清理 {@link UserContext}。</p>
 */
@Component
@RequiredArgsConstructor
public class AuthInterceptor implements HandlerInterceptor {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtTokenService jwtTokenService;
    private final SysUserMapper sysUserMapper;
    private final StoreInfoMapper storeInfoMapper;
    private final ObjectMapper objectMapper;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        // 放行 CORS 预检请求
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }

        String authHeader = request.getHeader("Authorization");
        String token = null;
        if (StringUtils.hasText(authHeader) && authHeader.startsWith(BEARER_PREFIX)) {
            token = authHeader.substring(BEARER_PREFIX.length()).trim();
        }

        JwtTokenService.TokenPayload payload = jwtTokenService.parseAndVerify(token);
        if (payload == null) {
            writeError(response, 401, "登录态已失效或未登录，请先登录");
            return false;
        }

        Long userId = payload.userId();
        // 实时查询用户最新状态、会话令牌版本与 RBAC 角色，确保禁用账号、重置密码或角色变更立即生效
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            writeError(response, 401, "账号不存在或已被管理员禁用，请联系平台管理员");
            return false;
        }
        int currentTokenVersion = (user.getTokenVersion() == null || user.getTokenVersion() < 1) ? 1 : user.getTokenVersion();
        if (payload.tokenVersion() != currentTokenVersion) {
            writeError(response, 401, "登录凭据已失效（密码已被重置或修改），请重新登录");
            return false;
        }

        String roleCode = UserContext.ROLE_ADMIN.equalsIgnoreCase(user.getRoleCode())
                ? UserContext.ROLE_ADMIN
                : UserContext.ROLE_OWNER;

        String uri = request.getRequestURI();
        // 平台管理接口与 @RequireAdmin 接口严格校验 ADMIN 角色
        if ((uri != null && uri.startsWith("/api/admin")) || hasRequireAdminAnnotation(handler)) {
            if (!UserContext.ROLE_ADMIN.equals(roleCode)) {
                writeError(response, 403, "无权访问平台管理接口");
                return false;
            }
        }

        Long resolvedStoreId = resolveAndVerifyStoreId(request, response, userId);
        if (resolvedStoreId == null) {
            if (response.isCommitted()) {
                return false;
            }
            // 仅允许门店管理、个人中心、认证与平台管理接口在尚无在营门店时访问，其余业务接口一律拒绝
            if (!isStoreOptionalUri(uri)) {
                writeError(response, 403, "当前账号暂无有效门店，请先在个人中心创建门店");
                return false;
            }
        }

        UserContext.set(userId, user.getUsername(), resolvedStoreId, roleCode);
        return true;
    }

    private boolean hasRequireAdminAnnotation(Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return false;
        }
        return method.hasMethodAnnotation(RequireAdmin.class)
                || method.getBeanType().isAnnotationPresent(RequireAdmin.class);
    }

    private boolean isStoreOptionalUri(String uri) {
        return uri != null && (uri.startsWith("/api/stores")
                || uri.startsWith("/api/user")
                || uri.startsWith("/api/auth")
                || uri.startsWith("/api/admin"));
    }

    /**
     * 解析并校验当前请求的门店归属权。
     */
    private Long resolveAndVerifyStoreId(HttpServletRequest request, HttpServletResponse response, Long userId) throws IOException {
        String storeHeader = request.getHeader("X-Store-Id");
        String uri = request.getRequestURI();
        if (StringUtils.hasText(storeHeader)) {
            Long reqStoreId;
            try {
                reqStoreId = Long.parseLong(storeHeader.trim());
            } catch (NumberFormatException ex) {
                if (isStoreOptionalUri(uri)) {
                    return findDefaultStoreId(userId);
                }
                writeError(response, 400, "无效的门店标识 X-Store-Id");
                return null;
            }
            StoreInfo store = storeInfoMapper.selectOne(
                    new LambdaQueryWrapper<StoreInfo>()
                            .eq(StoreInfo::getId, reqStoreId)
                            .eq(StoreInfo::getOwnerUserId, userId)
                            .eq(StoreInfo::getStatus, 1)
                            .last("LIMIT 1")
            );
            if (store == null) {
                // 若前端缓存的旧门店已被删/不可用，则对门店管理、个人中心及平台管理接口允许回退到默认门店
                if (isStoreOptionalUri(uri)) {
                    return findDefaultStoreId(userId);
                }
                writeError(response, 403, "无权访问该门店数据或门店已归档");
                return null;
            }
            return store.getId();
        }
        return findDefaultStoreId(userId);
    }

    private Long findDefaultStoreId(Long userId) {
        StoreInfo first = storeInfoMapper.selectOne(
                new LambdaQueryWrapper<StoreInfo>()
                        .eq(StoreInfo::getOwnerUserId, userId)
                        .eq(StoreInfo::getStatus, 1)
                        .orderByAsc(StoreInfo::getId)
                        .last("LIMIT 1")
        );
        return first == null ? null : first.getId();
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserContext.clear();
    }

    private void writeError(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(objectMapper.writeValueAsString(ApiResponse.fail(status, message)));
        response.getWriter().flush();
    }
}
