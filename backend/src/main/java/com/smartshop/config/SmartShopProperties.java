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

    /** 平台超级管理员显式引导配置组（默认关闭，禁止使用源码公开固定密码）。 */
    private Admin admin = new Admin();

    /** Text-to-SQL 执行边界与可选独立只读数据源配置组。 */
    private AiSql aiSql = new AiSql();

    /**
     * Text-to-SQL 执行边界与独立只读数据库账号配置组。
     */
    @Getter
    @Setter
    public static class AiSql {

        /** 单条 AI SQL 执行超时时间（秒，默认 5 秒）。 */
        private int queryTimeoutSeconds = 5;

        /** 单条 AI SQL 最大返回行数（默认 100 行）。 */
        private int maxRows = 100;

        /** 可选独立只读数据源 JDBC URL（留空时复用主库 URL）。 */
        private String readonlyUrl = "";

        /** 可选独立只读数据库用户名（仅授 SELECT 权限，云端对外部署强烈推荐）。 */
        private String readonlyUsername = "";

        /** 可选独立只读数据库密码。 */
        private String readonlyPassword = "";

        /** 是否配置了独立只读数据库账号。 */
        public boolean hasDedicatedReadonlyAccount() {
            return StringUtils.hasText(readonlyUsername);
        }
    }

    /**
     * 平台超级管理员显式引导配置组。
     */
    @Getter
    @Setter
    public static class Admin {

        /** 是否在启动期显式初始化平台超级管理员（默认 false，必须显式开启并提供独立强口令）。 */
        private boolean bootstrapEnabled = false;

        /** 引导初始化的管理员用户名（默认 admin，绝不对已存在的同名普通账号自动提权）。 */
        private String username = "admin";

        /** 引导初始化的管理员独立强密码（必须通过环境变量 ADMIN_BOOTSTRAP_PASSWORD 注入）。 */
        private String password = "";
    }

    /**
     * JWT 认证配置组。
     */
    @Getter
    @Setter
    public static class Jwt {

        /** JWT HS256 签名密钥（生产环境必须通过环境变量 JWT_SECRET 注入至少 32 字节强密钥）。 */
        private String secret = "";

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