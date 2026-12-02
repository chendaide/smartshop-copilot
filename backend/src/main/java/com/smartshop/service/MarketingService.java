package com.smartshop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartshop.ai.MaasClient;
import com.smartshop.auth.UserContext;
import com.smartshop.entity.AnomalyAlert;
import com.smartshop.entity.MarketingCampaign;
import com.smartshop.entity.StoreInfo;
import com.smartshop.entity.StoreProduct;
import com.smartshop.mapper.AnomalyAlertMapper;
import com.smartshop.mapper.MarketingCampaignMapper;
import com.smartshop.mapper.SalesOrderMapper;
import com.smartshop.mapper.StoreInfoMapper;
import com.smartshop.mapper.StoreProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 模块 3：滞销/低毛利/主推商品一键 AI 营销方案生成服务（多门店隔离 + 可核算毛利组合版）。
 *
 * <p>核心原则：
 * 1. 严格校验传入 SKU 归属当前门店，传入无效编码立即报错，绝不静默偷换成其他商品；
 * 2. 全部售价、底价、组合套餐折后毛利均由后端基于当前门店真实成本与 marginThreshold 确定性核算；
 * 3. 华为云 MaaS 仅负责在核算好的数字边界内生成场景化策略说明与高转化推广文案，杜绝大模型编造价格。</p>
 */
@Service
@RequiredArgsConstructor
public class MarketingService {

    private final StoreProductMapper storeProductMapper;
    private final MarketingCampaignMapper marketingCampaignMapper;
    private final StoreInfoMapper storeInfoMapper;
    private final AnomalyAlertMapper anomalyAlertMapper;
    private final SalesOrderMapper salesOrderMapper;
    private final MaasClient maasClient;

