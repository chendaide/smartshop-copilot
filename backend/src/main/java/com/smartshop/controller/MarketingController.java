package com.smartshop.controller;

import com.smartshop.common.ApiResponse;
import com.smartshop.entity.MarketingCampaign;
import com.smartshop.service.MarketingService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 模块 3：AI 一键营销方案与推广文案 REST 接口。
 */
@RestController
@RequestMapping("/api/marketing")
@RequiredArgsConstructor
public class MarketingController {

    private final MarketingService marketingService;

    /**
     * 为指定商品生成定价策略与渠道推广文案（支持可选指定搭售搭档 anchorSkuCode）。
     */
    @PostMapping("/generate")
    public ApiResponse<Map<String, Object>> generate(@RequestBody(required = false) MarketingRequest request) {
        String skuCode = request != null ? request.getSkuCode() : null;
        String goal = request != null ? request.getCampaignGoal() : "清滞销";
        String channel = request != null ? request.getChannel() : "美团团购";
        String anchorSkuCode = request != null ? request.getAnchorSkuCode() : null;
        return ApiResponse.ok(marketingService.generateCampaign(skuCode, goal, channel, anchorSkuCode));
    }

    /**
     * 获取历史营销方案列表。
     */
    @GetMapping("/list")
    public ApiResponse<List<MarketingCampaign>> list() {
        return ApiResponse.ok(marketingService.listCampaigns());
    }

    @Data
    public static class MarketingRequest {
        /** 商品编码（如 SKU011）。 */
        private String skuCode;
        /** 营销目标（清滞销/提复购/拉新客）。 */
        private String campaignGoal;
        /** 投放渠道（美团团购/抖音短视频/微信社群）。 */
        private String channel;
        /** 可选：老板手动指定或一键切换的套餐搭档 SKU 编码。 */
        private String anchorSkuCode;
    }
}
