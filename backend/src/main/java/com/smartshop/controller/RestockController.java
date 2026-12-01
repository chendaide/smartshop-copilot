package com.smartshop.controller;

import com.smartshop.common.ApiResponse;
import com.smartshop.entity.RestockPlan;
import com.smartshop.service.RestockService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 模块 3：多因子智能备货 REST 接口。
 */
@RestController
@RequestMapping("/api/restock")
@RequiredArgsConstructor
public class RestockController {

    private final RestockService restockService;

    /**
     * 生成指定日期、天气与节假日因子的智能备货建议。
     */
    @PostMapping("/generate")
    public ApiResponse<Map<String, Object>> generate(@RequestBody(required = false) GenerateRequest request) {
        LocalDate date = (request != null && request.getPlanDate() != null && !request.getPlanDate().isBlank())
                ? LocalDate.parse(request.getPlanDate())
                : LocalDate.now().plusDays(1);
        String weather = request != null ? request.getWeatherFactor() : "晴";
        Boolean isHoliday = request != null ? request.getIsHoliday() : null;
        return ApiResponse.ok(restockService.generatePlan(date, weather, isHoliday));
    }

    /**
     * 查询近期备货计划记录。
     */
    @GetMapping("/history")
    public ApiResponse<List<RestockPlan>> history() {
        return ApiResponse.ok(restockService.listRecentPlans());
    }

    @Data
    public static class GenerateRequest {
        /** 目标备货日期（YYYY-MM-DD）。 */
        private String planDate;
        /** 预期天气（晴/阴/雨/降温）。 */
        private String weatherFactor;
        /** 是否周末或节假日。 */
        private Boolean isHoliday;
    }
}
