package com.smartshop.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 营销方案记录实体，对应表 marketing_campaign。
 */
@Data
@TableName("marketing_campaign")
public class MarketingCampaign {

    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属门店 ID（多租户隔离键）。 */
    private Long storeId;

    /** 目标推广商品。 */
    private String targetSku;

    /** 营销目标（清滞销/提复购/拉新客）。 */
    private String campaignGoal;

    /** 投放渠道（美团团购/抖音短视频/微信社群）。 */
    private String channel;

    /** 满减/组合定价策略。 */
    private String discountStrategy;

    /** AI 生成的营销文案。 */
    private String copywriting;

    /** 生成时间。 */
    private LocalDateTime createdAt;
}
