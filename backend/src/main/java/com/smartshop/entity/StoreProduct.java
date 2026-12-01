package com.smartshop.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商品/菜品基础信息实体，对应表 store_product。
 */
@Data
@TableName("store_product")
public class StoreProduct {

    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属门店 ID（多租户隔离键）。 */
    private Long storeId;

    /** 商品编码（如 SKU001）。 */
    private String skuCode;

    /** 商品名称。 */
    private String productName;

    /** 品类（招牌主食、现制饮品、小吃甜品、套餐）。 */
    private String category;

    /** 零售单价（元）。 */
    private BigDecimal unitPrice;

    /** 单位成本（元）。 */
    private BigDecimal unitCost;

    /** 保质期（天，用于损耗评估）。 */
    private Integer shelfLifeDays;

    /** 状态（1在售 0下架）。 */
    private Integer status;

    /** 创建时间。 */
    private LocalDateTime createdAt;
}
