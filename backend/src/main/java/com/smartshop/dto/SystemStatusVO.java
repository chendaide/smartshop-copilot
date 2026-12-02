package com.smartshop.dto;

import lombok.Data;

/**
 * 工程自检状态视图对象。
 *
 * <p>属工程骨架基础设施，响应字段遵循只增不删原则，同时聚合静态配置与真实运行态观测。</p>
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

    /** MaaS 配置模式：MOCK / REAL。 */
    private String maasMode;

    /** MaaS 实际运行态：MOCK / READY（已配置待调用） / HEALTHY（最近成功） / DEGRADED（最近降级）。 */
    private String maasRuntimeState;

    /** 配置的推理模型名。 */
    private String maasModel;

    /** 当前规范化后的 MaaS 接入点 URL（脱敏，不含凭据）。 */
    private String maasEndpoint;

    /** 最近一次真实 MaaS 调用时间（yyyy-MM-dd HH:mm:ss）。 */
    private String maasLastCallAt;

    /** 最近一次真实 MaaS 调用耗时（毫秒）。 */
    private Long maasLastLatencyMs;

    /** 最近一次真实 MaaS 失败降级原因（成功或未调用时为 null）。 */
    private String maasLastError;

    /** 进程启动以来真实 MaaS 调用成功次数。 */
    private Long maasSuccessCount;

    /** 进程启动以来真实 MaaS 调用失败降级次数。 */
    private Long maasFailureCount;

    /** Text-to-SQL 是否启用了独立只读数据库账号隔离。 */
    private Boolean aiReadonlyDbIsolated;

    /** 状态生成时间（yyyy-MM-dd HH:mm:ss）。 */
    private String checkedAt;
}
