package com.smartshop.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 智店副驾自定义配置属性绑定类。
 *
 * <p>绑定 application.yml 中 {@code smartshop.*} 命名空间下的全部配置，
 * 是各组件共享的唯一配置真相源。新增配置组时只需在此增加嵌套内部类，不破坏既有结构。</p>
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "smartshop")
public class SmartShopProperties {

    /** Redis 相关配置组。 */
    private Redis redis = new Redis();

    /** MaaS 大模型相关配置组。 */
    private Maas maas = new Maas();

    /** JWT 认证配置组。 */
    private Jwt jwt = new Jwt();

    /**
     * JWT 认证配置组。
     */
    @Getter
    @Setter
    public static class Jwt {

        /** JWT HS256 签名密钥（可通过环境变量 JWT_SECRET 覆盖）。 */
        private String secret = "smartshop-copilot-dev-jwt-secret-key-2026-huawei-ict";

        /** Token 有效天数（默认 7 天）。 */
        private int expireDays = 7;
    }

    /**
     * Redis 配置组。
     */
    @Getter
    @Setter
    public static class Redis {

        /** Redis 降级总开关：关闭时跳过 Redis 装配与健康检查，保证本地零依赖启动。 */
        private boolean enabled = false;
    }

    /**
     * MaaS 大模型配置组。
     */
    @Getter
    @Setter
    public static class Maas {

        /** MaaS API Key，为空（null/空串/纯空格）时进入演示 Mock 模式。 */
        private String apiKey = "";

        /** OpenAI 兼容的 MaaS 接入点地址。 */
        private String endpoint = "";

        /** 推理模型名称。 */
        private String model = "";

        /** 调用超时时间（毫秒）。 */
        private long timeout = 30000L;

        /**
         * 根据 API Key 是否空白推导 MaaS 运行模式（对 null 安全）。
         *
         * @return {@code MOCK} 表示演示 Mock 模式，{@code REAL} 表示真实 MaaS 模式
         */
        public String deriveMode() {
            return StringUtils.hasText(apiKey) ? "REAL" : "MOCK";
        }
    }
}