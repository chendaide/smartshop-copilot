package com.smartshop.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartshop.config.SmartShopProperties;
import lombok.extern.slf4j.Slf4j;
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
 * 2. 当 Key 为空或外部网络异常时，返回 {@link Optional#empty()} 由上层平滑降级为本地演示引擎，
 *    确保开发演示阶段零阻塞。</p>
 */
@Slf4j
@Component
public class MaasClient {

    private final SmartShopProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public MaasClient(SmartShopProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * 判断当前是否已配置真实华为云 MaaS API Key。
     */
    public boolean isRealMode() {
        return "REAL".equals(properties.getMaas().deriveMode());
    }

    /**
     * 调用华为云 MaaS 对话补全接口。
     *
     * @param systemPrompt 系统角色提示词
     * @param userPrompt   用户业务提示词
     * @param temperature  采样温度（Text-to-SQL 建议 0.1，营销文案建议 0.7）
     * @return 成功时返回模型输出文本；未配置 Key 或调用异常时返回 empty
     */
    public Optional<String> chat(String systemPrompt, String userPrompt, double temperature) {
        if (!isRealMode()) {
            return Optional.empty();
        }
        String endpoint = normalizeEndpoint(properties.getMaas().getEndpoint());
        String apiKey = properties.getMaas().getApiKey().trim();
        String model = StringUtils.hasText(properties.getMaas().getModel())
                ? properties.getMaas().getModel().trim()
                : "DeepSeek-V3";
        long timeoutMs = Math.max(5000L, properties.getMaas().getTimeout());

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
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("华为云 MaaS 调用返回非 2xx 状态码: {}, body={}", response.statusCode(), response.body());
                return Optional.empty();
            }

            JsonNode root = objectMapper.readTree(response.body());
            JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
            if (contentNode.isMissingNode() || !StringUtils.hasText(contentNode.asText())) {
                log.warn("华为云 MaaS 返回内容为空: {}", response.body());
                return Optional.empty();
            }
            // 自动剥离推理模型可能输出的 <think>...</think> 思考标签，防止干扰 SQL 与文案解析
            String cleaned = contentNode.asText().replaceAll("(?s)<think>.*?</think>", "").trim();
            return StringUtils.hasText(cleaned) ? Optional.of(cleaned) : Optional.empty();
        } catch (Exception ex) {
            log.warn("调用华为云 MaaS 异常，将优雅降级至本地引擎: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 规范化 Endpoint，兼容用户仅配置 Base URL（如 .../openai/v1）或完整路径（.../chat/completions）。
     */
    private String normalizeEndpoint(String rawEndpoint) {
        String ep = StringUtils.hasText(rawEndpoint)
                ? rawEndpoint.trim()
                : "https://api.modelarts-maas.com/openai/v1/chat/completions";
        if (ep.endsWith("/chat/completions")) {
            return ep;
        }
        return ep.endsWith("/") ? ep + "chat/completions" : ep + "/chat/completions";
    }
}
