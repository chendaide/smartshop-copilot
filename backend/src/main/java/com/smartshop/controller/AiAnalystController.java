package com.smartshop.controller;

import com.smartshop.common.ApiResponse;
import com.smartshop.entity.AiChatLog;
import com.smartshop.service.AiAnalystService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 模块 2：安全可控 Text-to-SQL 对话式经营分析 REST 接口。
 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
public class AiAnalystController {

    private final AiAnalystService aiAnalystService;

    /**
     * 发起自然语言经营问答。
     */
    @PostMapping("/ask")
    public ApiResponse<Map<String, Object>> ask(@RequestBody AskRequest request) {
        return ApiResponse.ok(aiAnalystService.ask(request.getQuestion(), request.getSessionId()));
    }

    /**
     * 查询最近的对话与安全校验审计日志。
     */
    @GetMapping("/logs")
    public ApiResponse<List<AiChatLog>> logs() {
        return ApiResponse.ok(aiAnalystService.listRecentLogs());
    }

    /**
     * 获取 Text-to-SQL 量化评测指标（成功率、拦截数、平均耗时）。
     */
    @GetMapping("/metrics")
    public ApiResponse<Map<String, Object>> metrics() {
        return ApiResponse.ok(aiAnalystService.getMetrics());
    }

    @Data
    public static class AskRequest {
        /** 用户自然语言提问。 */
        private String question;
        /** 会话 ID（可选，用于 Redis 多轮记忆）。 */
        private String sessionId;
    }
}
