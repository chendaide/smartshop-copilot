package com.smartshop.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartshop.config.SmartShopProperties;
import com.smartshop.monitor.MaasRuntimeStatusHolder;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 华为云 ModelArts Studio（MaaS）大模型调用客户端。
 *
 * <p>严格遵循 OpenAI 兼容协议 {@code POST /chat/completions}：
 * 1. 当环境变量 {@code MAAS_API_KEY} 已配置时，直接调用华为云 MaaS 推理接口；
 * 2. 每次真实调用均将结果写入 {@link MaasRuntimeStatusHolder}，确保系统状态页如实反映最近一次真实调用成功/降级状态；
 * 3. 当 Key 为空或外部网络异常时，由上层平滑降级并向前端透出降级原因，确保演示零阻塞且绝不误导演示者。</p>
 */
@Slf4j
@Component
public class MaasClient {

    public static final String DEFAULT_MAAS_ENDPOINT = "https://api.modelarts-maas.com/openai/v1/chat/completions";

    private final SmartShopProperties properties;
    private final ObjectMapper objectMapper;
    private final MaasRuntimeStatusHolder runtimeStatusHolder;
    private final HttpClient httpClient;

    @Autowired
    public MaasClient(SmartShopProperties properties,
                      ObjectMapper objectMapper,
                      MaasRuntimeStatusHolder runtimeStatusHolder) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.runtimeStatusHolder = runtimeStatusHolder != null ? runtimeStatusHolder : new MaasRuntimeStatusHolder();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /** 兼容单元测试的两参构造器。 */
    public MaasClient(SmartShopProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, new MaasRuntimeStatusHolder());
    }

    /**
     * 判断当前是否已配置真实华为云 MaaS API Key。
     */
    public boolean isRealMode() {
        return "REAL".equals(properties.getMaas().deriveMode());
    }

    /**
     * 获取规范化后的当前 MaaS 接入地址（用于状态观测与排障核对）。
     */
    public String getResolvedEndpoint() {
        return normalizeEndpoint(properties.getMaas().getEndpoint());
    }

    /**
     * 调用华为云 MaaS 对话补全接口（兼容历史 Optional 返回）。
     */
    public Optional<String> chat(String systemPrompt, String userPrompt, double temperature) {
        CallResult res = chatWithMeta(systemPrompt, userPrompt, temperature);
        return res.isSuccess() ? Optional.of(res.getContent()) : Optional.empty();
    }

    /**
     * 调用华为云 MaaS 对话补全接口，并返回包含降级原因与耗时的结构化调用元数据。
     */
    public CallResult chatWithMeta(String systemPrompt, String userPrompt, double temperature) {
        if (!isRealMode()) {
            return CallResult.mock();
        }
        String endpoint = normalizeEndpoint(properties.getMaas().getEndpoint());
        String apiKey = properties.getMaas().getApiKey().trim();
        String model = StringUtils.hasText(properties.getMaas().getModel())
                ? properties.getMaas().getModel().trim()
                : "DeepSeek-V3";
        long timeoutMs = Math.max(5000L, properties.getMaas().getTimeout());
        long startMs = System.currentTimeMillis();

        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("model", model);
            payload.put("temperature", temperature);
            payload.put("stream", false);
            payload.put("messages", List.of(
                    Map.of("role", "system", "content", systemPrompt),
                    Map.of("role", "user", "content", userPrompt)
            ));

            String requestBody = objectMapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long latencyMs = System.currentTimeMillis() - startMs;
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String errMsg = "HTTP " + response.statusCode() + "（请核对部署区域 MAAS_ENDPOINT、模型名与 API Key）";
                log.warn("华为云 MaaS 调用返回非 2xx 状态码: status={}, endpoint={}, body={}",
                        response.statusCode(), endpoint, response.body());
                runtimeStatusHolder.recordFailure(errMsg, latencyMs, endpoint);
                return CallResult.degraded(errMsg, latencyMs);
            }

            JsonNode root = objectMapper.readTree(response.body());
            JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
            if (contentNode.isMissingNode() || !StringUtils.hasText(contentNode.asText())) {
                String errMsg = "MaaS 响应内容为空";
                log.warn("华为云 MaaS 返回内容为空: {}", response.body());
                runtimeStatusHolder.recordFailure(errMsg, latencyMs, endpoint);
                return CallResult.degraded(errMsg, latencyMs);
            }
            // 自动剥离推理模型可能输出的 <think>...</think> 思考标签，防止干扰 SQL 与文案解析
            String cleaned = contentNode.asText().replaceAll("(?s)<think>.*?</think>", "").trim();
            if (!StringUtils.hasText(cleaned)) {
                String errMsg = "MaaS 响应去除思考标签后内容为空";
                runtimeStatusHolder.recordFailure(errMsg, latencyMs, endpoint);
                return CallResult.degraded(errMsg, latencyMs);
            }
            runtimeStatusHolder.recordSuccess(latencyMs, endpoint);
            return CallResult.success(cleaned, latencyMs);
        } catch (Exception ex) {
            long latencyMs = System.currentTimeMillis() - startMs;
            String errMsg = "网络或超时异常：" + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
            log.warn("调用华为云 MaaS 异常，将优雅降级至本地引擎: endpoint={}, err={}", endpoint, ex.getMessage());
            runtimeStatusHolder.recordFailure(errMsg, latencyMs, endpoint);
            return CallResult.degraded(errMsg, latencyMs);
        }
    }

    /**
     * 规范化 Endpoint，兼容用户仅配置 Base URL（如 .../openai/v1 或区域接入点）或完整路径（.../chat/completions）。
     */
    private String normalizeEndpoint(String rawEndpoint) {
        String ep = StringUtils.hasText(rawEndpoint)
                ? rawEndpoint.trim()
                : DEFAULT_MAAS_ENDPOINT;
        if (ep.endsWith("/chat/completions")) {
            return ep;
        }
        return ep.endsWith("/") ? ep + "chat/completions" : ep + "/chat/completions";
    }

    /**
     * MaaS 推理调用结构化结果。
     */
    @Getter
    @AllArgsConstructor
    public static class CallResult {
        /** 是否成功拿到真实 MaaS 回复。 */
        private final boolean success;
        /** 回复正文（仅成功时非空）。 */
        private final String content;
        /** 当前是否配置了真实 API Key。 */
        private final boolean realConfigured;
        /** 失败降级原因（仅失败时非空）。 */
        private final String errorMessage;
        /** 本次调用耗时（毫秒）。 */
        private final long latencyMs;

        public static CallResult mock() {
            return new CallResult(false, null, false, null, 0L);
        }

        public static CallResult success(String content, long latencyMs) {
            return new CallResult(true, content, true, null, latencyMs);
        }

        public static CallResult degraded(String errorMessage, long latencyMs) {
            return new CallResult(false, null, true, errorMessage, latencyMs);
        }
    }
}