    /**
     * 基于当前门店商品真实售价、成本与门店毛利红线，核算可验证的促销/组合方案并生成推广文案。
     */
    public Map<String, Object> generateCampaign(String skuCode, String campaignGoal, String channel) {
        Long storeId = UserContext.getStoreId();
        List<StoreProduct> allProducts = storeProductMapper.selectList(
                new LambdaQueryWrapper<StoreProduct>()
                        .eq(StoreProduct::getStoreId, storeId)
                        .eq(StoreProduct::getStatus, 1)
                        .orderByAsc(StoreProduct::getSkuCode)
        );
        if (allProducts.isEmpty()) {
            throw new IllegalArgumentException("当前门店尚无在售商品数据，请先在「数据接入」中导入账单或填充示例数据");
        }

        StoreProduct product = resolveTargetProduct(storeId, skuCode, allProducts);
        StoreInfo store = storeInfoMapper.selectById(storeId);
        BigDecimal marginThresholdPct = (store != null && store.getMarginThreshold() != null
                && store.getMarginThreshold().compareTo(BigDecimal.ZERO) > 0)
                ? store.getMarginThreshold().setScale(1, RoundingMode.HALF_UP)
                : new BigDecimal("25.0");
        String storeName = (store != null && StringUtils.hasText(store.getStoreName())) ? store.getStoreName() : "当前门店";
        String industryType = (store != null && StringUtils.hasText(store.getIndustryType())) ? store.getIndustryType() : "餐饮零售";

        String goal = StringUtils.hasText(campaignGoal) ? campaignGoal.trim() : "清滞销";
        String targetChannel = StringUtils.hasText(channel) ? channel.trim() : "美团团购";

        BigDecimal price = product.getUnitPrice().setScale(2, RoundingMode.HALF_UP);
        BigDecimal cost = product.getUnitCost().setScale(2, RoundingMode.HALF_UP);
        BigDecimal marginPct = calcMarginPct(price, cost);
        boolean belowMarginRedline = marginPct.compareTo(marginThresholdPct) < 0;

        // 1. 确定性核算单品安全底价与单品推荐促销价（绝不跌破当前门店毛利警戒红线）
        BigDecimal singleFloorPrice = calcFloorPriceForMargin(cost, marginThresholdPct, price);
        BigDecimal discountRate = switch (goal) {
            case "清滞销" -> new BigDecimal("0.85");
            case "拉新客" -> new BigDecimal("0.86");
            default -> new BigDecimal("0.88");
        };
        BigDecimal promoPrice = belowMarginRedline
                ? price
                : price.multiply(discountRate).max(singleFloorPrice).min(price).setScale(1, RoundingMode.HALF_UP);
        BigDecimal promoProfit = promoPrice.subtract(cost).setScale(2, RoundingMode.HALF_UP);
        BigDecimal promoMarginPct = calcMarginPct(promoPrice, cost);

        // 2. 筛选当前门店真实“高毛利畅销引流主品”，确定性核算搭售组合套餐毛利
        StoreProduct anchorProduct = pickAnchorStarProduct(storeId, product, allProducts, marginThresholdPct);
        Map<String, Object> bundleBreakdown = buildBundleBreakdown(product, anchorProduct, marginThresholdPct, goal);

        // 3. 构建精确可核算的定价策略说明
        String discountStrategy = buildVerifiedStrategy(
                product, goal, targetChannel, marginPct, marginThresholdPct,
                belowMarginRedline, promoPrice, promoMarginPct, bundleBreakdown
        );

        // 4. 调用华为云 MaaS 生成场景化推广文案（显式喂入后端精确核算后的数字，绝不让模型自由改价）
        String copywriting;
        String engineMode = "MOCK";
        boolean degraded = false;
        String degradedReason = null;

        StringBuilder prompt = new StringBuilder();
        prompt.append(String.format("门店名称：%s（业态：%s，门店低毛利红线：%.1f%%）。\n",
                storeName, industryType, marginThresholdPct.doubleValue()));
        prompt.append(String.format("目标商品：%s（品类：%s，原价 %.2f 元，单位成本 %.2f 元，标称毛利率 %.1f%%，保质期 %d 天）。\n",
                product.getProductName(), product.getCategory(), price.doubleValue(), cost.doubleValue(),
                marginPct.doubleValue(), product.getShelfLifeDays() == null ? 1 : product.getShelfLifeDays()));
        prompt.append(String.format("营销目标：%s；投放渠道：%s。\n", goal, targetChannel));
        prompt.append("后端已精确核算的定价格局（文案中涉及价格必须严格一致，禁止擅自改价）：\n");
        prompt.append(discountStrategy).append("\n");
        prompt.append("请直接输出一段可直接复制发布的高转化营销推广文案（150~260字，包含吸引眼球的标题、贴合品类的卖点、准确优惠价与行动号召，以及 3 个话题标签）。");

        MaasClient.CallResult maasCall = maasClient.chatWithMeta(
                "你是精通本地生活餐饮零售运营的资深增长专家，擅长美团团购、抖音短视频和微信社群高转化文案。必须严格遵守给定的促销定价数字，切合商品真实品类场景。",
                prompt.toString(),
                0.7
        );
        if (maasCall.isSuccess()) {
            copywriting = maasCall.getContent();
            engineMode = "REAL_MAAS";
        } else {
            copywriting = buildDefaultCopywriting(product, goal, targetChannel, promoPrice, belowMarginRedline, bundleBreakdown);
            if (maasCall.isRealConfigured()) {
                degraded = true;
                degradedReason = maasCall.getErrorMessage();
            }
        }

        MarketingCampaign campaign = new MarketingCampaign();
        campaign.setStoreId(storeId);
        campaign.setTargetSku(product.getSkuCode() + " · " + product.getProductName());
        campaign.setCampaignGoal(goal);
        campaign.setChannel(targetChannel);
        campaign.setDiscountStrategy(discountStrategy);
        campaign.setCopywriting(copywriting);
        marketingCampaignMapper.insert(campaign);

        Map<String, Object> pricingBreakdown = new LinkedHashMap<>();
        pricingBreakdown.put("marginThresholdPct", marginThresholdPct);
        pricingBreakdown.put("belowMarginRedline", belowMarginRedline);
        pricingBreakdown.put("originalPrice", price);
        pricingBreakdown.put("unitCost", cost);
        pricingBreakdown.put("originalMarginPct", marginPct);
        pricingBreakdown.put("singleFloorPrice", singleFloorPrice);
        pricingBreakdown.put("singlePromoPrice", promoPrice);
        pricingBreakdown.put("singlePromoProfit", promoProfit);
        pricingBreakdown.put("singlePromoMarginPct", promoMarginPct);
        pricingBreakdown.put("bundle", bundleBreakdown);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("campaign", campaign);
        result.put("product", product);
        result.put("grossMarginPct", marginPct);
        result.put("marginThresholdPct", marginThresholdPct);
        result.put("recommendedPromoPrice", promoPrice);
        result.put("pricingBreakdown", pricingBreakdown);
        result.put("engineMode", engineMode);
        result.put("degraded", degraded);
        result.put("degradedReason", degradedReason);
        return result;
    }

