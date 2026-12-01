package com.smartshop.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 经营异常告警记录实体，对应表 anomaly_alert。
 */
@Data
@TableName("anomaly_alert")
public class AnomalyAlert {

    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属门店 ID（多租户隔离键）。 */
    private Long storeId;

    /** 告警日期。 */
    private LocalDate alertDate;

    /** 告警类型（营收下滑/低毛利/滞销预警/渠道异常）。 */
    private String alertType;

    /** 严重等级（HIGH/MEDIUM/LOW）。 */
    private String severity;

    /** 涉及商品或渠道。 */
    private String targetName;

    /** 异常描述。 */
    private String description;

    /** AI 归因与整改建议。 */
    private String aiSuggestion;

    /** 处理状态（0未处理 1已处理）。 */
    private Integer status;

    /** 创建时间。 */
    private LocalDateTime createdAt;
}
