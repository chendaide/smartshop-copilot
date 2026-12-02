package com.smartshop.service;

import com.smartshop.auth.UserContext;
import com.smartshop.monitor.RedisAvailabilityHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 缓存与会话记忆统一支撑服务（多门店隔离版）。
 *
 * <p>优先使用华为云 Redis（当 {@code smartshop.redis.enabled=true} 且探测可用时）：
 * <ul>
 *     <li>看板聚合缓存：{@code smartshop:dashboard:overview:{storeId}:{days}}（TTL 300s）</li>
 *     <li>热销 SKU 排行榜：{@code smartshop:rank:hot_sku:{storeId}}（Redis ZSet）</li>
 *     <li>AI 多轮对话记忆：{@code smartshop:chat:session:{storeId}:{sessionId}}（Redis List，保留最近 6 轮）</li>
 * </ul>
 * 当本地未开启 Redis 或云端 Redis 临时不可达时，自动平滑降级为进程内轻量缓存。</p>
 */
@Slf4j
@Service
public class CacheSupportService {

    private static final String OVERVIEW_KEY_PREFIX = "smartshop:dashboard:overview:";
    private static final String HOT_SKU_ZSET_PREFIX = "smartshop:rank:hot_sku:";
    private static final String CHAT_SESSION_PREFIX = "smartshop:chat:session:";

    private final RedisTemplate<String, Object> redisTemplate;
    private final RedisAvailabilityHolder redisHolder;

    /** 本地降级缓存（仅在 Redis 关闭或不可用时启用）。 */
    private final Map<String, LocalCacheEntry> localCache = new ConcurrentHashMap<>();
    private final Map<String, List<String>> localChatHistory = new ConcurrentHashMap<>();

    public CacheSupportService(ObjectProvider<RedisTemplate<String, Object>> redisTemplateProvider,
                               RedisAvailabilityHolder redisHolder) {
        this.redisTemplate = redisTemplateProvider.getIfAvailable();
        this.redisHolder = redisHolder;
    }

    /**
     * 判断当前是否走真实 Redis 实例。
     */
    public boolean isUsingRealRedis() {
        return redisTemplate != null && redisHolder.getState() == RedisAvailabilityHolder.State.AVAILABLE;
    }

    /**
     * 获取当前缓存引擎名称（便于前端徽章展示）。
     */
    public String getCacheProviderName() {
        return isUsingRealRedis() ? "华为云 Redis" : "本地降级缓存（待切华为云 Redis）";
    }

    /**
     * 读取指定门店的经营看板聚合缓存。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getDashboardOverview(Long storeId, int days) {
        String key = buildOverviewKey(storeId, days);
        if (isUsingRealRedis()) {
            try {
                Object val = redisTemplate.opsForValue().get(key);
                if (val instanceof Map<?, ?> map) {
                    return (Map<String, Object>) map;
                }
            } catch (Exception ex) {
                log.warn("读取 Redis 看板缓存失败，降级查库: {}", ex.getMessage());
                redisHolder.markDegraded();
            }
            return null;
        }
        LocalCacheEntry entry = localCache.get(key);
        if (entry != null && !entry.isExpired()) {
            return (Map<String, Object>) entry.value();
        }
        localCache.remove(key);
        return null;
    }

    /**
     * 写入指定门店的经营看板聚合缓存（默认 TTL 300 秒）。
     */
    public void putDashboardOverview(Long storeId, int days, Map<String, Object> data) {
        String key = buildOverviewKey(storeId, days);
        if (isUsingRealRedis()) {
            try {
                redisTemplate.opsForValue().set(key, data, Duration.ofSeconds(300));
                return;
            } catch (Exception ex) {
                log.warn("写入 Redis 看板缓存失败，降级本地缓存: {}", ex.getMessage());
                redisHolder.markDegraded();
            }
        }
        localCache.put(key, new LocalCacheEntry(data, System.currentTimeMillis() + 300_000L));
    }

