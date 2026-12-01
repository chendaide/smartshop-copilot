package com.smartshop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartshop.ai.MaasClient;
import com.smartshop.auth.UserContext;
import com.smartshop.entity.MarketingCampaign;
import com.smartshop.entity.StoreProduct;
import com.smartshop.mapper.MarketingCampaignMapper;
import com.smartshop.mapper.StoreProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 模块 3：滞销/低毛利/主推商品一键 AI 营销方案生成服务（多门店隔离版）。
 */
@Service
@RequiredArgsConstructor
public class MarketingService {

    private final StoreProductMapper storeProductMapper;
    private final MarketingCampaignMapper marketingCampaignMapper;
    private final MaasClient maasClient;

    /**
     * 基于当前门店商品真实售价与成本底线，生成可落地的定价策略与推广文案。
     */
    public Map<String, Object> generateCampaign(String skuCode, String campaignGoal, String channel) {
        Long storeId = UserContext.getStoreId();
        StoreProduct product = StringUtils.hasText(skuCode)
                ? storeProductMapper.selectOne(new LambdaQueryWrapper<StoreProduct>()
                        .eq(StoreProduct::getStoreId, storeId)
                        .eq(StoreProduct::getSkuCode, skuCode)
                        .last("LIMIT 1"))
                : null;
        if (product == null) {
            product = storeProductMapper.selectOne(new LambdaQueryWrapper<StoreProduct>()
                    .eq(StoreProduct::getStoreId, storeId)
                    .eq(StoreProduct::getSkuCode, "SKU011")
                    .last("LIMIT 1"));
            if (product == null) {
                List<StoreProduct> list = storeProductMapper.selectList(new LambdaQueryWrapper<StoreProduct>()
                        .eq(StoreProduct::getStoreId, storeId)
                        .orderByAsc(StoreProduct::getSkuCode)
                        .last("LIMIT 1"));
                if (list.isEmpty()) {
                    throw new IllegalArgumentException("当前门店尚无商品数据，请先在数据接入中心上传 CSV 或填充示例数据");
                }
                product = list.get(0);
            }
        }

        String goal = StringUtils.hasText(campaignGoal) ? campaignGoal.trim() : "清滞销";
        String targetChannel = StringUtils.hasText(channel) ? channel.trim() : "美团团购";

        BigDecimal price = product.getUnitPrice();
        BigDecimal cost = product.getUnitCost();
        BigDecimal marginPct = price.subtract(cost)
                .multiply(BigDecimal.valueOf(100))
                .divide(price, 1, RoundingMode.HALF_UP);
        BigDecimal floorPrice = cost.multiply(BigDecimal.valueOf(1.35)).setScale(1, RoundingMode.HALF_UP);
        BigDecimal promoPrice = price.multiply(BigDecimal.valueOf(0.82)).max(floorPrice).min(price).setScale(1, RoundingMode.HALF_UP);

        String defaultStrategy = buildDefaultStrategy(product, goal, targetChannel, promoPrice, marginPct);
        String copywriting;
        String engineMode = "MOCK";

        String prompt = String.format(
                "门店商品：%s（品类：%s，原价 %.2f 元，单位成本 %.2f 元，当前毛利率 %.1f%%，保质期 %d 天）。\n"
                        + "营销目标：%s；投放渠道：%s；建议安全促销价：约 %.1f 元。\n"
                        + "请直接输出一段可直接复制发布的高转化营销推广文案（150~260字，包含吸引眼球的标题、痛点/卖点、限时优惠行动号召和 3 个话题标签）。",
                product.getProductName(), product.getCategory(), price.doubleValue(), cost.doubleValue(),
                marginPct.doubleValue(), product.getShelfLifeDays(), goal, targetChannel, promoPrice.doubleValue()
        );

        Optional<String> maasCopy = maasClient.chat(
                "你是精通本地生活餐饮零售运营的资深增长专家，擅长美团团购、抖音短视频和微信社群高转化文案。",
                prompt, 0.7);
        if (maasCopy.isPresent()) {
            copywriting = maasCopy.get();
            engineMode = "REAL_MAAS";
        } else {
            copywriting = buildDefaultCopywriting(product, goal, targetChannel, promoPrice);
        }

        MarketingCampaign campaign = new MarketingCampaign();
        campaign.setStoreId(storeId);
        campaign.setTargetSku(product.getSkuCode() + " · " + product.getProductName());
        campaign.setCampaignGoal(goal);
        campaign.setChannel(targetChannel);
        campaign.setDiscountStrategy(defaultStrategy);
        campaign.setCopywriting(copywriting);
        marketingCampaignMapper.insert(campaign);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("campaign", campaign);
        result.put("product", product);
        result.put("grossMarginPct", marginPct);
        result.put("recommendedPromoPrice", promoPrice);
        result.put("engineMode", engineMode);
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

    private String buildDefaultStrategy(StoreProduct p, String goal, String channel, BigDecimal promoPrice, BigDecimal marginPct) {
        if (marginPct.compareTo(BigDecimal.valueOf(25)) < 0) {
            return String.format("【保毛利组合策略】该商品单品毛利率偏低（%.1f%%），严禁单品大幅降价；建议在「%s」设置“招牌主品满 28 元 + %.1f 元换购 %s”，既拉动客单价又将整单毛利率稳在 42%% 以上。",
                    marginPct.doubleValue(), channel, promoPrice.doubleValue(), p.getProductName());
        }
        return String.format("【%s阶梯定价策略】原价 ¥%.2f → 「%s」限时活动价 ¥%.1f（守住 35%%+ 毛利底线），配套“第 2 份半价 / 搭配招牌单品立减 4 元”，重点覆盖 14:00-17:00 闲时动销。",
                goal, p.getUnitPrice().doubleValue(), channel, promoPrice.doubleValue());
    }

    private String buildDefaultCopywriting(StoreProduct p, String goal, String channel, BigDecimal promoPrice) {
        if ("抖音短视频".equals(channel)) {
            return String.format("""
                    【镜头 1（前 3 秒吸睛）】特写镜头对准刚出品的「%s」：街坊们别滑走！今天老板直接把这份招牌福利打下来了！
                    【镜头 2（卖点展示）】平时单点要 %.0f 元的「%s」，每日现做现卖、用料扎实，今天围绕「%s」限时福利价只要 %.1f 元！
                    【镜头 3（行动号召）】点击左下角团购定位直接囤券，午晚高峰/下午茶都能核销，随时退过期退，限量 50 份手慢无！
                    #宝藏小店 #本地美食推荐 #%s
                    """, p.getProductName(), p.getUnitPrice().doubleValue(), p.getProductName(), goal, promoPrice.doubleValue(), p.getProductName());
        }
        if ("微信社群".equals(channel)) {
            return String.format("""
                    【老客专属闪购｜仅限今日】
                    家人们下午好！门店今日特推「%s」，针对社群老朋友开启【%s】专属福利：
                    - 原价 ¥%.2f，群内凭本条消息到店/小程序下单仅需 ¥%.1f！
                    - 搭配任意招牌主品再享立减 3 元，新鲜现做不排队～
                    活动截止今晚 21:00，回复“1”提前帮你留一份！
                    """, p.getProductName(), goal, p.getUnitPrice().doubleValue(), promoPrice.doubleValue());
        }
        return String.format("""
                【限时人气特惠】%s 专享尝鲜券 ¥%.1f（原价 ¥%.2f）
                - 门店每日新鲜备料，品质在线，专为「%s」打造的超高性价比福利；
                - 支持堂食与到店自提，搭配组合套餐下单更划算；
                - 随买随用、未核销自动退，点击下方“立即抢购”锁定今日名额！
                #美团高分好店 #今日必点 #%s
                """, p.getProductName(), promoPrice.doubleValue(), p.getUnitPrice().doubleValue(), goal, p.getCategory());
    }
}
