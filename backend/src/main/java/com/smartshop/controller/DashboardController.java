package com.smartshop.controller;

import com.smartshop.common.ApiResponse;
import com.smartshop.entity.AnomalyAlert;
import com.smartshop.entity.StoreProduct;
import com.smartshop.service.CacheSupportService;
import com.smartshop.service.DashboardService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * 模块 1：经营诊断大屏与异常告警 REST 接口。
 */
@RestController
@RequestMapping("/api/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    private final DashboardService dashboardService;
    private final CacheSupportService cacheSupportService;

    /**
     * 获取经营诊断总览数据（支持 Redis 缓存命中与耗时对比）。
     */
    @GetMapping("/overview")
    public ApiResponse<Map<String, Object>> overview(
            @RequestParam(defaultValue = "30") int days,
            @RequestParam(defaultValue = "false") boolean forceRefresh) {
        return ApiResponse.ok(dashboardService.getOverview(days, forceRefresh));
    }

    /**
     * 获取并自动扫描经营异常告警列表（支持自定义毛利警戒红线与强制重扫）。
     */
    @GetMapping("/alerts")
    public ApiResponse<List<AnomalyAlert>> alerts(
            @RequestParam(defaultValue = "25") double marginThreshold,
            @RequestParam(defaultValue = "false") boolean forceRescan) {
        return ApiResponse.ok(dashboardService.scanAndListAlerts(marginThreshold, forceRescan));
    }

    /**
     * 将指定异常告警标记为已处理。
     */
    @PostMapping("/alerts/{id}/resolve")
    public ApiResponse<Boolean> resolveAlert(@PathVariable Long id) {
        return ApiResponse.ok(dashboardService.resolveAlert(id));
    }

    /**
     * 查询全部在售商品基础信息。
     */
    @GetMapping("/products")
    public ApiResponse<List<StoreProduct>> products() {
        return ApiResponse.ok(dashboardService.listProducts());
    }

    /**
     * 在线新增或修改商品单价/成本/保质期，实时联动毛利分析与异常扫描。
     */
    @PostMapping("/products")
    public ApiResponse<StoreProduct> saveProduct(@RequestBody StoreProduct product) {
        return ApiResponse.ok(dashboardService.saveOrUpdateProduct(product));
    }

    /**
     * 一键生成并下载 Markdown 格式《门店经营诊断报告》。
     */
    @GetMapping("/report")
    public ResponseEntity<byte[]> exportReport(
            @RequestParam(defaultValue = "30") int days,
            @RequestParam(defaultValue = "25") double marginThreshold) {
        String md = dashboardService.generateDiagnosisReport(days, marginThreshold);
        byte[] bytes = md.getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=smartshop_diagnosis_report.md")
                .contentType(MediaType.parseMediaType("text/markdown; charset=UTF-8"))
                .body(bytes);
    }

    /**
     * 手动清空看板缓存（用于现场演示“清缓存直查库 vs 缓存命中”耗时对比）。
     */
    @PostMapping("/cache/clear")
    public ApiResponse<String> clearCache() {
        cacheSupportService.clearDashboardCache();
        return ApiResponse.ok("已清空看板缓存，下一次查询将直连数据库");
    }
}