    /**
     * 查询当前门店历史营销方案列表。
     */
    public List<MarketingCampaign> listCampaigns() {
        Long storeId = UserContext.getStoreId();
        return marketingCampaignMapper.selectList(
                new LambdaQueryWrapper<MarketingCampaign>()
                        .eq(MarketingCampaign::getStoreId, storeId)
                        .orderByDesc(MarketingCampaign::getId)
                        .last("LIMIT 20")
        );
    }

    /**
     * 解析目标商品：
     * 1. 若调用方显式传入 skuCode，必须在当前门店存在，否则直接报错拒绝（严禁静默替换成其他商品）；
     * 2. 若未传 skuCode，优先推荐当前门店待处理滞销/低毛利告警对应商品，再回退到首个在售商品。
     */
    private StoreProduct resolveTargetProduct(Long storeId, String skuCode, List<StoreProduct> allProducts) {
        if (StringUtils.hasText(skuCode)) {
            String normalized = skuCode.trim();
            return allProducts.stream()
                    .filter(p -> normalized.equalsIgnoreCase(p.getSkuCode()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "当前门店不存在商品编码「" + normalized + "」，请刷新商品列表后重新选择"));
        }

        // 未显式指定 SKU 时，按当前门店真实告警优先推荐
        List<AnomalyAlert> alerts = anomalyAlertMapper.selectList(
                new LambdaQueryWrapper<AnomalyAlert>()
                        .eq(AnomalyAlert::getStoreId, storeId)
                        .eq(AnomalyAlert::getStatus, 0)
                        .in(AnomalyAlert::getAlertType, List.of("滞销预警", "低毛利预警"))
                        .orderByDesc(AnomalyAlert::getId)
                        .last("LIMIT 10")
        );
        if (alerts != null) {
            for (AnomalyAlert alert : alerts) {
                String targetName = alert.getTargetName();
                if (!StringUtils.hasText(targetName)) {
                    continue;
                }
                Optional<StoreProduct> matched = allProducts.stream()
                        .filter(p -> targetName.equals(p.getProductName()))
                        .findFirst();
                if (matched.isPresent()) {
                    return matched.get();
                }
            }
        }
        return allProducts.get(0);
    }

