package com.smartshop.monitor;

import com.smartshop.config.SmartShopProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.stereotype.Component;

/**
 * Redis 就绪后可用性探测器。
 *
 * <p>决策 D4 + D2：监听 {@link ApplicationReadyEvent}，在应用就绪后执行单次短超时探测。
 * 开关关闭时直接标记 DISABLED 且不发起连接；探测失败仅标记 DEGRADED 并输出 WARN，
 * 绝不向上抛出，保证 Redis 不可达不影响启动。</p>
 */
@Component
public class RedisAvailabilityProbe {

    private static final Logger log = LoggerFactory.getLogger(RedisAvailabilityProbe.class);

    private final SmartShopProperties properties;
    private final RedisAvailabilityHolder holder;
    private final RedisConnectionFactory connectionFactory;

    /**
     * 构造方法注入依赖。
     *
     * @param properties        配置属性
     * @param holder            Redis 三态状态持有者
     * @param connectionFactory Redis 连接工厂（Lettuce 惰性连接）
     */
    public RedisAvailabilityProbe(SmartShopProperties properties,
                                  RedisAvailabilityHolder holder,
                                  RedisConnectionFactory connectionFactory) {
        this.properties = properties;
        this.holder = holder;
        this.connectionFactory = connectionFactory;
    }

    /**
     * 应用就绪后执行 Redis 可用性探测（最高优先级，先于启动横幅执行）。
     *
     * @param event 应用就绪事件
     */
    @EventListener(ApplicationReadyEvent.class)
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public void onApplicationReady(ApplicationReadyEvent event) {
        probe();
    }

    /**
     * 执行单次 Redis 探测，结果写入状态持有者。
     */
    public void probe() {
        if (!properties.getRedis().isEnabled()) {
            holder.markDisabled();
            return;
        }
        RedisConnection connection = null;
        try {
            connection = connectionFactory.getConnection();
            String pong = connection.ping();
            if ("PONG".equalsIgnoreCase(pong)) {
                holder.markAvailable();
                log.info("Redis 探测成功，缓存状态：可用");
            } else {
                holder.markDegraded();
                log.warn("Redis 探测返回异常响应（{}），已降级为直查数据库", pong);
            }
        } catch (Exception e) {
            holder.markDegraded();
            log.warn("Redis 不可用，已降级为直查数据库：{}", e.getMessage());
        } finally {
            if (connection != null) {
                try {
                    connection.close();
                } catch (Exception ignored) {
                    // 关闭连接异常可忽略
                }
            }
        }
    }
}