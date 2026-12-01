package com.smartshop.controller;

import com.smartshop.common.ApiResponse;
import com.smartshop.service.AuthService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 用户认证 REST 控制器（注册、登录、演示账号一键免密登录）。
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    /**
     * 注册新账号并自动创建首家门店，注册后直接返回登录 Token。
     */
    @PostMapping("/register")
    public ApiResponse<Map<String, Object>> register(@RequestBody Map<String, Object> req) {
        return ApiResponse.ok(authService.register(req));
    }

    /**
     * 用户名 + 密码登录。
     */
    @PostMapping("/login")
    public ApiResponse<Map<String, Object>> login(@RequestBody Map<String, String> req) {
        return ApiResponse.ok(authService.login(req.get("username"), req.get("password")));
    }

    /**
     * 一键免密登录演示账号 demo（含两家不同业态门店，方便评委快速体验）。
     */
    @PostMapping("/demo-login")
    public ApiResponse<Map<String, Object>> demoLogin() {
        return ApiResponse.ok(authService.demoLogin());
    }
}
