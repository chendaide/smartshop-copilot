package com.smartshop.monitor;

import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * Redis 可用性三态状态持有者。
 *
 * <p>决策 D2：以 volatile 单例状态 + 探测时间戳持有 Redis 运行状态，
 * 是启动横幅与自检接口的唯一状态真相源。缺省值为 {@link State#DISABLED}（探测前安全默认）。</p>
 */
@Component
public class RedisAvailabilityHolder {

    /**
     * Redis 三态枚举。
     */
    public enum State {
        /** 未启用（开关关闭，未发起连接）。 */
        DISABLED,
        /** 可用（探测成功）。 */
        AVAILABLE,
        /** 已降级（开启但不可达，直查数据库）。 */
        DEGRADED
    }

    /** 当前状态（volatile 保证可见性）。 */
    private volatile State state = State.DISABLED;

    /** 最近一次探测时间。 */
    private volatile LocalDateTime lastProbeAt = null;

    /**
     * 读取当前 Redis 状态。
     *
     * @return 当前三态
     */
    public State getState() {
        return state;
    }

    /**
     * 读取最近一次探测时间。
     *
     * @return 探测时间；未探测过返回 null
     */
    public LocalDateTime getLastProbeAt() {
        return lastProbeAt;
    }

    /** 标记 Redis 可用。 */
    public void markAvailable() {
        this.state = State.AVAILABLE;
        this.lastProbeAt = LocalDateTime.now();
    }

    /** 标记 Redis 已降级。 */
    public void markDegraded() {
        this.state = State.DEGRADED;
        this.lastProbeAt = LocalDateTime.now();
    }

    /** 标记 Redis 未启用。 */
    public void markDisabled() {
        this.state = State.DISABLED;
        this.lastProbeAt = LocalDateTime.now();
    }
}