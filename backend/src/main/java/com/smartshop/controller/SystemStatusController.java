package com.smartshop.controller;

import com.smartshop.ai.MaasClient;
import com.smartshop.config.SmartShopProperties;
import com.smartshop.dto.SystemStatusVO;
import com.smartshop.monitor.DataSourceModeResolver;
import com.smartshop.monitor.MaasRuntimeStatusHolder;
import com.smartshop.monitor.RedisAvailabilityHolder;
import com.smartshop.monitor.RedisAvailabilityProbe;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 系统状态自检接口。
 *
 * <p>聚合数据源模式、Redis 三态（支持按需主动复检）、MaaS 配置态与最近一次真实调用观测态，
 * 避免“只看配置认为在线、实际调用已 404/超时降级”的误判。</p>
 */
@RestController
@RequestMapping("/api/system")
public class SystemStatusController {

    /** 应用标识。 */
    private static final String APP_NAME = "smart-shop-copilot-backend";

    /** 状态时间格式。 */
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final DataSourceModeResolver modeResolver;
    private final RedisAvailabilityHolder redisHolder;
    private final RedisAvailabilityProbe redisProbe;
    private final SmartShopProperties properties;
    private final MaasRuntimeStatusHolder maasRuntimeStatusHolder;
    private final MaasClient maasClient;

    @Autowired
    public SystemStatusController(DataSourceModeResolver modeResolver,
                                  RedisAvailabilityHolder redisHolder,
                                  RedisAvailabilityProbe redisProbe,
                                  SmartShopProperties properties,
                                  MaasRuntimeStatusHolder maasRuntimeStatusHolder,
                                  MaasClient maasClient) {
        this.modeResolver = modeResolver;
        this.redisHolder = redisHolder;
        this.redisProbe = redisProbe;
        this.properties = properties;
        this.maasRuntimeStatusHolder = maasRuntimeStatusHolder;
        this.maasClient = maasClient;
    }

    /**
     * 获取系统运行状态快照。
     *
     * @param reprobe 为 true 且 Redis 已开启时，先主动执行一次 PING 复检再返回最新状态
     * @return 系统状态视图对象
     */
    @GetMapping("/status")
    public SystemStatusVO status(@RequestParam(defaultValue = "false") boolean reprobe) {
        if (reprobe && redisProbe != null && properties.getRedis().isEnabled()) {
            redisProbe.probe();
        }
        boolean realConfigured = "REAL".equals(properties.getMaas().deriveMode());
        MaasRuntimeStatusHolder.RuntimeState runtimeState = maasRuntimeStatusHolder != null
                ? maasRuntimeStatusHolder.resolveRuntimeState(realConfigured)
                : (realConfigured ? MaasRuntimeStatusHolder.RuntimeState.READY : MaasRuntimeStatusHolder.RuntimeState.MOCK);

        SystemStatusVO vo = new SystemStatusVO();
        vo.setApp(APP_NAME);
        vo.setDatasourceMode(modeResolver.resolve());
        vo.setDatabaseHost(modeResolver.resolveHostPort());
        vo.setRedisState(redisHolder.getState().name());
        vo.setMaasMode(properties.getMaas().deriveMode());
        vo.setMaasRuntimeState(runtimeState.name());
        vo.setMaasModel(properties.getMaas().getModel());
        vo.setMaasEndpoint(maasClient != null ? maasClient.getResolvedEndpoint() : properties.getMaas().getEndpoint());
        if (maasRuntimeStatusHolder != null) {
            vo.setMaasLastCallAt(maasRuntimeStatusHolder.getLastCallAtText());
            vo.setMaasLastLatencyMs(maasRuntimeStatusHolder.getLastLatencyMs());
            vo.setMaasLastError(maasRuntimeStatusHolder.getLastError());
            vo.setMaasSuccessCount(maasRuntimeStatusHolder.getSuccessCount());
            vo.setMaasFailureCount(maasRuntimeStatusHolder.getFailureCount());
        }
        vo.setAiReadonlyDbIsolated(properties.getAiSql().hasDedicatedReadonlyAccount());
        vo.setCheckedAt(LocalDateTime.now().format(TIME_FORMATTER));
        return vo;
    }
}
