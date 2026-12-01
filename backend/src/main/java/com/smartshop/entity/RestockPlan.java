package com.smartshop.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 智能备货建议记录实体，对应表 restock_plan。
 */
@Data
@TableName("restock_plan")
public class RestockPlan {

    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属门店 ID（多租户隔离键）。 */
    private Long storeId;

    /** 目标备货日期。 */
    private LocalDate planDate;

    /** 预期天气因子。 */
    private String weatherFactor;

    /** 是否周末/节假日（1是 0否）。 */
    private Integer isHoliday;

    /** 商品编码。 */
    private String skuCode;

    /** 商品名称。 */
    private String productName;

    /** 传统固定经验备货量。 */
    private Integer baselineQty;

    /** AI 多因子建议备货量。 */
    private Integer recommendedQty;

    /** 预测依据说明。 */
    private String reason;

    /** 生成时间。 */
    private LocalDateTime createdAt;
}
