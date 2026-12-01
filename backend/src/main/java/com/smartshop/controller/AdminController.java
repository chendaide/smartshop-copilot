package com.smartshop.controller;

import com.smartshop.auth.RequireAdmin;
import com.smartshop.common.ApiResponse;
import com.smartshop.service.AdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 平台超级管理员控制台 REST 控制器（仅 roleCode = ADMIN 可访问）。
 */
@RequireAdmin
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminController {

    private final AdminService adminService;

    /**
     * 获取全平台治理汇总指标（总用户数、在营门店数、累计订单、导入批次等）。
     */
    @GetMapping("/overview")
    public ApiResponse<Map<String, Object>> overview() {
        return ApiResponse.ok(adminService.getOverview());
    }

    /**
     * 查询全平台用户列表（脱敏，附带名下门店数与累计订单量）。
     */
    @GetMapping("/users")
    public ApiResponse<List<Map<String, Object>>> listUsers(
            @RequestParam(required = false) String keyword) {
        return ApiResponse.ok(adminService.listUsers(keyword));
    }

    /**
     * 启用或禁用指定用户账号。
     */
    @PutMapping("/users/{id}/status")
    public ApiResponse<Map<String, Object>> updateUserStatus(
            @PathVariable Long id,
            @RequestBody Map<String, Object> req) {
        Object statusObj = req == null ? null : req.get("status");
        Integer status = statusObj == null ? null : Integer.parseInt(String.valueOf(statusObj));
        return ApiResponse.ok(adminService.updateUserStatus(id, status));
    }

    /**
     * 重置指定用户登录密码（必须显式传入独立强临时密码，重置后立即撤销该账号既有会话）。
     */
    @PostMapping("/users/{id}/reset-password")
    public ApiResponse<Map<String, Object>> resetUserPassword(
            @PathVariable Long id,
            @RequestBody Map<String, String> req) {
        String newPassword = req == null ? null : req.get("newPassword");
        return ApiResponse.ok(adminService.resetUserPassword(id, newPassword));
    }

    /**
     * 彻底删除指定用户及其名下全部门店与经营数据（禁止删除当前管理员与最后一位 ADMIN）。
     */
    @DeleteMapping("/users/{id}")
    public ApiResponse<Map<String, Object>> deleteUser(@PathVariable Long id) {
        return ApiResponse.ok(adminService.deleteUser(id));
    }

    /**
     * 跨租户查询全平台所有门店列表。
     */
    @GetMapping("/stores")
    public ApiResponse<List<Map<String, Object>>> listStores(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer status) {
        return ApiResponse.ok(adminService.listStores(keyword, status));
    }

    /**
     * 管理员一键清空任意门店的全部业务数据（恢复空白门店并清理缓存）。
     */
    @PostMapping("/stores/{storeId}/clear-data")
    public ApiResponse<Map<String, Object>> clearStoreData(@PathVariable Long storeId) {
        return ApiResponse.ok(adminService.clearStoreData(storeId));
    }

    /**
     * 管理员归档清理测试废店。
     */
    @DeleteMapping("/stores/{storeId}")
    public ApiResponse<Map<String, Object>> archiveStore(@PathVariable Long storeId) {
        return ApiResponse.ok(adminService.archiveStore(storeId));
    }

    /**
     * 查询全平台账单导入批次审计日志。
     */
    @GetMapping("/batches")
    public ApiResponse<List<Map<String, Object>>> listBatches(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "50") int limit) {
        return ApiResponse.ok(adminService.listBatches(keyword, status, limit));
    }

    /**
     * 管理员跨门店撤销指定错误导入批次。
     */
    @PostMapping("/batches/{batchId}/rollback")
    public ApiResponse<Map<String, Object>> rollbackBatch(@PathVariable Long batchId) {
        return ApiResponse.ok(adminService.rollbackBatch(batchId));
    }
}