    /**
     * 从当前门店筛选 1 款真实“高毛利且畅销”的明星主品用于组合搭售测算。
     */
    private StoreProduct pickAnchorStarProduct(
            Long storeId, StoreProduct target, List<StoreProduct> allProducts, BigDecimal marginThresholdPct) {

        List<StoreProduct> candidates = allProducts.stream()
                .filter(p -> !p.getSkuCode().equalsIgnoreCase(target.getSkuCode()))
                .toList();
        if (candidates.isEmpty()) {
            return null;
        }

        Map<String, Long> salesQtyMap = new HashMap<>();
        LocalDate maxDate = salesOrderMapper.selectMaxSaleDate(storeId);
        if (maxDate != null) {
            List<Map<String, Object>> matrix = salesOrderMapper.selectSkuMatrix(storeId, maxDate.minusDays(29L), maxDate);
            if (matrix != null) {
                for (Map<String, Object> row : matrix) {
                    Object sku = row.get("skuCode");
                    Object qty = row.get("totalQuantity");
                    if (sku != null && qty instanceof Number n) {
                        salesQtyMap.put(String.valueOf(sku), n.longValue());
                    }
                }
            }
        }

        BigDecimal preferredMarginFloor = marginThresholdPct.add(new BigDecimal("10.0"));
        List<StoreProduct> highMarginCandidates = candidates.stream()
                .filter(p -> calcMarginPct(p.getUnitPrice(), p.getUnitCost()).compareTo(preferredMarginFloor) >= 0)
                .toList();
        List<StoreProduct> pool = highMarginCandidates.isEmpty() ? candidates : highMarginCandidates;

        return pool.stream()
                .max(Comparator
                        .comparingLong((StoreProduct p) -> salesQtyMap.getOrDefault(p.getSkuCode(), 0L))
                        .thenComparing(p -> calcMarginPct(p.getUnitPrice(), p.getUnitCost())))
                .orElse(null);
    }

    /**
     * 精确核算「明星引流品 + 目标商品」搭售组合售价、优惠额、组合成本与折后组合毛利率。
     */
    private Map<String, Object> buildBundleBreakdown(
            StoreProduct target, StoreProduct anchor, BigDecimal marginThresholdPct, String goal) {
        if (anchor == null) {
            return null;
        }
        BigDecimal origTotal = anchor.getUnitPrice().add(target.getUnitPrice()).setScale(2, RoundingMode.HALF_UP);
        BigDecimal costTotal = anchor.getUnitCost().add(target.getUnitCost()).setScale(2, RoundingMode.HALF_UP);
        BigDecimal origMarginPct = calcMarginPct(origTotal, costTotal);

        // 组合目标毛利底线：至少守住门店毛利红线 + 5 个百分点（且不高于组合原毛利率）
        BigDecimal desiredFloorMargin = marginThresholdPct.add(new BigDecimal("5.0")).min(origMarginPct);
        BigDecimal bundleFloorPrice = calcFloorPriceForMargin(costTotal, desiredFloorMargin, origTotal);

        BigDecimal discountFactor = "清滞销".equals(goal) ? new BigDecimal("0.88") : new BigDecimal("0.90");
        BigDecimal rawBundlePrice = origTotal.multiply(discountFactor).max(bundleFloorPrice).min(origTotal);
        // 四舍五入到 0.5 元便于门店菜单标价，同时再次校验绝不低于底价且不超过原价
        BigDecimal roundedBundlePrice = roundToHalfYuan(rawBundlePrice).max(bundleFloorPrice).min(origTotal)
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal discountAmount = origTotal.subtract(roundedBundlePrice).setScale(2, RoundingMode.HALF_UP);
        BigDecimal bundleProfit = roundedBundlePrice.subtract(costTotal).setScale(2, RoundingMode.HALF_UP);
        BigDecimal bundleMarginPct = calcMarginPct(roundedBundlePrice, costTotal);

        Map<String, Object> bundle = new LinkedHashMap<>();
        bundle.put("anchorSkuCode", anchor.getSkuCode());
        bundle.put("anchorProductName", anchor.getProductName());
        bundle.put("anchorUnitPrice", anchor.getUnitPrice().setScale(2, RoundingMode.HALF_UP));
        bundle.put("anchorUnitCost", anchor.getUnitCost().setScale(2, RoundingMode.HALF_UP));
        bundle.put("anchorMarginPct", calcMarginPct(anchor.getUnitPrice(), anchor.getUnitCost()));
        bundle.put("bundleOriginalPrice", origTotal);
        bundle.put("bundlePromoPrice", roundedBundlePrice);
        bundle.put("bundleDiscountAmount", discountAmount);
        bundle.put("bundleTotalCost", costTotal);
        bundle.put("bundleProfit", bundleProfit);
        bundle.put("bundleMarginPct", bundleMarginPct);
        bundle.put("bundleFloorPrice", bundleFloorPrice);
        return bundle;
    }

