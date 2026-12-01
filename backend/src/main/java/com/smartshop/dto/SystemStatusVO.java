package com.smartshop.dto;

import lombok.Data;

/**
 * 工程自检状态视图对象。
 *
 * <p>属工程骨架基础设施，非业务 DTO。响应字段只增不改不删（阶段 5 前端将消费）。</p>
 */
@Data
public class SystemStatusVO {

    /** 应用标识。 */
    private String app;

    /** 数据源模式：本地 MySQL / 华为云 RDS / UNKNOWN。 */
    private String datasourceMode;

    /** 数据库主机（host:port）。 */
    private String databaseHost;

    /** Redis 三态：DISABLED / AVAILABLE / DEGRADED。 */
    private String redisState;

    /** MaaS 模式：MOCK / REAL。 */
    private String maasMode;

    /** 配置的推理模型名。 */
    private String maasModel;

    /** 状态生成时间（yyyy-MM-dd HH:mm:ss）。 */
    private String checkedAt;
}