    /**
     * 写入指定门店的热销 SKU 排行榜到 Redis ZSet。
     */
    public void updateHotSkuRank(Long storeId, List<Map<String, Object>> skuMatrix) {
        if (!isUsingRealRedis() || skuMatrix == null || skuMatrix.isEmpty()) {
            return;
        }
        String zsetKey = HOT_SKU_ZSET_PREFIX + safeStoreId(storeId);
        try {
            redisTemplate.delete(zsetKey);
            for (Map<String, Object> row : skuMatrix) {
                String name = String.valueOf(row.getOrDefault("productName", ""));
                double qty = row.get("totalQuantity") == null ? 0.0 : Double.parseDouble(String.valueOf(row.get("totalQuantity")));
                redisTemplate.opsForZSet().add(zsetKey, name, qty);
            }
            redisTemplate.expire(zsetKey, Duration.ofMinutes(10));
        } catch (Exception ex) {
            log.warn("更新 Redis ZSet 热销榜失败: {}", ex.getMessage());
        }
    }

    /**
     * 主动清空当前上下文门店的看板缓存。
     */
    public void clearDashboardCache() {
        clearDashboardCache(UserContext.getStoreId());
    }

    /**
     * 主动清空指定门店的看板缓存（仅清理当前门店，不影响其他租户）。
     */
    public void clearDashboardCache(Long storeId) {
        Long sid = safeStoreId(storeId);
        int[] supportedDays = new int[]{0, 7, 14, 30, 90, 180};
        for (int d : supportedDays) {
            localCache.remove(buildOverviewKey(sid, d));
        }
        if (isUsingRealRedis()) {
            try {
                for (int d : supportedDays) {
                    redisTemplate.delete(buildOverviewKey(sid, d));
                }
                redisTemplate.delete(HOT_SKU_ZSET_PREFIX + sid);
            } catch (Exception ex) {
                log.warn("清理 Redis 看板缓存失败: {}", ex.getMessage());
            }
        }
    }

    /**
     * 追加指定门店的 AI 多轮对话历史（保留最近 6 轮，TTL 30 分钟）。
     */
    public void appendChatHistory(Long storeId, String sessionId, String userQuestion, String briefAnswer) {
        String key = CHAT_SESSION_PREFIX + safeStoreId(storeId) + ":" + sessionId;
        String item = "Q: " + userQuestion + " | A: " + briefAnswer;
        if (isUsingRealRedis()) {
            try {
                redisTemplate.opsForList().rightPush(key, item);
                redisTemplate.opsForList().trim(key, -6, -1);
                redisTemplate.expire(key, Duration.ofMinutes(30));
                return;
            } catch (Exception ex) {
                log.warn("写入 Redis 会话记忆失败: {}", ex.getMessage());
            }
        }
        localChatHistory.compute(key, (k, v) -> {
            List<String> list = v == null ? new ArrayList<>() : new ArrayList<>(v);
            list.add(item);
            if (list.size() > 6) {
                list = list.subList(list.size() - 6, list.size());
            }
            return list;
        });
    }

    /**
     * 读取指定门店会话的最近多轮记忆。
     */
    public List<String> getChatHistory(Long storeId, String sessionId) {
        String key = CHAT_SESSION_PREFIX + safeStoreId(storeId) + ":" + sessionId;
        if (isUsingRealRedis()) {
            try {
                List<Object> raw = redisTemplate.opsForList().range(key, -6, -1);
                if (raw == null) {
                    return Collections.emptyList();
                }
                return raw.stream().map(String::valueOf).toList();
            } catch (Exception ex) {
                log.warn("读取 Redis 会话记忆失败: {}", ex.getMessage());
            }
        }
        return localChatHistory.getOrDefault(key, Collections.emptyList());
    }

    private String buildOverviewKey(Long storeId, int days) {
        return OVERVIEW_KEY_PREFIX + safeStoreId(storeId) + ":" + days;
    }

    private Long safeStoreId(Long storeId) {
        return storeId == null ? 1L : storeId;
    }

    private record LocalCacheEntry(Object value, long expireAtMs) {
        boolean isExpired() {
            return System.currentTimeMillis() > expireAtMs;
        }
    }
}
