package com.smartshop.monitor;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 华为云 ModelArts Studio（MaaS）运行态真实调用观测持有者。
 *
 * <p>解决仅靠配置推导 {@code REAL/MOCK} 导致“已配置 Key 但实际接口 404/超时降级，状态页仍显示在线”的问题，
 * 如实记录最近一次真实推理调用的状态、时间、耗时、脱敏错误摘要及累计成功/失败次数。</p>
 */
@Component
public class MaasRuntimeStatusHolder {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** MaaS 真实运行态枚举。 */
    public enum RuntimeState {
        /** 未配置 API Key，使用本地语义/模板引擎。 */
        MOCK,
        /** 已配置 API Key，尚未发生真实推理调用。 */
        READY,
        /** 最近一次真实推理调用成功。 */
        HEALTHY,
        /** 最近一次真实推理调用失败，已自动降级。 */
        DEGRADED
    }

    private volatile RuntimeState lastObservedState = RuntimeState.READY;
    private volatile LocalDateTime lastCallAt = null;
    private volatile Long lastLatencyMs = null;
    private volatile String lastError = null;
    private volatile String lastEndpoint = null;

    private final AtomicLong successCount = new AtomicLong(0L);
    private final AtomicLong failureCount = new AtomicLong(0L);

    /**
     * 记录一次真实 MaaS 调用成功。
     */
    public void recordSuccess(long latencyMs, String endpoint) {
        this.lastObservedState = RuntimeState.HEALTHY;
        this.lastCallAt = LocalDateTime.now();
        this.lastLatencyMs = Math.max(0L, latencyMs);
        this.lastError = null;
        this.lastEndpoint = sanitizeEndpoint(endpoint);
        this.successCount.incrementAndGet();
    }

    /**
     * 记录一次真实 MaaS 调用失败（已降级）。
     */
    public void recordFailure(String errorSummary, long latencyMs, String endpoint) {
        this.lastObservedState = RuntimeState.DEGRADED;
        this.lastCallAt = LocalDateTime.now();
        this.lastLatencyMs = Math.max(0L, latencyMs);
        this.lastError = sanitizeError(errorSummary);
        this.lastEndpoint = sanitizeEndpoint(endpoint);
        this.failureCount.incrementAndGet();
    }

    /**
     * 结合当前是否配置了 API Key 解析对外展示的真实运行态。
     */
    public RuntimeState resolveRuntimeState(boolean realConfigured) {
        if (!realConfigured) {
            return RuntimeState.MOCK;
        }
        return lastObservedState;
    }

    public String getLastCallAtText() {
        LocalDateTime ts = this.lastCallAt;
        return ts == null ? null : ts.format(TIME_FORMATTER);
    }

    public Long getLastLatencyMs() {
        return lastLatencyMs;
    }

    public String getLastError() {
        return lastError;
    }

    public String getLastEndpoint() {
        return lastEndpoint;
    }

    public long getSuccessCount() {
        return successCount.get();
    }

    public long getFailureCount() {
        return failureCount.get();
    }

    private String sanitizeEndpoint(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String trimmed = raw.trim();
        int qIdx = trimmed.indexOf('?');
        return qIdx > 0 ? trimmed.substring(0, qIdx) : trimmed;
    }

    private String sanitizeError(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "调用异常，已自动降级";
        }
        // 防止意外包含 Authorization Bearer 凭据，并截断超长响应体
        String cleaned = raw.replaceAll("(?i)Bearer\\s+[A-Za-z0-9._\\-]+", "Bearer ***")
                .replaceAll("[\\r\\n]+", " ")
                .trim();
        return cleaned.length() > 180 ? cleaned.substring(0, 180) + "..." : cleaned;
    }
}
