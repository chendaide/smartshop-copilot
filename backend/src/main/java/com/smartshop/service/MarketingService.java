package com.smartshop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模块 3：滞销/低毛利/主推商品一键 AI 营销方案生成服务（多门店隔离 + 智能互补搭售 + 可核算毛利组合版）。
 *
 * <p>核心原则：
 * 1. 严格校验传入 SKU 归属当前门店，传入无效编码立即报错，绝不静默偷换成其他商品；
 * 2. 搭售选品采用“屏蔽白饭/餐具/打包盒等辅助耗材 → 真实历史同单共现（购物篮关联）→ 餐饮跨品类互补打分
 *    → 真实 MaaS 模式下从 Top 5 合法高毛利候选中按饮食常识拍板”四步闭环，杜绝「白米饭 + 汽水」这类不合理搭配；
 * 3. 全部售价、底价、组合套餐折后毛利均由后端基于当前门店真实成本与 marginThreshold 确定性核算；
 * 4. 华为云 MaaS 仅在白名单内选搭档与在锁死数字边界内写推广文案，绝不编造价格。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MarketingService {

    /** 绝不能作为套餐“引流明星主品”的纯白饭、餐具、打包盒、蘸料等低价值辅助耗材模式（不误伤炒饭/煲仔饭/盖饭等正经主食）。 */
    private static final Pattern NON_ANCHOR_ACCESSORY_PATTERN = Pattern.compile(
            "(?i)(白饭|白米饭|加饭|^米饭$|米饭\\s*[/（(]|餐具|碗筷|筷子|纸巾|面巾|湿巾|打包盒|餐盒|打包袋|塑料袋|包装费|"
                    + "餐位|茶位|蘸料|小料|调料|酱料|加料|葱花|香菜|蒜泥|冰块|开水|白开水|热水|配料|一次性|外卖袋|"
                    + "加面|加粉|加汤|\\b(napkin|utensil|cutlery|takeaway\\s*bag|plastic\\s*bag|ice\\s*cube|hot\\s*water)\\b)"
    );

    private static final Pattern DRINK_ROLE_PATTERN = Pattern.compile(
            "(?i)(饮品|茶饮|咖啡|酒水|啤酒|白酒|红酒|汽水|可乐|雪碧|芬达|北冰洋|王老吉|加多宝|果汁|奶茶|拿铁|美式|摩卡|"
                    + "柠檬茶|果茶|酸梅汤|豆浆|椰汁|椰奶|苏打|矿泉水|饮料|鲜榨|"
                    + "\\b(coffee|tea|drink|beverage|latte|espresso|americano|chai|soda|cola|juice|beer|wine|cocoa)\\b)"
    );

    private static final Pattern DESSERT_SNACK_ROLE_PATTERN = Pattern.compile(
            "(?i)(甜品|甜点|烘焙|蛋糕|布丁|冰淇淋|雪糕|可颂|面包|蛋挞|曲奇|松饼|小吃|小食|炸鸡|薯条|鸡米花|鸡翅|"
                    + "凉菜|凉拌|拍黄瓜|花生|毛豆|烤串|串串|春卷|沙拉|果盘|"
                    + "\\b(bakery|pastry|scone|muffin|croissant|biscotti|cake|dessert|snack|salad|fries|wings)\\b)"
    );

    private static final BigDecimal MIN_DECENT_ANCHOR_PRICE = new BigDecimal("4.00");
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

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

        // 2. 智能筛选当前门店“合理且高毛利”的搭售明星主品（屏蔽白饭/餐具耗材 → 真实同单共现 → 跨品类互补 → 真实 MaaS 拍板），再确定性核算毛利
        AnchorSelection anchorSelection = pickSmartAnchorProduct(
                storeId, storeName, industryType, goal, product, allProducts, marginThresholdPct);
        Map<String, Object> bundleBreakdown = buildBundleBreakdown(product, anchorSelection, marginThresholdPct, goal);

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
        if (bundleBreakdown != null && bundleBreakdown.get("pairingReason") != null) {
            prompt.append("推荐搭售依据：").append(bundleBreakdown.get("pairingReason")).append("\n");
        }
        prompt.append("后端已精确核算的定价格局（文案中涉及价格必须严格一致，禁止擅自改价）：\n");
        prompt.append(discountStrategy).append("\n");
        prompt.append("注意：营销目标（如“清滞销”）仅供内部运营参考，严禁在面向顾客的推广文案中直接出现“清滞销”等内部字眼。\n");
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
     * 智能筛选当前门店 1 款“合情合理 + 高毛利”的搭售明星主品：
     * 1. 屏蔽白饭、餐具、纸巾、打包盒、蘸料等低价值辅助耗材；
     * 2. 优先挖掘真实订单同单共现（老客最常和目标品一起点的菜）；
     * 3. 结合餐饮跨品类互补打分（饮品配硬菜/小吃，避免白饭配汽水或汽水配汽水）筛出 Top 5 高毛利候选；
     * 4. 若已接入真实华为云 MaaS，交由大模型从 Top 5 合法白名单中按餐饮常识最终拍板并生成简短搭配理由。
     */
    private AnchorSelection pickSmartAnchorProduct(
            Long storeId,
            String storeName,
            String industryType,
            String goal,
            StoreProduct target,
            List<StoreProduct> allProducts,
            BigDecimal marginThresholdPct) {

        List<StoreProduct> rawCandidates = allProducts.stream()
                .filter(p -> !p.getSkuCode().equalsIgnoreCase(target.getSkuCode()))
                .toList();
        if (rawCandidates.isEmpty()) {
            return null;
        }

        // 1. 优先过滤纯白饭、餐具、打包盒、蘸料等绝不应作为套餐主角的辅助耗材
        List<StoreProduct> nonAccessory = rawCandidates.stream()
                .filter(p -> !isNonAnchorAccessory(p))
                .toList();
        List<StoreProduct> stage1 = nonAccessory.isEmpty() ? rawCandidates : nonAccessory;

        // 进一步过滤单价过低（< ¥4）的零碎小料/配菜（仅在店里存在其他正经主品时启用）
        List<StoreProduct> decentPrice = stage1.stream()
                .filter(p -> p.getUnitPrice() != null && p.getUnitPrice().compareTo(MIN_DECENT_ANCHOR_PRICE) >= 0)
                .toList();
        List<StoreProduct> stage2 = decentPrice.isEmpty() ? stage1 : decentPrice;

        // 2. 拉取近 30 天单品销量与目标商品的真实历史同单共现频次
        Map<String, Long> salesQtyMap = new HashMap<>();
        Map<String, Long> coPurchaseMap = new HashMap<>();
        LocalDate maxDate = salesOrderMapper.selectMaxSaleDate(storeId);
        if (maxDate != null) {
            LocalDate start30 = maxDate.minusDays(29L);
            List<Map<String, Object>> matrix = salesOrderMapper.selectSkuMatrix(storeId, start30, maxDate);
            if (matrix != null) {
                for (Map<String, Object> row : matrix) {
                    Object sku = row.get("skuCode");
                    Object qty = row.get("totalQuantity");
                    if (sku != null && qty instanceof Number n) {
                        salesQtyMap.put(String.valueOf(sku), n.longValue());
                    }
                }
            }
            List<Map<String, Object>> coRows = salesOrderMapper.selectCoPurchasedSkus(
                    storeId, target.getSkuCode(), start30, maxDate);
            if (coRows != null) {
                for (Map<String, Object> row : coRows) {
                    Object sku = row.get("skuCode");
                    Object cnt = row.get("coOrderCount");
                    if (sku != null && cnt instanceof Number n && n.longValue() > 0) {
                        coPurchaseMap.put(String.valueOf(sku), n.longValue());
                    }
                }
            }
        }

        // 3. 优先从高毛利池（>= 红线 + 10%）中选拔，不足时顺次放宽至 >= 红线，最后兜底
        BigDecimal preferredMarginFloor = marginThresholdPct.add(new BigDecimal("10.0"));
        List<StoreProduct> highMarginCandidates = stage2.stream()
                .filter(p -> calcMarginPct(p.getUnitPrice(), p.getUnitCost()).compareTo(preferredMarginFloor) >= 0)
                .toList();
        List<StoreProduct> pool;
        if (!highMarginCandidates.isEmpty()) {
            pool = highMarginCandidates;
        } else {
            List<StoreProduct> aboveRedline = stage2.stream()
                    .filter(p -> calcMarginPct(p.getUnitPrice(), p.getUnitCost()).compareTo(marginThresholdPct) >= 0)
                    .toList();
            pool = aboveRedline.isEmpty() ? stage2 : aboveRedline;
        }

        // 4. 综合「真实同单共现 + 餐饮跨品类互补 + 主品价位体面度 + 对数平滑销量 + 毛利优势」打分排序
        DiningRole targetRole = classifyDiningRole(target);
        List<ScoredCandidate> ranked = pool.stream()
                .map(p -> scoreAnchorCandidate(target, targetRole, p, salesQtyMap, coPurchaseMap, marginThresholdPct))
                .sorted(Comparator.comparingDouble(ScoredCandidate::totalScore).reversed()
                        .thenComparing(Comparator.comparingLong(ScoredCandidate::coOrderCount).reversed())
                        .thenComparing(Comparator.comparingLong(ScoredCandidate::salesQty).reversed()))
                .toList();

        List<ScoredCandidate> top5 = ranked.subList(0, Math.min(5, ranked.size()));
        ScoredCandidate bestRule = top5.get(0);

        // 5. 若已接入真实华为云 MaaS 且存在多个合法候选，让大模型按餐饮常识从 Top 5 白名单中最终拍板
        if (maasClient.isRealMode() && top5.size() >= 2) {
            Optional<AnchorSelection> aiPicked = pickBestAnchorWithMaas(
                    storeName, industryType, goal, target, top5);
            if (aiPicked.isPresent()) {
                return aiPicked.get();
            }
        }

        String source = bestRule.coOrderCount() > 0 ? "CO_PURCHASE" : "COMPLEMENTARY_RULE";
        String reason = buildRulePairingReason(targetRole, bestRule);
        return new AnchorSelection(bestRule.product(), reason, bestRule.coOrderCount(), source);
    }

    /**
     * 在真实华为云 MaaS 模式下，从后端已通过高毛利与去耗材校验的 Top 5 白名单中选择最符合餐饮常识的搭售主品。
     */
    private Optional<AnchorSelection> pickBestAnchorWithMaas(
            String storeName,
            String industryType,
            String goal,
            StoreProduct target,
            List<ScoredCandidate> top5) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format("门店：%s（业态：%s），营销目标：%s。\n", storeName, industryType, goal));
            sb.append(String.format("当前要促销的目标商品：%s（品类：%s，售价 ¥%.2f）。\n",
                    target.getProductName(), target.getCategory(), target.getUnitPrice().doubleValue()));
            sb.append("以下是后端已筛选通过的高毛利合法候选搭档（必须严格从中选择 1 个 skuCode）：\n");
            Map<String, ScoredCandidate> whitelist = new LinkedHashMap<>();
            for (ScoredCandidate c : top5) {
                StoreProduct p = c.product();
                whitelist.put(p.getSkuCode().toUpperCase(Locale.ROOT), c);
                sb.append(String.format("- skuCode=%s | 商品=%s | 品类=%s | 售价=¥%.2f | 毛利率=%.1f%% | 近30天同单一起点=%d次 | 月销量=%d份\n",
                        p.getSkuCode(), p.getProductName(), p.getCategory(),
                        p.getUnitPrice().doubleValue(), c.marginPct().doubleValue(),
                        c.coOrderCount(), c.salesQty()));
            }
            sb.append("请站在真实食客点单体验与餐饮搭配常识角度（例如硬菜/重口味主菜配解腻饮品、咖啡配烘焙甜点，避免奇怪组合），选出最容易让顾客下单的 1 款。\n");
            sb.append("仅返回紧凑 JSON，不要附加任何说明：{\"skuCode\":\"候选编码\",\"reason\":\"22字以内的通俗搭配理由\"}");

            MaasClient.CallResult call = maasClient.chatWithMeta(
                    "你是资深餐饮菜单与套餐设计专家，擅长挑出真实食客最爱一起下单的合理组合。必须严格从给定 skuCode 白名单中返回标准 JSON。",
                    sb.toString(),
                    0.2
            );
            if (!call.isSuccess() || !StringUtils.hasText(call.getContent())) {
                return Optional.empty();
            }
            String jsonText = extractFirstJsonObject(call.getContent());
            if (!StringUtils.hasText(jsonText)) {
                return Optional.empty();
            }
            JsonNode node = JSON_MAPPER.readTree(jsonText);
            String chosenSku = node.path("skuCode").asText("").trim();
            String aiReason = node.path("reason").asText("").trim();
            ScoredCandidate matched = whitelist.get(chosenSku.toUpperCase(Locale.ROOT));
            if (matched == null) {
                return Optional.empty();
            }
            String finalReason = StringUtils.hasText(aiReason)
                    ? aiReason
                    : buildRulePairingReason(classifyDiningRole(target), matched);
            return Optional.of(new AnchorSelection(matched.product(), finalReason, matched.coOrderCount(), "MAAS_SMART"));
        } catch (Exception ex) {
            log.warn("MaaS 智能搭售选品解析失败，自动回退至同单共现与互补打分最优结果: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    private String extractFirstJsonObject(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return raw.substring(start, end + 1);
        }
        return null;
    }

    /**
     * 判断商品是否属于纯白饭、餐具、纸巾、打包盒、蘸料等不应充当套餐主角的辅助耗材。
     */
    boolean isNonAnchorAccessory(StoreProduct product) {
        if (product == null) {
            return true;
        }
        String name = product.getProductName() == null ? "" : product.getProductName().trim();
        String cat = product.getCategory() == null ? "" : product.getCategory().trim();
        if (NON_ANCHOR_ACCESSORY_PATTERN.matcher(name).find()) {
            return true;
        }
        return cat.contains("耗材") || cat.contains("餐具") || cat.contains("包装") || cat.contains("调料");
    }

    private DiningRole classifyDiningRole(StoreProduct product) {
        String combined = (product.getProductName() == null ? "" : product.getProductName())
                + " " + (product.getCategory() == null ? "" : product.getCategory());
        if (DRINK_ROLE_PATTERN.matcher(combined).find()) {
            return DiningRole.DRINK;
        }
        if (DESSERT_SNACK_ROLE_PATTERN.matcher(combined).find()) {
            return DiningRole.DESSERT_SNACK;
        }
        return DiningRole.MAIN_DISH;
    }

    private ScoredCandidate scoreAnchorCandidate(
            StoreProduct target,
            DiningRole targetRole,
            StoreProduct cand,
            Map<String, Long> salesQtyMap,
            Map<String, Long> coPurchaseMap,
            BigDecimal marginThresholdPct) {

        long salesQty = salesQtyMap.getOrDefault(cand.getSkuCode(), 0L);
        long coCount = coPurchaseMap.getOrDefault(cand.getSkuCode(), 0L);
        BigDecimal marginPct = calcMarginPct(cand.getUnitPrice(), cand.getUnitCost());
        DiningRole candRole = classifyDiningRole(cand);

        double compScore = resolveComplementaryScore(targetRole, candRole, target.getCategory(), cand.getCategory());
        // 真实同单共现得分（权重高，反映本店真实食客点单偏好）
        double coScore = coCount > 0 ? Math.log1p(coCount) * 20.0 : 0.0;
        // 畅销度得分（对数平滑，防止廉价高频单品单靠销量碾压招牌硬菜）
        double salesScore = Math.log1p(Math.max(0L, salesQty)) * 6.0;
        // 主品体面度得分（鼓励选招牌主菜/正餐单品作为套餐主力）
        double unitPrice = cand.getUnitPrice() == null ? 0.0 : cand.getUnitPrice().doubleValue();
        double priceScore = unitPrice >= 18.0 ? 12.0 : (unitPrice >= 10.0 ? 8.0 : 3.0);
        // 高毛利空间加分
        double marginScore = Math.max(0.0, Math.min(15.0, (marginPct.doubleValue() - marginThresholdPct.doubleValue()) * 0.25));

        double totalScore = compScore + coScore + salesScore + priceScore + marginScore;
        return new ScoredCandidate(cand, candRole, salesQty, coCount, marginPct, totalScore);
    }

    private double resolveComplementaryScore(DiningRole targetRole, DiningRole candRole, String targetCat, String candCat) {
        if ((targetRole == DiningRole.DRINK && candRole == DiningRole.MAIN_DISH)
                || (targetRole == DiningRole.MAIN_DISH && candRole == DiningRole.DRINK)) {
            return 36.0;
        }
        if ((targetRole == DiningRole.DRINK && candRole == DiningRole.DESSERT_SNACK)
                || (targetRole == DiningRole.DESSERT_SNACK && candRole == DiningRole.DRINK)) {
            return 28.0;
        }
        if ((targetRole == DiningRole.MAIN_DISH && candRole == DiningRole.DESSERT_SNACK)
                || (targetRole == DiningRole.DESSERT_SNACK && candRole == DiningRole.MAIN_DISH)) {
            return 22.0;
        }
        if (targetRole == DiningRole.DRINK && candRole == DiningRole.DRINK) {
            return -22.0;
        }
        if (targetRole == DiningRole.DESSERT_SNACK && candRole == DiningRole.DESSERT_SNACK) {
            return -12.0;
        }
        boolean sameCat = StringUtils.hasText(targetCat) && targetCat.equalsIgnoreCase(candCat);
        return sameCat ? 2.0 : 12.0;
    }

    private String buildRulePairingReason(DiningRole targetRole, ScoredCandidate best) {
        if (best.coOrderCount() > 0) {
            return String.format("近 30 天与目标品在真实订单中共现 %d 次，老客高频同点且毛利率达 %.1f%%",
                    best.coOrderCount(), best.marginPct().doubleValue());
        }
        if (targetRole == DiningRole.DRINK && best.role() == DiningRole.MAIN_DISH) {
            return String.format("经典「招牌主菜 + 解腻饮品」跨品类互补，主品毛利率 %.1f%% 稳健拉升客单", best.marginPct().doubleValue());
        }
        if (targetRole == DiningRole.MAIN_DISH && best.role() == DiningRole.DRINK) {
            return String.format("经典「热销硬菜 + 畅销饮品」解腻搭售，主品毛利率 %.1f%% 易促成连带下单", best.marginPct().doubleValue());
        }
        if ((targetRole == DiningRole.DRINK && best.role() == DiningRole.DESSERT_SNACK)
                || (targetRole == DiningRole.DESSERT_SNACK && best.role() == DiningRole.DRINK)) {
            return String.format("人气「饮品 + 甜点小吃」下午茶/佐餐组合，搭档毛利率 %.1f%% 转化率高", best.marginPct().doubleValue());
        }
        return String.format("门店高毛利畅销主品（毛利率 %.1f%%）互补连带，兼顾套餐吸引力与综合利润", best.marginPct().doubleValue());
    }

    /**
     * 精确核算「明星引流品 + 目标商品」搭售组合售价、优惠额、组合成本与折后组合毛利率。
     */
    private Map<String, Object> buildBundleBreakdown(
            StoreProduct target, AnchorSelection selection, BigDecimal marginThresholdPct, String goal) {
        if (selection == null || selection.product() == null) {
            return null;
        }
        StoreProduct anchor = selection.product();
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
        bundle.put("anchorCategory", anchor.getCategory());
        bundle.put("anchorUnitPrice", anchor.getUnitPrice().setScale(2, RoundingMode.HALF_UP));
        bundle.put("anchorUnitCost", anchor.getUnitCost().setScale(2, RoundingMode.HALF_UP));
        bundle.put("anchorMarginPct", calcMarginPct(anchor.getUnitPrice(), anchor.getUnitCost()));
        bundle.put("coOrderCount", selection.coOrderCount());
        bundle.put("selectionSource", selection.selectionSource());
        bundle.put("pairingReason", selection.pairingReason());
        bundle.put("bundleOriginalPrice", origTotal);
        bundle.put("bundlePromoPrice", roundedBundlePrice);
        bundle.put("bundleDiscountAmount", discountAmount);
        bundle.put("bundleTotalCost", costTotal);
        bundle.put("bundleProfit", bundleProfit);
        bundle.put("bundleMarginPct", bundleMarginPct);
        bundle.put("bundleFloorPrice", bundleFloorPrice);
        return bundle;
    }

    private enum DiningRole {
        MAIN_DISH,
        DRINK,
        DESSERT_SNACK
    }

    private record ScoredCandidate(
            StoreProduct product,
            DiningRole role,
            long salesQty,
            long coOrderCount,
            BigDecimal marginPct,
            double totalScore) {
    }

    private record AnchorSelection(
            StoreProduct product,
            String pairingReason,
            long coOrderCount,
            String selectionSource) {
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
                    "单品建议：%s 当前毛利率仅 %.1f%%，低于门店 %.1f%% 红线，建议维持原价 ¥%.2f 不单独打折。\n"
                            + "套餐建议：在 %s 搭配 %s 推出双品套餐，原价 ¥%.2f、套餐价 ¥%.2f，顾客立省 ¥%.2f；"
                            + "组合成本 ¥%.2f，单套实赚 ¥%.2f，综合毛利率提升至 %.1f%%。",
                    target.getProductName(), marginPct.doubleValue(), marginThresholdPct.doubleValue(),
                    target.getUnitPrice().doubleValue(), channel,
                    bundle.get("anchorProductName"),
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
                    "单品建议：%s 当前毛利率仅 %.1f%%，低于门店 %.1f%% 红线，建议在 %s 维持原价 ¥%.2f 不打折。\n"
                            + "优化方向：优先通过原料降本或搭配店里高毛利招牌菜组成套餐，拉升整单利润。",
                    target.getProductName(), marginPct.doubleValue(), marginThresholdPct.doubleValue(),
                    channel, target.getUnitPrice().doubleValue()
            );
        }

        StringBuilder sb = new StringBuilder();
        sb.append(String.format(
                "单品建议：%s 原价 ¥%.2f，%s 建议促销价 ¥%.1f；扣除 ¥%.2f 成本后毛利率 %.1f%%，稳守门店 %.1f%% 红线。",
                target.getProductName(), target.getUnitPrice().doubleValue(), channel,
                promoPrice.doubleValue(), target.getUnitCost().doubleValue(),
                promoMarginPct.doubleValue(), marginThresholdPct.doubleValue()
        ));
        if (bundle != null) {
            sb.append(String.format(
                    "\n套餐建议：同步推荐搭配 %s 组连带套餐，原价 ¥%.2f、套餐价 ¥%.2f，顾客立省 ¥%.2f，综合毛利率可达 %.1f%%。",
                    bundle.get("anchorProductName"),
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

        String customerFacingTheme = switch (goal) {
            case "清滞销" -> "今日限时鲜享特惠";
            case "拉新客" -> "新客到店尝鲜福利";
            default -> "老客专属宠粉回馈";
        };

        boolean useBundlePitch = belowMarginRedline && bundle != null;
        String offerHeadline = useBundlePitch
                ? String.format("%s + %s 超值双品套餐原价 ¥%.2f，限时套餐价仅 ¥%.2f，立省 ¥%.2f",
                bundle.get("anchorProductName"), p.getProductName(),
                ((BigDecimal) bundle.get("bundleOriginalPrice")).doubleValue(),
                ((BigDecimal) bundle.get("bundlePromoPrice")).doubleValue(),
                ((BigDecimal) bundle.get("bundleDiscountAmount")).doubleValue())
                : String.format("%s 原价 ¥%.2f，限时福利价仅 ¥%.1f",
                p.getProductName(), p.getUnitPrice().doubleValue(), promoPrice.doubleValue());

        if ("抖音短视频".equals(channel)) {
            return String.format("""
                    【镜头 1 · 前 3 秒吸睛】特写镜头对准刚出炉的 %s：附近吃货先别划走！店里今天开启%s！
                    【镜头 2 · 清晰福利】%s，每日新鲜现做、分量扎实，性价比直接拉满！
                    【镜头 3 · 行动号召】点击左下角门店团购定位直接囤券，支持随时退过期退，今日限量供应先到先得！
                    #宝藏小店 #本地美食推荐 #%s
                    """, p.getProductName(), customerFacingTheme, offerHeadline, p.getProductName());
        }
        if ("微信社群".equals(channel)) {
            return String.format("""
                    【%s｜今日限时】
                    群里各位朋友大家好！门店今天给大家准备了专享小福利：
                    - %s；
                    - 每日新鲜备料现做，支持到店堂食与小程序提前下单免排队；
                    - 活动仅限今日营业时间内有效，群内回复“1”可提前为您预留！
                    """, customerFacingTheme, offerHeadline);
        }
        return String.format("""
                【%s】%s
                - 门店诚意人气福利，每日新鲜备料、口味在线；
                - 支持堂食与到店自提，未核销自动退，放心囤券无负担；
                - 点击下方“立即抢购”锁定今日优惠名额！
                #美团高分好店 #今日必点 #%s
                """, customerFacingTheme, offerHeadline, p.getCategory());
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
