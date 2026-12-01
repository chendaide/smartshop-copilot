package com.smartshop.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

/**
 * Redis 配置类。
 *
 * <p>决策 D5：仅在 {@code smartshop.redis.enabled=true} 时装配 JSON 序列化的 RedisTemplate；
 * 开关关闭时不创建自定义模板，避免无谓的序列化器初始化。</p>
 *
 * <p>决策 D1：不排除 RedisAutoConfiguration，依赖 Lettuce 惰性连接，
 * 保证启动期不触碰 Redis（未启用或不可达均不影响启动）。</p>
 */
@Configuration
public class RedisConfig {

    /**
     * 条件装配 JSON 序列化的 RedisTemplate。
     *
     * @param connectionFactory Redis 连接工厂（Lettuce 惰性连接）
     * @return 使用 String key、JSON value 序列化的 RedisTemplate
     */
    @Bean
    @ConditionalOnProperty(name = "smartshop.redis.enabled", havingValue = "true")
    public RedisTemplate<String, Object> redisTemplate(RedisConnectionFactory connectionFactory) {
        RedisTemplate<String, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(connectionFactory);
        StringRedisSerializer stringSerializer = new StringRedisSerializer();
        GenericJackson2JsonRedisSerializer jsonSerializer = new GenericJackson2JsonRedisSerializer();
        template.setKeySerializer(stringSerializer);
        template.setHashKeySerializer(stringSerializer);
        template.setValueSerializer(jsonSerializer);
        template.setHashValueSerializer(jsonSerializer);
        template.afterPropertiesSet();
        return template;
    }
}