package com.smartshop.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 门店销售订单流水实体，对应表 sales_order。
 */
@Data
@TableName("sales_order")
public class SalesOrder {

    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属门店 ID（多租户隔离键）。 */
    private Long storeId;

    /** 所属账单导入批次 ID（支持单批次精准回滚）。 */
    private Long batchId;

    /** 订单编号。 */
    private String orderNo;

    /** 销售日期。 */
    private LocalDate saleDate;

    /** 销售小时（0-23）。 */
    private Integer saleHour;

    /** 渠道（堂食、美团外卖、饿了么、小程序）。 */
    private String channel;

    /** 商品编码。 */
    private String skuCode;

    /** 商品名称。 */
    private String productName;

    /** 销售数量。 */
    private Integer quantity;

    /** 实收金额（元）。 */
    private BigDecimal revenue;

    /** 成本金额（元）。 */
    private BigDecimal costAmount;

    /** 毛利额（元）。 */
    private BigDecimal profit;

    /** 当日天气。 */
    private String weather;

    /** 是否周末/节假日（1是 0否）。 */
    private Integer isWeekend;

    /** 账单行稳定幂等指纹（含原始业务日期与行内序号，用于数据库层原子去重）。 */
    private String rowFingerprint;

    /** 入库时间。 */
    private LocalDateTime createdAt;
}
