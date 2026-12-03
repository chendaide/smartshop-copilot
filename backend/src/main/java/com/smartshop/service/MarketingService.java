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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
            "(?i)(饮品|茶饮|咖啡|酒水|啤酒|白酒|红酒|干红|洋酒|精酿|果啤|汽水|可乐|雪碧|芬达|北冰洋|大窑|王老吉|加多宝|凉茶|"
                    + "果汁|奶茶|拿铁|美式|摩卡|柠檬茶|果茶|酸梅汤|豆浆|豆奶|椰汁|椰奶|杏仁露|核桃露|苏打|矿泉水|饮料|鲜榨|杨枝甘露|"
                    + "\\b(coffee|tea|drink|beverage|latte|espresso|americano|chai|soda|cola|juice|beer|wine|cocoa)\\b)"
    );

    private static final Pattern CAFE_TEA_DRINK_PATTERN = Pattern.compile(
            "(?i)(咖啡|拿铁|美式|摩卡|奶茶|轻乳茶|果茶|柠檬茶|杨枝甘露|芝士茶|乌龙|抹茶|\\b(coffee|tea|latte|espresso|americano|chai|cocoa)\\b)"
    );

    private static final Pattern GRILL_WESTERN_PATTERN = Pattern.compile(
            "(?i)(牛排|西冷|菲力|战斧|羊排|烤肉|铁板牛|黑椒牛|披萨|比萨|汉堡|意面|意大利面|焗饭|烤鸡|扒|鹅肝|"
                    + "\\b(steak|ribeye|sirloin|pizza|burger|pasta|grill|roast)\\b)"
    );

    private static final Pattern SOUP_BROTH_PATTERN = Pattern.compile(
            "(?i)(老鸭汤|鸡汤|排骨汤|牛肉汤|羊肉汤|酸辣汤|蛋花汤|紫菜汤|蘑菇汤|罗宋汤|例汤|汤锅|炖汤|银耳羹|海鲜羹|豆腐羹|汤$|羹$|\\b(soup|broth|chowder)\\b)"
    );

    private static final Pattern COLD_VEG_PATTERN = Pattern.compile(
            "(?i)(凉拌|凉菜|拍黄瓜|菠菜|生菜|青菜|油麦菜|空心菜|时蔬|木耳|皮蛋|花生米|毛豆|腐竹|海带丝|藕片|口水鸡|夫妻肺片|拌|素菜|清炒时蔬|蒜蓉|"
                    + "\\b(salad|slaw|veggie|vegetable)\\b)"
    );

    private static final Pattern STAPLE_MEAL_PATTERN = Pattern.compile(
            "(?i)(炒饭|盖饭|盖浇饭|卤肉饭|煲仔饭|石锅拌饭|拌饭|牛肉面|酸菜面|拉面|拌面|炒面|炒粉|米粉|河粉|米线|水饺|饺子|馄饨|云吞|包子|馅饼|手抓饼|葱油饼|卷饼|馒头|花卷|粥|"
                    + "\\b(noodle|ramen|dumpling|rice\\s*bowl|fried\\s*rice|sandwich|wrap)\\b)"
    );

    private static final Pattern BAKERY_SNACK_PATTERN = Pattern.compile(
            "(?i)(甜品|甜点|烘焙|蛋糕|巴斯克|慕斯|提拉米苏|布丁|冰淇淋|雪糕|冰粉|可颂|牛角包|面包|蛋挞|曲奇|松饼|小吃|小食|"
                    + "炸鸡|薯条|鸡米花|鸡翅|鸡块|春卷|锅贴|煎饺|臭豆腐|烤肠|烤串|串串|果盘|水果|"
                    + "\\b(bakery|pastry|scone|muffin|croissant|biscotti|cake|dessert|snack|fries|wings|tart)\\b)"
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
     * 兼容三参调用：自动智能匹配最佳搭档并生成营销方案与文案。
     */
    public Map<String, Object> generateCampaign(String skuCode, String campaignGoal, String channel) {
        return generateCampaign(skuCode, campaignGoal, channel, null);
    }

    /**
     * 基于当前门店商品真实售价、成本与门店毛利红线，核算可验证的促销/组合方案并生成推广文案（支持可选指定搭档 SKU）。
     */
    public Map<String, Object> generateCampaign(String skuCode, String campaignGoal, String channel, String anchorSkuCode) {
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

        // 2. 智能筛选当前门店“风味合拍 + 专属关联度高 + 高毛利”的搭售主品与多风格候选（支持店长手动指定或一键切换）
        AnchorPlan anchorPlan = pickSmartAnchorPlan(
                storeId, storeName, industryType, goal, product, allProducts, marginThresholdPct, anchorSkuCode);
        Map<String, Object> bundleBreakdown = anchorPlan != null
                ? buildBundleBreakdown(product, anchorPlan.selected(), marginThresholdPct, goal)
                : null;
        List<Map<String, Object>> bundleOptions = new ArrayList<>();
        if (anchorPlan != null && anchorPlan.alternatives() != null) {
            for (AnchorSelection opt : anchorPlan.alternatives()) {
                Map<String, Object> optBundle = buildBundleBreakdown(product, opt, marginThresholdPct, goal);
                if (optBundle != null) {
                    bundleOptions.add(optBundle);
                }
            }
        }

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
        String channelStyleGuide = switch (targetChannel) {
            case "抖音短视频" -> "写作风格：直接可复制到抖音视频配文/团购挂载正文的口语化种草文案（严禁写成“镜头1/镜头2/分镜脚本”形式），引导点击左下角团购囤券，文末附 3 个 #话题 标签。";
            case "微信社群" -> "写作风格：像真实店长发在老客微信群里的亲切通知，口吻真诚自然、方便群内接龙预留，不要在末尾加 #话题 标签。";
            default -> "写作风格：直接可放到美团团购详情页的种草推广文案，突出菜品卖点、清晰优惠价/套餐价与随时退保障，文末附 3 个 #话题 标签。";
        };
        prompt.append("后端已精确核算的定价格局（文案中涉及价格必须严格一致，禁止擅自改价）：\n");
        prompt.append(discountStrategy).append("\n");
        prompt.append(channelStyleGuide).append("\n");
        prompt.append("排版与措辞红线：\n");
        prompt.append("1. 营销目标（如“清滞销”）仅供内部运营参考，严禁在面向顾客的文案中出现“清滞销”等内部字眼；\n");
        prompt.append("2. 严禁使用【】、「」、**、- 列表符等机械符号，禁止写成拍摄分镜脚本；\n");
        prompt.append("3. 第 1 行输出一句简洁吸睛的标题（25字以内），空一行后分 2~3 个自然短段落写卖点、准确价格与行动引导（总计 120~220 字）。");

        MaasClient.CallResult maasCall = maasClient.chatWithMeta(
                "你是精通本地生活餐饮零售运营的资深文案专家，擅长撰写可直接发布到美团团购、抖音配文和微信老客群的真诚自然高转化文案。必须严格遵守给定的促销定价数字，不使用方括号与 Markdown 符号。",
                prompt.toString(),
                0.7
        );
        if (maasCall.isSuccess()) {
            copywriting = sanitizeCopywriting(maasCall.getContent());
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
        pricingBreakdown.put("bundleOptions", bundleOptions);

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
     * 智能筛选当前门店“风味合拍 + 专属关联度高 + 高毛利”的搭售主品与多风格备选（Top 3）：
     * 1. 屏蔽纯白饭、餐具、纸巾、打包盒、蘸料等辅助耗材；
     * 2. 基于历史同单共现计算「提升度 Lift」，专门压制“人人都会点的万金油菜”，只给真正专属搭配加高分；
     * 3. 通过 7 大餐饮风味角色亲和矩阵（牛排/西餐、重口热菜、主食面饭、汤羹、素菜凉菜、甜点小吃、饮品酒水）
     *    实现“千菜千搭”（例如牛排优先配饮品/汤/小吃，汽水优先配重口热菜/烤肉，不再盲目全店配凉拌菠菜）；
     * 4. 筛选不同风格方向的 Top 3 候选供老板一键切换；若已接入华为云 MaaS 则由大模型从多样化白名单中按风味常识最终拍板；
     * 5. 若店长显式传入 anchorSkuCode，直接尊重店长指定搭档并照样精准核算毛利。
     */
    private AnchorPlan pickSmartAnchorPlan(
            Long storeId,
            String storeName,
            String industryType,
            String goal,
            StoreProduct target,
            List<StoreProduct> allProducts,
            BigDecimal marginThresholdPct,
            String requestedAnchorSku) {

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

        List<StoreProduct> decentPrice = stage1.stream()
                .filter(p -> p.getUnitPrice() != null && p.getUnitPrice().compareTo(MIN_DECENT_ANCHOR_PRICE) >= 0)
                .toList();
        List<StoreProduct> stage2 = decentPrice.isEmpty() ? stage1 : decentPrice;

        // 2. 拉取近 30 天单品销量、各单品订单数、全店订单总数及目标商品真实同单共现次数（用于计算提升度 Lift）
        Map<String, Long> salesQtyMap = new HashMap<>();
        Map<String, Long> skuOrderCountMap = new HashMap<>();
        Map<String, Long> coPurchaseMap = new HashMap<>();
        long totalStoreOrders = 0L;

        LocalDate maxDate = salesOrderMapper.selectMaxSaleDate(storeId);
        if (maxDate != null) {
            LocalDate start30 = maxDate.minusDays(29L);
            Long distinctOrders = salesOrderMapper.selectDistinctOrderCount(storeId, start30, maxDate);
            if (distinctOrders != null && distinctOrders > 0) {
                totalStoreOrders = distinctOrders;
            }
            List<Map<String, Object>> matrix = salesOrderMapper.selectSkuMatrix(storeId, start30, maxDate);
            if (matrix != null) {
                for (Map<String, Object> row : matrix) {
                    Object sku = row.get("skuCode");
                    if (sku == null) {
                        continue;
                    }
                    String skuKey = String.valueOf(sku);
                    Object qty = row.get("totalQuantity");
                    if (qty instanceof Number n) {
                        salesQtyMap.put(skuKey, n.longValue());
                    }
                    Object ordCnt = row.get("orderCount");
                    if (ordCnt instanceof Number n) {
                        skuOrderCountMap.put(skuKey, n.longValue());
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

        // 3. 保持足够丰富的多角色候选池（放宽至 >= 红线 即可进入风味匹配，避免仅因某道凉拌菜毛利 76% 就把所有饮品/热菜筛光）
        List<StoreProduct> healthyCandidates = stage2.stream()
                .filter(p -> calcMarginPct(p.getUnitPrice(), p.getUnitCost()).compareTo(marginThresholdPct) >= 0)
                .toList();
        List<StoreProduct> pool = healthyCandidates.isEmpty() ? stage2 : healthyCandidates;

        // 4. 按「7 大餐饮风味角色亲和 + 购物篮 Lift 提升度 + 合理价位协同 + 温和销量/毛利」综合打分
        CulinaryRole targetRole = classifyCulinaryRole(target);
        long targetOrders = skuOrderCountMap.getOrDefault(target.getSkuCode(), 0L);
        long finalTotalOrders = totalStoreOrders;

        List<ScoredCandidate> ranked = pool.stream()
                .map(p -> scoreAnchorCandidate(
                        target, targetRole, p, salesQtyMap, skuOrderCountMap, coPurchaseMap,
                        targetOrders, finalTotalOrders, marginThresholdPct))
                .sorted(Comparator.comparingDouble(ScoredCandidate::totalScore).reversed()
                        .thenComparing(Comparator.comparingDouble(ScoredCandidate::lift).reversed())
                        .thenComparing(Comparator.comparingLong(ScoredCandidate::coOrderCount).reversed()))
                .toList();

        // 5. 构建风格多元的候选名单（确保前 5 名覆盖不同餐饮角色，防止 5 个候选清一色全是凉菜或全是同品类）
        List<ScoredCandidate> diverseTop5 = pickDiverseCandidates(ranked, 5);
        List<ScoredCandidate> diverseTop3 = diverseTop5.subList(0, Math.min(3, diverseTop5.size()));

        List<AnchorSelection> alternativeSelections = new ArrayList<>();
        for (ScoredCandidate c : diverseTop3) {
            alternativeSelections.add(toRuleAnchorSelection(targetRole, c));
        }

        // 6. 若店长在前端手动指定或一键切换了某款搭档 SKU，优先采用店长选择
        if (StringUtils.hasText(requestedAnchorSku)) {
            String normalizedAnchor = requestedAnchorSku.trim();
            StoreProduct manualProd = rawCandidates.stream()
                    .filter(p -> normalizedAnchor.equalsIgnoreCase(p.getSkuCode()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "当前门店不存在指定的套餐搭档编码「" + normalizedAnchor + "」"));
            ScoredCandidate scoredManual = ranked.stream()
                    .filter(c -> c.product().getSkuCode().equalsIgnoreCase(manualProd.getSkuCode()))
                    .findFirst()
                    .orElseGet(() -> scoreAnchorCandidate(
                            target, targetRole, manualProd, salesQtyMap, skuOrderCountMap, coPurchaseMap,
                            targetOrders, finalTotalOrders, marginThresholdPct));
            String manualReason = String.format("店长自选搭配：%s（搭档毛利率 %.1f%%，后端已守底核算套餐价）",
                    manualProd.getProductName(), scoredManual.marginPct().doubleValue());
            AnchorSelection manualSel = new AnchorSelection(
                    manualProd, manualReason, scoredManual.coOrderCount(), scoredManual.lift(), "MANUAL_PICK");
            return new AnchorPlan(manualSel, alternativeSelections);
        }

        // 7. 若已接入真实华为云 MaaS，开放最多 35 款全店健康菜单宽视野，让大模型通读全店并一次挑出 3 个最佳场景搭档
        if (maasClient.isRealMode() && ranked.size() >= 2) {
            List<ScoredCandidate> wideCatalog = buildMaasWideCatalog(ranked, 35);
            List<AnchorSelection> aiPicks = pickTopAnchorsWithMaas(
                    storeName, industryType, goal, target, wideCatalog);
            if (!aiPicks.isEmpty()) {
                List<AnchorSelection> orderedAlts = new ArrayList<>(aiPicks);
                Set<String> usedSkus = new HashSet<>();
                for (AnchorSelection pick : aiPicks) {
                    usedSkus.add(pick.product().getSkuCode().toUpperCase(Locale.ROOT));
                }
                // 若大模型返回不足 3 个合法项，按规则多样化候选补足至 3 个供前端一键切换
                for (AnchorSelection alt : alternativeSelections) {
                    if (orderedAlts.size() >= 3) {
                        break;
                    }
                    if (usedSkus.add(alt.product().getSkuCode().toUpperCase(Locale.ROOT))) {
                        orderedAlts.add(alt);
                    }
                }
                return new AnchorPlan(orderedAlts.get(0), orderedAlts);
            }
        }

        AnchorSelection bestSel = alternativeSelections.get(0);
        return new AnchorPlan(bestSel, alternativeSelections);
    }

    /**
     * 为真实 MaaS 选品构建“全店宽视野健康菜单”（最多 limit 款）：
     * 1. 若全店健康商品 <= limit，100% 全量送给大模型通读，绝不受写死规则局限；
     * 2. 若门店 SKU 较多（如 100+ 菜品），优先保留真实同单共现 Top 10，再按品类/餐饮角色轮询均匀抽样，最后按销量与得分补齐，
     *    既控制 Token 开销（< 800 Token），又确保跨业态（餐饮/咖啡/披萨/超市）的潜在绝配都能进入大模型视野。
     */
    List<ScoredCandidate> buildMaasWideCatalog(List<ScoredCandidate> ranked, int limit) {
        if (ranked.size() <= limit) {
            return ranked;
        }
        List<ScoredCandidate> catalog = new ArrayList<>(limit);
        Set<String> seenSkus = new HashSet<>();

        // 第 1 层：优先纳入真实同单共现 Top 10
        ranked.stream()
                .filter(c -> c.coOrderCount() > 0)
                .sorted(Comparator.comparingLong(ScoredCandidate::coOrderCount).reversed()
                        .thenComparing(Comparator.comparingDouble(ScoredCandidate::lift).reversed()))
                .limit(10)
                .forEach(c -> {
                    if (catalog.size() < limit && seenSkus.add(c.product().getSkuCode())) {
                        catalog.add(c);
                    }
                });

        // 第 2 层：按真实业务品类 + 餐饮角色分桶轮询均匀抽样，避免某一高销量品类占满视野
        Map<String, List<ScoredCandidate>> buckets = new LinkedHashMap<>();
        for (ScoredCandidate c : ranked) {
            String cat = StringUtils.hasText(c.product().getCategory()) ? c.product().getCategory().trim() : "";
            String bucketKey = (cat.isEmpty() || "招牌单品".equals(cat)) ? c.role().name() : cat;
            buckets.computeIfAbsent(bucketKey, k -> new ArrayList<>()).add(c);
        }
        int round = 0;
        boolean addedAny = true;
        while (catalog.size() < limit && addedAny) {
            addedAny = false;
            for (List<ScoredCandidate> bucket : buckets.values()) {
                if (catalog.size() >= limit) {
                    break;
                }
                if (round < bucket.size()) {
                    ScoredCandidate c = bucket.get(round);
                    if (seenSkus.add(c.product().getSkuCode())) {
                        catalog.add(c);
                    }
                    addedAny = true;
                }
            }
            round++;
        }

        // 第 3 层：按综合得分补齐余下名额
        for (ScoredCandidate c : ranked) {
            if (catalog.size() >= limit) {
                break;
            }
            if (seenSkus.add(c.product().getSkuCode())) {
                catalog.add(c);
            }
        }
        return catalog;
    }

    /**
     * 按“跨餐饮角色多样性优先”挑选 Top N 候选：第一轮每个餐饮角色最多取 1 个最优代表，第二轮再按总分补齐。
     */
    private List<ScoredCandidate> pickDiverseCandidates(List<ScoredCandidate> ranked, int limit) {
        List<ScoredCandidate> result = new ArrayList<>();
        Set<CulinaryRole> seenRoles = new HashSet<>();
        Set<String> seenSkus = new HashSet<>();

        // 第一轮：优先每个餐饮角色挑 1 个得分最高的代表（如 1 饮品 + 1 汤品/小吃 + 1 热菜/主食）
        for (ScoredCandidate c : ranked) {
            if (result.size() >= limit) {
                break;
            }
            if (seenRoles.add(c.role())) {
                result.add(c);
                seenSkus.add(c.product().getSkuCode());
            }
        }
        // 第二轮：若不足 limit 个，按总分从高到低补齐
        for (ScoredCandidate c : ranked) {
            if (result.size() >= limit) {
                break;
            }
            if (seenSkus.add(c.product().getSkuCode())) {
                result.add(c);
            }
        }
        return result;
    }

    private AnchorSelection toRuleAnchorSelection(CulinaryRole targetRole, ScoredCandidate c) {
        boolean strongLift = c.coOrderCount() >= 2 && (c.lift() == 0.0 || c.lift() >= 1.15);
        String source = strongLift ? "CO_PURCHASE" : "COMPLEMENTARY_RULE";
        String reason = buildRulePairingReason(targetRole, c, strongLift);
        return new AnchorSelection(c.product(), reason, c.coOrderCount(), c.lift(), source);
    }

    /**
     * 在真实华为云 MaaS 模式下，开放最多 35 款全店健康在售商品白名单，
     * 由大模型结合真实业态与消费常识一次性挑选出最多 3 个不同场景的最佳搭档，后端逐一白名单核验防幻觉。
     */
    private List<AnchorSelection> pickTopAnchorsWithMaas(
            String storeName,
            String industryType,
            String goal,
            StoreProduct target,
            List<ScoredCandidate> wideCatalog) {
        try {
            int desiredCount = Math.min(3, wideCatalog.size());
            StringBuilder sb = new StringBuilder();
            sb.append(String.format("门店：%s（业态：%s），营销目标：%s。\n", storeName, industryType, goal));
            sb.append(String.format("当前要促销的目标商品：%s（品类：%s，售价 ¥%.2f）。\n",
                    target.getProductName(), target.getCategory(), target.getUnitPrice().doubleValue()));
            sb.append("以下是本店已通过去耗材与毛利健康校验的在售商品白名单（必须严格从中选择 skuCode，严禁编造菜单外商品）：\n");

            Map<String, ScoredCandidate> whitelist = new LinkedHashMap<>();
            for (ScoredCandidate c : wideCatalog) {
                StoreProduct p = c.product();
                whitelist.put(p.getSkuCode().toUpperCase(Locale.ROOT), c);
                String catLabel = (StringUtils.hasText(p.getCategory()) && !"招牌单品".equals(p.getCategory()))
                        ? p.getCategory()
                        : c.role().label;
                String coInfo = c.coOrderCount() > 0
                        ? String.format(" | 同单=%d次%s", c.coOrderCount(),
                        c.lift() >= 1.15 ? String.format("(关联%.1f倍)", c.lift()) : "")
                        : "";
                sb.append(String.format("- %s | %s | %s | ¥%.2f | 毛利%.0f%% | 月销%d%s\n",
                        p.getSkuCode(), p.getProductName(), catLabel,
                        p.getUnitPrice().doubleValue(), c.marginPct().doubleValue(),
                        c.salesQty(), coInfo));
            }

            sb.append(String.format(
                    "请站在真实顾客消费习惯与餐饮/零售搭配常识角度，按推荐度从高到低选出 %d 个不同消费场景的最佳搭档"
                            + "（例如：主菜配解腻饮品/汤品/小吃，饮品配招牌硬菜或烘焙甜点，零售选互补生活用品；绝不凑生硬搭配）。\n",
                    desiredCount));
            sb.append("仅返回紧凑 JSON，不要附加任何解释或 Markdown 标记："
                    + "{\"picks\":[{\"skuCode\":\"编码1\",\"reason\":\"22字以内接地气搭配理由\"}]}");

            MaasClient.CallResult call = maasClient.chatWithMeta(
                    "你是精通餐饮与实体零售的资深商品组合研发总监，深谙真实顾客点单心理与口味/场景搭配。必须严格从给定 skuCode 白名单中选择并返回标准 JSON。",
                    sb.toString(),
                    0.2
            );
            if (!call.isSuccess() || !StringUtils.hasText(call.getContent())) {
                return List.of();
            }
            String jsonText = extractFirstJsonObject(call.getContent());
            if (!StringUtils.hasText(jsonText)) {
                return List.of();
            }
            JsonNode root = JSON_MAPPER.readTree(jsonText);
            CulinaryRole targetRole = classifyCulinaryRole(target);

            List<AnchorSelection> verified = new ArrayList<>();
            Set<String> seen = new HashSet<>();

            JsonNode picksNode = root.path("picks");
            if (picksNode.isArray()) {
                for (JsonNode item : picksNode) {
                    if (verified.size() >= 3) {
                        break;
                    }
                    tryAppendVerifiedAiPick(item, whitelist, targetRole, seen, verified);
                }
            }
            // 兼容大模型偶发返回单选结构 {"skuCode":"...","reason":"..."}
            if (verified.isEmpty() && root.has("skuCode")) {
                tryAppendVerifiedAiPick(root, whitelist, targetRole, seen, verified);
            }
            return verified;
        } catch (Exception ex) {
            log.warn("MaaS 宽视野智能搭售选品解析失败，自动回退至本地风味互补与 Lift 关联最优结果: {}", ex.getMessage());
            return List.of();
        }
    }

    private void tryAppendVerifiedAiPick(
            JsonNode node,
            Map<String, ScoredCandidate> whitelist,
            CulinaryRole targetRole,
            Set<String> seen,
            List<AnchorSelection> out) {
        String chosenSku = node.path("skuCode").asText("").trim();
        if (!StringUtils.hasText(chosenSku)) {
            return;
        }
        String key = chosenSku.toUpperCase(Locale.ROOT);
        ScoredCandidate matched = whitelist.get(key);
        if (matched == null || !seen.add(key)) {
            return;
        }
        String aiReason = node.path("reason").asText("").trim();
        String finalReason = StringUtils.hasText(aiReason)
                ? aiReason
                : buildRulePairingReason(targetRole, matched, matched.coOrderCount() >= 2);
        out.add(new AnchorSelection(
                matched.product(), finalReason, matched.coOrderCount(), matched.lift(), "MAAS_SMART"));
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

    CulinaryRole classifyCulinaryRole(StoreProduct product) {
        String name = product.getProductName() == null ? "" : product.getProductName();
        String cat = product.getCategory() == null ? "" : product.getCategory();
        String combined = name + " " + cat;
        if (DRINK_ROLE_PATTERN.matcher(combined).find()) {
            return CulinaryRole.DRINK_BEVERAGE;
        }
        if (GRILL_WESTERN_PATTERN.matcher(combined).find()) {
            return CulinaryRole.GRILL_STEAK_WESTERN;
        }
        if (SOUP_BROTH_PATTERN.matcher(combined).find()) {
            return CulinaryRole.SOUP_BROTH;
        }
        if (BAKERY_SNACK_PATTERN.matcher(combined).find()) {
            return CulinaryRole.BAKERY_SNACK;
        }
        if (COLD_VEG_PATTERN.matcher(combined).find()) {
            return CulinaryRole.COLD_VEG;
        }
        if (STAPLE_MEAL_PATTERN.matcher(combined).find()) {
            return CulinaryRole.STAPLE_MEAL;
        }
        return CulinaryRole.HOT_MEAT_SPICY;
    }

    private ScoredCandidate scoreAnchorCandidate(
            StoreProduct target,
            CulinaryRole targetRole,
            StoreProduct cand,
            Map<String, Long> salesQtyMap,
            Map<String, Long> skuOrderCountMap,
            Map<String, Long> coPurchaseMap,
            long targetOrders,
            long totalStoreOrders,
            BigDecimal marginThresholdPct) {

        long salesQty = salesQtyMap.getOrDefault(cand.getSkuCode(), 0L);
        long candOrders = skuOrderCountMap.getOrDefault(cand.getSkuCode(), 0L);
        long coCount = coPurchaseMap.getOrDefault(cand.getSkuCode(), 0L);
        BigDecimal marginPct = calcMarginPct(cand.getUnitPrice(), cand.getUnitCost());
        CulinaryRole candRole = classifyCulinaryRole(cand);

        // 1. 精细 7 角色风味互补得分（绝对主导：让不同菜匹配真正合拍的风味搭档，而非全店盲目配销量第一）
        double compScore = resolveCulinaryAffinityScore(target, targetRole, cand, candRole);

        // 2. 购物篮关联提升度 Lift：只奖励“跟目标菜专属强关联”的搭档，压制“跟谁都一起点的万金油高销量菜”
        double lift = 0.0;
        double coScore = 0.0;
        if (coCount >= 2) {
            if (totalStoreOrders > 0 && targetOrders > 0 && candOrders > 0) {
                lift = (coCount * 1.0 * totalStoreOrders) / (targetOrders * 1.0 * candOrders);
                if (lift >= 1.15) {
                    coScore = Math.log1p(coCount) * Math.min(3.5, lift) * 14.0;
                }
            } else {
                // 当外部数据未提供全店总订单分母时，按适度共现权重加分
                coScore = Math.log1p(coCount) * 16.0;
            }
        }

        // 3. 合理价位协同分（避免把 55 元牛排硬搭 5 元小食，或把 5 元汽水搭成离谱天价）
        double priceSynergy = resolvePriceSynergyScore(target, targetRole, cand, candRole);

        // 4. 温和的畅销度与毛利健康度分（刻意控制上限，绝不让单个 76% 毛利的凉拌素菜凭借高销量统治全店）
        double salesScore = Math.min(10.0, Math.log1p(Math.max(0L, salesQty)) * 2.0);
        double marginScore = Math.max(0.0, Math.min(6.0, (marginPct.doubleValue() - marginThresholdPct.doubleValue()) * 0.12));

        // 5. 极温和的菜品专属多样性微扰（0 ~ 2.5 分），同档同类优质菜不再全店千篇一律死盯同一道
        double diversityJitter = (Math.abs((target.getSkuCode() + "|" + cand.getSkuCode()).hashCode()) % 25) / 10.0;

        double totalScore = compScore + coScore + priceSynergy + salesScore + marginScore + diversityJitter;
        return new ScoredCandidate(cand, candRole, salesQty, coCount, lift, marginPct, totalScore);
    }

    private double resolveCulinaryAffinityScore(
            StoreProduct target, CulinaryRole targetRole, StoreProduct cand, CulinaryRole candRole) {
        String targetText = (target.getProductName() == null ? "" : target.getProductName())
                + " " + (target.getCategory() == null ? "" : target.getCategory());
        String candText = (cand.getProductName() == null ? "" : cand.getProductName())
                + " " + (cand.getCategory() == null ? "" : cand.getCategory());

        return switch (targetRole) {
            case GRILL_STEAK_WESTERN -> switch (candRole) {
                case DRINK_BEVERAGE -> 48.0; // 牛排/西餐配红酒/果饮/汽水解腻是黄金搭档
                case SOUP_BROTH -> 38.0;     // 牛排配浓汤/例汤
                case BAKERY_SNACK -> 35.0;   // 牛排/披萨配薯条/甜点/小吃
                case STAPLE_MEAL -> 26.0;    // 搭配意面/主食简餐
                case COLD_VEG -> (candText.contains("沙拉") || candText.toLowerCase(Locale.ROOT).contains("salad"))
                        ? 34.0 : 4.0;        // 仅西式沙拉适合配牛排，中式凉拌菠菜不强行硬配牛排！
                case HOT_MEAT_SPICY -> 16.0;
                case GRILL_STEAK_WESTERN -> 12.0;
            };
            case HOT_MEAT_SPICY -> switch (candRole) {
                case DRINK_BEVERAGE -> 48.0; // 烤鱼/川菜/热菜硬菜配冰饮/汽水/啤酒解辣解腻
                case BAKERY_SNACK -> 32.0;   // 配冰粉/小吃/甜点
                case SOUP_BROTH -> 26.0;
                case COLD_VEG -> 22.0;       // 重口热菜可配爽口凉菜解油腻
                case STAPLE_MEAL -> 20.0;
                case GRILL_STEAK_WESTERN -> 12.0;
                case HOT_MEAT_SPICY -> 8.0;
            };
            case DRINK_BEVERAGE -> {
                boolean isCafeOrTea = CAFE_TEA_DRINK_PATTERN.matcher(targetText).find();
                if (isCafeOrTea) {
                    yield switch (candRole) {
                        case BAKERY_SNACK -> 48.0;        // 咖啡/奶茶配烘焙甜点/可颂/蛋糕
                        case STAPLE_MEAL -> 34.0;         // 工作简餐配饮品
                        case GRILL_STEAK_WESTERN -> 30.0;
                        case HOT_MEAT_SPICY -> 22.0;
                        case SOUP_BROTH -> 6.0;
                        case COLD_VEG -> -8.0;            // 喝咖啡奶茶绝不硬配凉拌菠菜
                        case DRINK_BEVERAGE -> -26.0;
                    };
                } else {
                    // 汽水/可乐/啤酒/凉茶/酸梅汤：经典佐餐解辣饮品，必须优先配热菜硬菜/烧烤/牛排/小吃
                    yield switch (candRole) {
                        case HOT_MEAT_SPICY -> 48.0;
                        case GRILL_STEAK_WESTERN -> 44.0;
                        case BAKERY_SNACK -> 36.0;
                        case STAPLE_MEAL -> 28.0;
                        case SOUP_BROTH -> 10.0;
                        case COLD_VEG -> -6.0;            // 汽水绝不优先配凉拌菠菜
                        case DRINK_BEVERAGE -> -28.0;
                    };
                }
            }
            case STAPLE_MEAL -> switch (candRole) {
                case DRINK_BEVERAGE -> 46.0; // 面/饭配饮品
                case BAKERY_SNACK -> 36.0;   // 配小吃/炸鸡/卤味
                case SOUP_BROTH -> 32.0;     // 饭面配汤
                case COLD_VEG -> 26.0;       // 主食佐餐小菜
                case HOT_MEAT_SPICY -> 22.0;
                case GRILL_STEAK_WESTERN -> 18.0;
                case STAPLE_MEAL -> -12.0;
            };
            case BAKERY_SNACK -> switch (candRole) {
                case DRINK_BEVERAGE -> 48.0; // 甜点小吃配饮品
                case GRILL_STEAK_WESTERN -> 32.0;
                case HOT_MEAT_SPICY -> 28.0;
                case STAPLE_MEAL -> 24.0;
                case SOUP_BROTH -> 16.0;
                case COLD_VEG -> 6.0;
                case BAKERY_SNACK -> -10.0;
            };
            case COLD_VEG -> switch (candRole) {
                case HOT_MEAT_SPICY -> 46.0; // 爽口素菜凉菜配大荤热菜
                case STAPLE_MEAL -> 36.0;    // 凉菜配面饭主食
                case GRILL_STEAK_WESTERN -> 24.0;
                case SOUP_BROTH -> 22.0;
                case BAKERY_SNACK -> 14.0;
                case DRINK_BEVERAGE -> 10.0;
                case COLD_VEG -> -18.0;
            };
            case SOUP_BROTH -> switch (candRole) {
                case STAPLE_MEAL -> 46.0;    // 汤品配饭面主食
                case HOT_MEAT_SPICY -> 38.0;
                case GRILL_STEAK_WESTERN -> 34.0;
                case BAKERY_SNACK -> 24.0;
                case COLD_VEG -> 20.0;
                case DRINK_BEVERAGE -> 8.0;
                case SOUP_BROTH -> -20.0;
            };
        };
    }

    private double resolvePriceSynergyScore(
            StoreProduct target, CulinaryRole targetRole, StoreProduct cand, CulinaryRole candRole) {
        double targetPrice = target.getUnitPrice() == null ? 0.0 : target.getUnitPrice().doubleValue();
        double candPrice = cand.getUnitPrice() == null ? 0.0 : cand.getUnitPrice().doubleValue();
        // 目标是平价饮品时，搭档优先选体面的主菜/硬菜/小吃（¥15~¥78）撑起套餐价值感
        if (targetRole == CulinaryRole.DRINK_BEVERAGE && targetPrice <= 15.0) {
            return (candPrice >= 15.0 && candPrice <= 88.0) ? 8.0 : 3.0;
        }
        // 目标是中高价主菜/牛排时，搭档是合理价位的饮品/汤/小吃（¥6~¥40）最容易促成加购
        if ((targetRole == CulinaryRole.GRILL_STEAK_WESTERN || targetRole == CulinaryRole.HOT_MEAT_SPICY)
                && targetPrice >= 30.0) {
            if (candRole == CulinaryRole.DRINK_BEVERAGE) {
                return (candPrice >= 5.0 && candPrice <= 38.0) ? 9.0 : 5.0;
            }
            return (candPrice >= 10.0 && candPrice <= 45.0) ? 7.0 : 3.0;
        }
        return candPrice >= 10.0 ? 5.0 : 2.0;
    }

    private String buildRulePairingReason(CulinaryRole targetRole, ScoredCandidate best, boolean strongLift) {
        if (strongLift) {
            if (best.lift() >= 1.15) {
                return String.format("近 30 天真实订单同点 %d 次（专属关联度 %.1f 倍），且搭档毛利率达 %.1f%%",
                        best.coOrderCount(), best.lift(), best.marginPct().doubleValue());
            }
            return String.format("近 30 天与目标品在真实订单中共现 %d 次，老客高频同点且毛利率达 %.1f%%",
                    best.coOrderCount(), best.marginPct().doubleValue());
        }
        if (targetRole == CulinaryRole.GRILL_STEAK_WESTERN && best.role() == CulinaryRole.DRINK_BEVERAGE) {
            return String.format("烤肉/牛排配解腻饮品（搭档毛利率 %.1f%%），口感互补且最易促成加购", best.marginPct().doubleValue());
        }
        if (targetRole == CulinaryRole.HOT_MEAT_SPICY && best.role() == CulinaryRole.DRINK_BEVERAGE) {
            return String.format("重口热菜配清爽饮品（搭档毛利率 %.1f%%），解辣解腻、提升连带转化", best.marginPct().doubleValue());
        }
        if (targetRole == CulinaryRole.DRINK_BEVERAGE
                && (best.role() == CulinaryRole.HOT_MEAT_SPICY || best.role() == CulinaryRole.GRILL_STEAK_WESTERN)) {
            return String.format("用高人气「%s」带动平价饮品成套售卖（主菜毛利率 %.1f%%），显著拉高客单价",
                    best.role().label, best.marginPct().doubleValue());
        }
        if ((targetRole == CulinaryRole.DRINK_BEVERAGE && best.role() == CulinaryRole.BAKERY_SNACK)
                || (targetRole == CulinaryRole.BAKERY_SNACK && best.role() == CulinaryRole.DRINK_BEVERAGE)) {
            return String.format("人气「饮品 + 甜点小吃」下午茶/佐餐搭档（毛利率 %.1f%%），顾客下单意愿高",
                    best.marginPct().doubleValue());
        }
        return String.format("「%s + %s」跨角色互补组合（搭档毛利率 %.1f%%），兼顾点单合理性与整单利润",
                targetRole.label, best.role().label, best.marginPct().doubleValue());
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
        bundle.put("anchorRoleLabel", classifyCulinaryRole(anchor).label);
        bundle.put("anchorUnitPrice", anchor.getUnitPrice().setScale(2, RoundingMode.HALF_UP));
        bundle.put("anchorUnitCost", anchor.getUnitCost().setScale(2, RoundingMode.HALF_UP));
        bundle.put("anchorMarginPct", calcMarginPct(anchor.getUnitPrice(), anchor.getUnitCost()));
        bundle.put("coOrderCount", selection.coOrderCount());
        bundle.put("coLift", Math.round(selection.lift() * 100.0) / 100.0);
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

    enum CulinaryRole {
        GRILL_STEAK_WESTERN("烤肉/西式主菜"),
        HOT_MEAT_SPICY("热菜/招牌硬菜"),
        STAPLE_MEAL("招牌主食"),
        SOUP_BROTH("滋补汤品"),
        COLD_VEG("爽口凉菜/素菜"),
        BAKERY_SNACK("甜点/人气小吃"),
        DRINK_BEVERAGE("解腻饮品/酒水");

        final String label;

        CulinaryRole(String label) {
            this.label = label;
        }
    }

    private record ScoredCandidate(
            StoreProduct product,
            CulinaryRole role,
            long salesQty,
            long coOrderCount,
            double lift,
            BigDecimal marginPct,
            double totalScore) {
    }

    private record AnchorSelection(
            StoreProduct product,
            String pairingReason,
            long coOrderCount,
            double lift,
            String selectionSource) {
    }

    private record AnchorPlan(
            AnchorSelection selected,
            List<AnchorSelection> alternatives) {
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

        String themeTitle = switch (goal) {
            case "清滞销" -> "今日限时鲜享特惠";
            case "拉新客" -> "新客到店尝鲜福利";
            default -> "老客专属宠粉回馈";
        };

        String name = p.getProductName();
        String origPriceText = formatMoney(p.getUnitPrice());
        String promoPriceText = formatMoney(promoPrice);
        boolean hasBundle = bundle != null && bundle.get("anchorProductName") != null;
        String anchorName = hasBundle ? String.valueOf(bundle.get("anchorProductName")) : "";
        String bundleOrigText = hasBundle ? formatMoney((BigDecimal) bundle.get("bundleOriginalPrice")) : "";
        String bundlePromoText = hasBundle ? formatMoney((BigDecimal) bundle.get("bundlePromoPrice")) : "";
        String bundleSaveText = hasBundle ? formatMoney((BigDecimal) bundle.get("bundleDiscountAmount")) : "";
        String hashTagName = name.replaceAll("\\s+", "");

        String offerParagraph;
        if (belowMarginRedline && hasBundle) {
            offerParagraph = String.format(
                    "人气组合 %s + %s 原价 ¥%s，今天组合套餐价只要 ¥%s，直接立省 ¥%s，一份价钱一次尝到两道招牌美味。",
                    anchorName, name, bundleOrigText, bundlePromoText, bundleSaveText);
        } else if (hasBundle) {
            offerParagraph = String.format(
                    "招牌 %s 原价 ¥%s，今日单品活动价仅需 ¥%s；想吃得更丰盛，推荐直接选 %s + %s 双品套餐，原价 ¥%s，套餐价 ¥%s，立省 ¥%s。",
                    name, origPriceText, promoPriceText, anchorName, name, bundleOrigText, bundlePromoText, bundleSaveText);
        } else {
            offerParagraph = String.format(
                    "招牌 %s 原价 ¥%s，今日活动福利价仅需 ¥%s，品质分量一点不缩水。",
                    name, origPriceText, promoPriceText);
        }

        if ("抖音短视频".equals(channel)) {
            String headline = (belowMarginRedline && hasBundle)
                    ? String.format("附近吃货快看，%s + %s 套餐今天直降 ¥%s", anchorName, name, bundleSaveText)
                    : String.format("附近吃货注意，%s 今天限时 ¥%s 就能拿下", name, promoPriceText);
            return String.format(
                    "%s\n\n%s\n\n每日新鲜现做、用料扎实，点击左下角门店团购即可囤券，支持随时退和过期自动退，今日限量供应先到先得。\n\n#本地美食推荐 #宝藏小店 #%s",
                    headline, offerParagraph, hashTagName);
        }

        if ("微信社群".equals(channel)) {
            String headline = String.format("各位老朋友，店里今天准备了%s", themeTitle);
            return String.format(
                    "%s\n\n%s\n\n都是当天新鲜备料现做，支持到店堂食和小程序提前下单免排队。活动仅限今日营业时间内有效，需要的朋友直接在群里回复 1，我提前帮大家留好。",
                    headline, offerParagraph);
        }

        String headline = (belowMarginRedline && hasBundle)
                ? String.format("%s：%s + %s 双品套餐 ¥%s", themeTitle, anchorName, name, bundlePromoText)
                : String.format("%s：%s 限时特惠 ¥%s", themeTitle, name, promoPriceText);
        return String.format(
                "%s\n\n%s\n\n门店每日新鲜备料现做，堂食与到店自提均可使用，未核销随时自动退。点击下方立即抢购，锁定今日优惠名额。\n\n#美团高分好店 #今日必点 #%s",
                headline, offerParagraph, hashTagName);
    }

    /**
     * 轻度清洗大模型偶发输出的 Markdown 强调符号或多余方括号，保持可直接复制发布的自然排版。
     */
    private String sanitizeCopywriting(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        return raw.replace("**", "")
                .replaceAll("(?m)^\\s*[-*]\\s+", "")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }

    private String formatMoney(BigDecimal val) {
        if (val == null) {
            return "0";
        }
        BigDecimal normalized = val.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros();
        return normalized.scale() < 0 ? normalized.setScale(0, RoundingMode.HALF_UP).toPlainString() : normalized.toPlainString();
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
