package com.smartshop.controller;

import com.smartshop.common.ApiResponse;
import com.smartshop.service.UserProfileService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 用户个人中心 REST 控制器。
 */
@RestController
@RequestMapping("/api/user")
@RequiredArgsConstructor
public class UserController {

    private final UserProfileService userProfileService;

    /**
     * 获取当前登录用户完整个人资料与经营统计。
     */
    @GetMapping("/profile")
    public ApiResponse<Map<String, Object>> getProfile() {
        return ApiResponse.ok(userProfileService.getProfile());
    }

    /**
     * 更新个人资料（昵称、手机号、邮箱、职位角色、个人简介、头像标识）。
     */
    @PutMapping("/profile")
    public ApiResponse<Map<String, Object>> updateProfile(@RequestBody Map<String, Object> req) {
        return ApiResponse.ok(userProfileService.updateProfile(req));
    }

    /**
     * 修改登录密码（需校验旧密码）。
     */
    @PutMapping("/password")
    public ApiResponse<String> changePassword(@RequestBody Map<String, String> req) {
        userProfileService.changePassword(req.get("oldPassword"), req.get("newPassword"));
        return ApiResponse.ok("密码修改成功，请妥善保管新密码");
    }
}