    private String buildVerifiedStrategy(
            StoreProduct target,
            String goal,
            String channel,
            BigDecimal marginPct,
            BigDecimal marginThresholdPct,
            boolean belowMarginRedline,
            BigDecimal promoPrice,
            BigDecimal promoMarginPct,
            Map<String, Object> bundle) {

        if (belowMarginRedline && bundle != null) {
            return String.format(
                    "【保毛利组合策略】「%s」单品毛利率仅 %.1f%%（低于门店 %.1f%% 警戒红线），单品维持原价 ¥%.2f 严禁直降；"
                            + "推荐在「%s」推出「%s + %s」组合套餐：原价 ¥%.2f → 活动价 ¥%.2f（立减 ¥%.2f），"
                            + "组合成本 ¥%.2f，折后毛利 ¥%.2f，综合毛利率稳定在 %.1f%%。",
                    target.getProductName(), marginPct.doubleValue(), marginThresholdPct.doubleValue(),
                    target.getUnitPrice().doubleValue(), channel,
                    bundle.get("anchorProductName"), target.getProductName(),
                    ((BigDecimal) bundle.get("bundleOriginalPrice")).doubleValue(),
                    ((BigDecimal) bundle.get("bundlePromoPrice")).doubleValue(),
                    ((BigDecimal) bundle.get("bundleDiscountAmount")).doubleValue(),
                    ((BigDecimal) bundle.get("bundleTotalCost")).doubleValue(),
                    ((BigDecimal) bundle.get("bundleProfit")).doubleValue(),
                    ((BigDecimal) bundle.get("bundleMarginPct")).doubleValue()
            );
        }

        if (belowMarginRedline) {
            return String.format(
                    "【毛利红线守护策略】「%s」当前毛利率 %.1f%%（低于门店 %.1f%% 红线），严禁单品打折；"
                            + "建议在「%s」保持原价 ¥%.2f，优先通过原料降本或与高毛利主品捆绑销售拉升整单毛利。",
                    target.getProductName(), marginPct.doubleValue(), marginThresholdPct.doubleValue(),
                    channel, target.getUnitPrice().doubleValue()
            );
        }

        StringBuilder sb = new StringBuilder();
        sb.append(String.format(
                "【%s守底定价策略】「%s」原价 ¥%.2f → 「%s」单品安全活动价 ¥%.1f（成本 ¥%.2f，折后毛利率 %.1f%%，守住门店 %.1f%% 毛利红线）。",
                goal, target.getProductName(), target.getUnitPrice().doubleValue(), channel,
                promoPrice.doubleValue(), target.getUnitCost().doubleValue(),
                promoMarginPct.doubleValue(), marginThresholdPct.doubleValue()
        ));
        if (bundle != null) {
            sb.append(String.format(
                    " 同步推荐「%s + %s」连带套餐：原价 ¥%.2f → 套餐价 ¥%.2f（立减 ¥%.2f，综合毛利率 %.1f%%）。",
                    bundle.get("anchorProductName"), target.getProductName(),
                    ((BigDecimal) bundle.get("bundleOriginalPrice")).doubleValue(),
                    ((BigDecimal) bundle.get("bundlePromoPrice")).doubleValue(),
                    ((BigDecimal) bundle.get("bundleDiscountAmount")).doubleValue(),
                    ((BigDecimal) bundle.get("bundleMarginPct")).doubleValue()
            ));
        }
        return sb.toString();
    }

