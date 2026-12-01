package com.smartshop.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartshop.common.ApiResponse;
import com.smartshop.entity.StoreInfo;
import com.smartshop.mapper.StoreInfoMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 全局 JWT 鉴权与多租户门店归属校验拦截器。
 *
 * <p>核心职责：
 * 1. 校验请求头 {@code Authorization: Bearer <token>}，未登录或过期返回 401；
 * 2. 解析请求头 {@code X-Store-Id}，校验该门店确实归属于当前用户（防止跨租户越权）；
 * 3. 若未传 {@code X-Store-Id}，自动绑定该用户名下第一家在营门店；
 * 4. 请求完成后清理 {@link UserContext}。</p>
 */
@Component
@RequiredArgsConstructor
public class AuthInterceptor implements HandlerInterceptor {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtTokenService jwtTokenService;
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
        Long resolvedStoreId = resolveAndVerifyStoreId(request, response, userId);
        if (resolvedStoreId == null && response.isCommitted()) {
            return false;
        }

        UserContext.set(userId, payload.username(), resolvedStoreId);
        return true;
    }

    /**
     * 解析并校验当前请求的门店归属权。
     */
    private Long resolveAndVerifyStoreId(HttpServletRequest request, HttpServletResponse response, Long userId) throws IOException {
        String storeHeader = request.getHeader("X-Store-Id");
        if (StringUtils.hasText(storeHeader)) {
            Long reqStoreId;
            try {
                reqStoreId = Long.parseLong(storeHeader.trim());
            } catch (NumberFormatException ex) {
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
                // 若前端缓存的旧门店已被删/不可用，则对 /api/stores 和 /api/user 接口允许回退到默认门店
                String uri = request.getRequestURI();
                if (uri.startsWith("/api/stores") || uri.startsWith("/api/user")) {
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
