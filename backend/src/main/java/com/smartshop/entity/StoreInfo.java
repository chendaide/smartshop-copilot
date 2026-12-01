package com.smartshop.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 门店信息实体，对应表 store_info（多租户核心隔离维度）。
 */
@Data
@TableName("store_info")
public class StoreInfo {

    /** 门店主键 ID（多租户 store_id）。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 归属用户 ID。 */
    private Long ownerUserId;

    /** 门店名称。 */
    private String storeName;

    /** 门店业态（如：轻食餐吧、中式面馆、现制茶饮、社区零售）。 */
    private String industryType;

    /** 所在城市。 */
    private String city;

    /** 详细地址。 */
    private String address;

    /** 门店联系电话。 */
    private String contactPhone;

    /** 营业时间（如 09:00-22:00）。 */
    private String businessHours;

    /** 默认低毛利警戒红线（百分比，默认 25.00）。 */
    private BigDecimal marginThreshold;

    /** 状态（1在营 0归档/停用）。 */
    private Integer status;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    /** 更新时间。 */
    private LocalDateTime updatedAt;
}
