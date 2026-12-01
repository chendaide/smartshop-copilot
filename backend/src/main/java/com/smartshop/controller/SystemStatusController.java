package com.smartshop.controller;

import com.smartshop.config.SmartShopProperties;
import com.smartshop.dto.SystemStatusVO;
import com.smartshop.monitor.DataSourceModeResolver;
import com.smartshop.monitor.RedisAvailabilityHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 系统状态自检接口。
 *
 * <p>工程自检基础设施，非业务接口。聚合运行模式快照（数据源模式、Redis 三态、MaaS 模式），
 * 用于验证环境变量切换是否生效。</p>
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
    private final SmartShopProperties properties;

    /**
     * 构造方法注入依赖。
     *
     * @param modeResolver 数据源模式解析器
     * @param redisHolder  Redis 三态持有者
     * @param properties   配置属性
     */
    public SystemStatusController(DataSourceModeResolver modeResolver,
                                  RedisAvailabilityHolder redisHolder,
                                  SmartShopProperties properties) {
        this.modeResolver = modeResolver;
        this.redisHolder = redisHolder;
        this.properties = properties;
    }

    /**
     * 获取系统运行状态快照。
     *
     * @return 系统状态视图对象
     */
    @GetMapping("/status")
    public SystemStatusVO status() {
        SystemStatusVO vo = new SystemStatusVO();
        vo.setApp(APP_NAME);
        vo.setDatasourceMode(modeResolver.resolve());
        vo.setDatabaseHost(modeResolver.resolveHostPort());
        vo.setRedisState(redisHolder.getState().name());
        vo.setMaasMode(properties.getMaas().deriveMode());
        vo.setMaasModel(properties.getMaas().getModel());
        vo.setCheckedAt(LocalDateTime.now().format(TIME_FORMATTER));
        return vo;
    }
}