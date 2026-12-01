package com.smartshop.monitor;

import com.smartshop.config.SmartShopProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 启动横幅日志器。
 *
 * <p>在应用就绪时输出结构化中文启动横幅，展示数据源模式、Redis 状态、MaaS 模式与服务端口。
 * 最低优先级执行（确保在 Redis 探测之后），横幅拼装或输出异常仅记录 WARN，绝不影响应用就绪状态。</p>
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class SmartShopStartupLogger implements ApplicationListener<ApplicationReadyEvent> {

    private static final Logger log = LoggerFactory.getLogger(SmartShopStartupLogger.class);

    private final DataSourceModeResolver modeResolver;
    private final RedisAvailabilityHolder redisHolder;
    private final SmartShopProperties properties;
    private final Environment environment;

    /**
     * 构造方法注入依赖。
     *
     * @param modeResolver 数据源模式解析器
     * @param redisHolder  Redis 三态持有者
     * @param properties   配置属性
     * @param environment  环境（读取端口）
     */
    public SmartShopStartupLogger(DataSourceModeResolver modeResolver,
                                  RedisAvailabilityHolder redisHolder,
                                  SmartShopProperties properties,
                                  Environment environment) {
        this.modeResolver = modeResolver;
        this.redisHolder = redisHolder;
        this.properties = properties;
        this.environment = environment;
    }

    /**
     * 应用就绪时输出启动横幅。
     *
     * @param event 应用就绪事件
     */
    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        try {
            String datasourceMode = modeResolver.resolve();
            String hostPort = modeResolver.resolveHostPort();
            String dbName = modeResolver.resolveDatabaseName();
            String redisStateText = describeRedisState();
            String maasModeText = describeMaasMode();
            String port = environment.getProperty("server.port", "8080");

            StringBuilder banner = new StringBuilder();
            banner.append(System.lineSeparator());
            banner.append("========= 智店副驾 · 后端服务启动完成 =========").append(System.lineSeparator());
            banner.append("数据源模式 : ").append(datasourceMode)
                    .append(" (").append(hostPort).append("/").append(dbName).append(")").append(System.lineSeparator());
            banner.append("Redis 状态 : ").append(redisStateText).append(System.lineSeparator());
            banner.append("MaaS 模式  : ").append(maasModeText).append(System.lineSeparator());
            banner.append("服务端口   : ").append(port).append(System.lineSeparator());
            banner.append("================================================");
            log.info(banner.toString());
        } catch (Exception e) {
            log.warn("启动横幅输出失败（不影响应用运行）：{}", e.getMessage());
        }
    }

    /**
     * 生成 Redis 状态描述文案。
     *
     * @return 中文状态描述
     */
    private String describeRedisState() {
        switch (redisHolder.getState()) {
            case AVAILABLE:
                return "可用";
            case DEGRADED:
                return "已降级 (直查数据库模式)";
            case DISABLED:
            default:
                return "未启用 (直查数据库模式)";
        }
    }

    /**
     * 生成 MaaS 模式描述文案。
     *
     * @return 中文模式描述
     */
    private String describeMaasMode() {
        if ("REAL".equals(properties.getMaas().deriveMode())) {
            return "真实 MaaS 模式";
        }
        return "演示 Mock 模式 (未配置 API Key)";
    }
}