    private String buildDefaultCopywriting(
            StoreProduct p,
            String goal,
            String channel,
            BigDecimal promoPrice,
            boolean belowMarginRedline,
            Map<String, Object> bundle) {

        boolean useBundlePitch = belowMarginRedline && bundle != null;
        String offerHeadline = useBundlePitch
                ? String.format("「%s + %s」超值组合原价 ¥%.2f，限时套餐价仅 ¥%.2f（立省 ¥%.2f）",
                bundle.get("anchorProductName"), p.getProductName(),
                ((BigDecimal) bundle.get("bundleOriginalPrice")).doubleValue(),
                ((BigDecimal) bundle.get("bundlePromoPrice")).doubleValue(),
                ((BigDecimal) bundle.get("bundleDiscountAmount")).doubleValue())
                : String.format("「%s」原价 ¥%.2f，限时福利价仅 ¥%.1f",
                p.getProductName(), p.getUnitPrice().doubleValue(), promoPrice.doubleValue());

        if ("抖音短视频".equals(channel)) {
            return String.format("""
                    【镜头 1（前 3 秒吸睛）】特写镜头对准刚出品的「%s」：附近吃货先别划走！店里今天围绕「%s」放出真优惠！
                    【镜头 2（精确福利）】%s，新鲜现做、用料扎实，算下来比单点划算一大截！
                    【镜头 3（行动号召）】点击左下角门店团购定位直接囤券，支持随时退过期退，今日限量供应先到先得！
                    #宝藏小店 #本地美食推荐 #%s
                    """, p.getProductName(), goal, offerHeadline, p.getProductName());
        }
        if ("微信社群".equals(channel)) {
            return String.format("""
                    【老客专属福利｜今日限时】
                    群里各位朋友大家好！门店今日围绕「%s」开启老客专享活动：
                    - %s；
                    - 门店每日新鲜备料，支持到店堂食与小程序提前下单免排队；
                    - 活动仅限今日营业时间内有效，群内回复“1”可提前为您预留！
                    """, goal, offerHeadline);
        }
        return String.format("""
                【限时人气特惠】%s
                - 围绕「%s」打造的门店诚意福利，每日新鲜备料、品质在线；
                - 支持堂食与到店自提，未核销自动退，放心囤券无负担；
                - 点击下方“立即抢购”锁定今日名额！
                #美团高分好店 #今日必点 #%s
                """, offerHeadline, goal, p.getCategory());
    }

    private BigDecimal calcMarginPct(BigDecimal price, BigDecimal cost) {
        if (price == null || price.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP);
        }
        BigDecimal safeCost = cost == null ? BigDecimal.ZERO : cost;
        return price.subtract(safeCost)
                .multiply(BigDecimal.valueOf(100))
                .divide(price, 1, RoundingMode.HALF_UP);
    }

    private BigDecimal calcFloorPriceForMargin(BigDecimal cost, BigDecimal targetMarginPct, BigDecimal maxPrice) {
        if (cost == null || cost.compareTo(BigDecimal.ZERO) <= 0) {
            return maxPrice.multiply(new BigDecimal("0.75")).setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal marginRatio = targetMarginPct.divide(BigDecimal.valueOf(100), 4, RoundingMode.HALF_UP);
        BigDecimal denom = BigDecimal.ONE.subtract(marginRatio);
        if (denom.compareTo(new BigDecimal("0.05")) <= 0) {
            return maxPrice;
        }
        BigDecimal floor = cost.divide(denom, 2, RoundingMode.CEILING);
        return floor.min(maxPrice);
    }

    private BigDecimal roundToHalfYuan(BigDecimal value) {
        BigDecimal doubled = value.multiply(BigDecimal.valueOf(2));
        BigDecimal rounded = doubled.setScale(0, RoundingMode.CEILING);
        return rounded.divide(BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);
    }
}
