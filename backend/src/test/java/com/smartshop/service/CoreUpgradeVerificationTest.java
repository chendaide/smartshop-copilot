package com.smartshop.service;

import com.smartshop.ai.MaasClient;
import com.smartshop.ai.SqlSafetyValidator;
import com.smartshop.auth.UserContext;
import com.smartshop.config.SmartShopProperties;
import com.smartshop.controller.SystemStatusController;
import com.smartshop.dto.SystemStatusVO;
import com.smartshop.entity.AnomalyAlert;
import com.smartshop.entity.MarketingCampaign;
import com.smartshop.entity.StoreInfo;
import com.smartshop.entity.StoreProduct;
import com.smartshop.mapper.AiChatLogMapper;
import com.smartshop.mapper.AnomalyAlertMapper;
import com.smartshop.mapper.MarketingCampaignMapper;
import com.smartshop.mapper.RestockPlanMapper;
import com.smartshop.mapper.SalesOrderMapper;
import com.smartshop.mapper.StoreInfoMapper;
import com.smartshop.mapper.StoreProductMapper;
import com.smartshop.monitor.DataSourceModeResolver;
import com.smartshop.monitor.MaasRuntimeStatusHolder;
import com.smartshop.monitor.RedisAvailabilityHolder;
import com.smartshop.monitor.RedisAvailabilityProbe;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 核心升级验证单元测试：
 * 1. 备货零销量营业日口径、严禁天气组日均相加、无保底多起点滚动回测；
 * 2. 营销无效 SKU 拒绝、门店红线复用、组合套餐毛利精确核算；
 * 3. MaaS 运行态真实观测与 Redis 降级定时/主动复检；
 * 4. Text-to-SQL 动态门店上下文注入、安全拒绝绝不重试与有限语法单次自愈。
 */
class CoreUpgradeVerificationTest {

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void restockShouldUseZeroSalesBusinessDayPolicyWithoutWeatherSumInflationOrArtificialFloors() {
        StoreProductMapper productMapper = mock(StoreProductMapper.class);
        SalesOrderMapper orderMapper = mock(SalesOrderMapper.class);
        RestockPlanMapper planMapper = mock(RestockPlanMapper.class);
        RestockService service = new RestockService(productMapper, orderMapper, planMapper);

        StoreProduct sku = new StoreProduct();
        sku.setStoreId(2L);
        sku.setSkuCode("TEA001");
        sku.setProductName("生椰冰拿铁");
        sku.setCategory("精品咖啡");
        sku.setUnitPrice(new BigDecimal("19.00"));
        sku.setUnitCost(new BigDecimal("6.00"));
        sku.setShelfLifeDays(1);
        sku.setStatus(1);

        // 构造 16 个营业日：前 10 个工作日分别覆盖晴/雨/阴，且每天稳定卖 10 份（含 2 个零销量营业日检查分母口径）
        LocalDate base = LocalDate.of(2026, 5, 1);
        List<RestockService.BusinessDay> days = new ArrayList<>();
        Map<LocalDate, Map<String, Long>> sales = new HashMap<>();
        String[] weathers = {"晴", "晴", "雨", "阴", "晴", "晴", "雨", "阴"};
        for (int i = 0; i < 16; i++) {
            LocalDate d = base.plusDays(i);
            boolean wk = d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY;
            String w = weathers[i % weathers.length];
            days.add(new RestockService.BusinessDay(d, wk, w));
            // 故意让第 1 天与第 2 天销量为 0（门店营业但该 SKU 卖 0 份），其余营业日固定 10 份
            long qty = (i == 0 || i == 1) ? 0L : (wk ? 14L : 10L);
            if (qty > 0) {
                sales.put(d, Map.of("TEA001", qty));
            } else {
                sales.put(d, Map.of("OTHER_SKU", 5L));
            }
        }

        // 1. 验证单品预测不会被晴/雨/阴三组日均相加放大成 30 份
        RestockService.WeatherSampleProfile profile = new RestockService.WeatherSampleProfile(
                "DATA_DRIVEN", true, false, "测试多天气样本");
        RestockService.SkuForecast weekdayForecast = service.forecastSku(sku, days, sales, "晴", false, profile);
        assertTrue(weekdayForecast.recommendedQty() >= 8 && weekdayForecast.recommendedQty() <= 14,
                "工作日推荐量应贴近真实日均 10 份左右，绝不能因多天气分组相加膨胀，实际=" + weekdayForecast.recommendedQty());

        // 2. 验证零销量营业日正确计入分母（16 个营业日，若全 0 销量应推荐 0 份而非硬塞 2~3 份）
        StoreProduct deadSku = new StoreProduct();
        deadSku.setStoreId(2L);
        deadSku.setSkuCode("TEA999");
        deadSku.setProductName("零动销测试品");
        deadSku.setCategory("烘焙甜点");
        deadSku.setUnitPrice(new BigDecimal("20.00"));
        deadSku.setUnitCost(new BigDecimal("8.00"));
        deadSku.setShelfLifeDays(1);
        RestockService.SkuForecast zeroForecast = service.forecastSku(deadSku, days, sales, "晴", false, profile);
        assertEquals(0, zeroForecast.baselineQty());
        assertEquals(0, zeroForecast.recommendedQty());

        // 3. 验证多起点滚动回测无保底造假（不再出现固定 >= 25% 或 >= 36.5 元）
        Map<String, Object> bt = service.runRollingOriginBacktest(List.of(sku), days, sales);
        assertEquals(true, bt.get("available"));
        assertEquals(7, bt.get("originDays"));
        assertNotNull(bt.get("aiWmapePct"));
        assertNotNull(bt.get("baselineWmapePct"));
        BigDecimal simSaving = (BigDecimal) bt.get("simDailySavingYuan");
        assertTrue(simSaving.compareTo(new BigDecimal("36.50")) < 0,
                "单品小销量场景不应出现硬编码 36.50 元保底，实际=" + simSaving);

        // 4. 验证精简后的推荐原因不再每行重复“含零销日/天气样本单一”废话
        assertFalse(weekdayForecast.reason().contains("含零销日"));
        assertFalse(weekdayForecast.reason().contains("历史天气样本单一"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void marketingShouldRejectInvalidSkuAndAccuratelyCalculateBundleMarginWithStoreRedline() {
        StoreProductMapper productMapper = mock(StoreProductMapper.class);
        MarketingCampaignMapper campaignMapper = mock(MarketingCampaignMapper.class);
        StoreInfoMapper storeInfoMapper = mock(StoreInfoMapper.class);
        AnomalyAlertMapper alertMapper = mock(AnomalyAlertMapper.class);
        SalesOrderMapper orderMapper = mock(SalesOrderMapper.class);
        MaasClient maasClient = mock(MaasClient.class);

        StoreInfo teaStore = new StoreInfo();
        teaStore.setId(2L);
        teaStore.setStoreName("云端茶咖体验店");
        teaStore.setIndustryType("现制茶饮");
        teaStore.setMarginThreshold(new BigDecimal("28.00"));

        StoreProduct lowMarginDrink = new StoreProduct();
        lowMarginDrink.setStoreId(2L);
        lowMarginDrink.setSkuCode("TEA004");
        lowMarginDrink.setProductName("鲜果满杯杨枝甘露");
        lowMarginDrink.setCategory("现制茶饮");
        lowMarginDrink.setUnitPrice(new BigDecimal("22.00"));
        lowMarginDrink.setUnitCost(new BigDecimal("16.80")); // 毛利率 23.6% < 门店红线 28%
        lowMarginDrink.setShelfLifeDays(1);
        lowMarginDrink.setStatus(1);

        StoreProduct starLatte = new StoreProduct();
        starLatte.setStoreId(2L);
        starLatte.setSkuCode("TEA001");
        starLatte.setProductName("生椰冰拿铁");
        starLatte.setCategory("精品咖啡");
        starLatte.setUnitPrice(new BigDecimal("19.00"));
        starLatte.setUnitCost(new BigDecimal("5.80")); // 毛利率 69.5%
        starLatte.setShelfLifeDays(1);
        starLatte.setStatus(1);

        when(productMapper.selectList(any())).thenReturn(List.of(starLatte, lowMarginDrink));
        when(storeInfoMapper.selectById(2L)).thenReturn(teaStore);
        when(orderMapper.selectMaxSaleDate(2L)).thenReturn(LocalDate.of(2026, 5, 20));
        when(orderMapper.selectSkuMatrix(eq(2L), any(), any())).thenReturn(List.of(
                Map.of("skuCode", "TEA001", "totalQuantity", 180L),
                Map.of("skuCode", "TEA004", "totalQuantity", 30L)
        ));
        when(maasClient.chatWithMeta(anyString(), anyString(), anyDouble())).thenReturn(MaasClient.CallResult.mock());

        MarketingService marketingService = new MarketingService(
                productMapper, campaignMapper, storeInfoMapper, alertMapper, orderMapper, maasClient);

        UserContext.set(1L, "demo", 2L, UserContext.ROLE_OWNER);

        // 1. 门店 2 传入不存在的门店 1 编码 SKU011 必须直接报错，绝不静默替换
        IllegalArgumentException invalidEx = assertThrows(IllegalArgumentException.class,
                () -> marketingService.generateCampaign("SKU011", "清滞销", "美团团购"));
        assertTrue(invalidEx.getMessage().contains("SKU011"));

        // 2. 传入门店 2 的低毛利商品 TEA004：单品锁原价禁直降，并精确核算与明星品 TEA001 的组合毛利
        Map<String, Object> res = marketingService.generateCampaign("TEA004", "清滞销", "美团团购");
        Map<String, Object> breakdown = (Map<String, Object>) res.get("pricingBreakdown");
        assertEquals(true, breakdown.get("belowMarginRedline"));
        assertEquals(new BigDecimal("22.00"), res.get("recommendedPromoPrice"));

        Map<String, Object> bundle = (Map<String, Object>) breakdown.get("bundle");
        assertNotNull(bundle);
        assertEquals("TEA001", bundle.get("anchorSkuCode"));
        BigDecimal bundleOrig = (BigDecimal) bundle.get("bundleOriginalPrice");
        BigDecimal bundlePromo = (BigDecimal) bundle.get("bundlePromoPrice");
        BigDecimal bundleCost = (BigDecimal) bundle.get("bundleTotalCost");
        BigDecimal bundleProfit = (BigDecimal) bundle.get("bundleProfit");
        BigDecimal bundleMargin = (BigDecimal) bundle.get("bundleMarginPct");

        assertEquals(new BigDecimal("41.00"), bundleOrig);
        assertEquals(new BigDecimal("22.60"), bundleCost);
        assertEquals(bundlePromo.subtract(bundleCost), bundleProfit);
        assertTrue(bundleMargin.compareTo(new BigDecimal("28.0")) >= 0,
                "组合套餐折后毛利率必须守住门店 28% 红线，实际=" + bundleMargin);
        verify(campaignMapper).insert(any(MarketingCampaign.class));

        // 3. 不传 skuCode 时优先推荐当前门店待处理告警对应商品
        AnomalyAlert alert = new AnomalyAlert();
        alert.setStoreId(2L);
        alert.setAlertType("滞销预警");
        alert.setTargetName("鲜果满杯杨枝甘露");
        alert.setStatus(0);
        when(alertMapper.selectList(any())).thenReturn(List.of(alert));
        Map<String, Object> autoRes = marketingService.generateCampaign(null, "清滞销", "微信社群");
        StoreProduct autoProd = (StoreProduct) autoRes.get("product");
        assertEquals("TEA004", autoProd.getSkuCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void marketingBundleShouldExcludeRiceAccessoriesAndPreferCoPurchasedOrComplementaryDish() {
        StoreProductMapper productMapper = mock(StoreProductMapper.class);
        MarketingCampaignMapper campaignMapper = mock(MarketingCampaignMapper.class);
        StoreInfoMapper storeInfoMapper = mock(StoreInfoMapper.class);
        AnomalyAlertMapper alertMapper = mock(AnomalyAlertMapper.class);
        SalesOrderMapper orderMapper = mock(SalesOrderMapper.class);
        MaasClient maasClient = mock(MaasClient.class);

        StoreInfo chineseStore = new StoreInfo();
        chineseStore.setId(3L);
        chineseStore.setStoreName("川味小馆");
        chineseStore.setIndustryType("中式正餐");
        chineseStore.setMarginThreshold(new BigDecimal("25.00"));

        StoreProduct soda = new StoreProduct();
        soda.setStoreId(3L);
        soda.setSkuCode("DRK001");
        soda.setProductName("北冰洋汽水");
        soda.setCategory("酒水饮料");
        soda.setUnitPrice(new BigDecimal("5.00"));
        soda.setUnitCost(new BigDecimal("2.75"));
        soda.setStatus(1);

        StoreProduct plainRice = new StoreProduct();
        plainRice.setStoreId(3L);
        plainRice.setSkuCode("ST001");
        plainRice.setProductName("白饭/小碗");
        plainRice.setCategory("主食");
        plainRice.setUnitPrice(new BigDecimal("0.50"));
        plainRice.setUnitCost(new BigDecimal("0.10"));
        plainRice.setStatus(1);

        StoreProduct tableware = new StoreProduct();
        tableware.setStoreId(3L);
        tableware.setSkuCode("ACC001");
        tableware.setProductName("消毒餐具");
        tableware.setCategory("餐具耗材");
        tableware.setUnitPrice(new BigDecimal("2.00"));
        tableware.setUnitCost(new BigDecimal("0.50"));
        tableware.setStatus(1);

        StoreProduct friedRice = new StoreProduct();
        friedRice.setStoreId(3L);
        friedRice.setSkuCode("MAIN002");
        friedRice.setProductName("扬州炒饭");
        friedRice.setCategory("招牌主食");
        friedRice.setUnitPrice(new BigDecimal("22.00"));
        friedRice.setUnitCost(new BigDecimal("7.00"));
        friedRice.setStatus(1);

        StoreProduct grilledFish = new StoreProduct();
        grilledFish.setStoreId(3L);
        grilledFish.setSkuCode("MAIN001");
        grilledFish.setProductName("招牌香辣烤鱼");
        grilledFish.setCategory("热菜硬菜");
        grilledFish.setUnitPrice(new BigDecimal("68.00"));
        grilledFish.setUnitCost(new BigDecimal("26.00"));
        grilledFish.setStatus(1);

        when(productMapper.selectList(any())).thenReturn(List.of(plainRice, tableware, soda, friedRice, grilledFish));
        when(storeInfoMapper.selectById(3L)).thenReturn(chineseStore);
        when(orderMapper.selectMaxSaleDate(3L)).thenReturn(LocalDate.of(2026, 8, 31));
        when(orderMapper.selectSkuMatrix(eq(3L), any(), any())).thenReturn(List.of(
                Map.of("skuCode", "ST001", "totalQuantity", 980L),
                Map.of("skuCode", "ACC001", "totalQuantity", 850L),
                Map.of("skuCode", "MAIN002", "totalQuantity", 90L),
                Map.of("skuCode", "MAIN001", "totalQuantity", 120L)
        ));
        when(orderMapper.selectCoPurchasedSkus(eq(3L), eq("DRK001"), any(), any())).thenReturn(List.of(
                Map.of("skuCode", "ST001", "coOrderCount", 120L),
                Map.of("skuCode", "MAIN001", "coOrderCount", 35L)
        ));
        when(maasClient.isRealMode()).thenReturn(false);
        when(maasClient.chatWithMeta(anyString(), anyString(), anyDouble())).thenReturn(MaasClient.CallResult.mock());

        MarketingService marketingService = new MarketingService(
                productMapper, campaignMapper, storeInfoMapper, alertMapper, orderMapper, maasClient);

        // 验证纯白饭/餐具会被屏蔽，而正经炒饭不会被误杀
        assertTrue(marketingService.isNonAnchorAccessory(plainRice));
        assertTrue(marketingService.isNonAnchorAccessory(tableware));
        assertFalse(marketingService.isNonAnchorAccessory(friedRice));

        UserContext.set(1L, "owner", 3L, UserContext.ROLE_OWNER);

        // 1. 规则 + 真实同单共现模式：绝不会配白饭/餐具，而是精准匹配同单共现的「招牌香辣烤鱼」
        Map<String, Object> res = marketingService.generateCampaign("DRK001", "清滞销", "美团团购");
        Map<String, Object> breakdown = (Map<String, Object>) res.get("pricingBreakdown");
        Map<String, Object> bundle = (Map<String, Object>) breakdown.get("bundle");
        assertNotNull(bundle);
        assertEquals("MAIN001", bundle.get("anchorSkuCode"));
        assertEquals("招牌香辣烤鱼", bundle.get("anchorProductName"));
        assertEquals("CO_PURCHASE", bundle.get("selectionSource"));
        assertEquals(35L, bundle.get("coOrderCount"));

        // 2. 真实 MaaS 宽视野模式下：模型通读健康菜单并一次返回多搭档，且后端自动过滤幻觉 SKU 并精确锁死毛利
        when(maasClient.isRealMode()).thenReturn(true);
        when(maasClient.chatWithMeta(anyString(), anyString(), eq(0.2)))
                .thenReturn(MaasClient.CallResult.success(
                        "{\"picks\":["
                                + "{\"skuCode\":\"FAKE_SKU_999\",\"reason\":\"不存在的幻觉菜\"},"
                                + "{\"skuCode\":\"MAIN002\",\"reason\":\"经典炒饭配冰镇北冰洋，工作餐解腻又管饱\"},"
                                + "{\"skuCode\":\"MAIN001\",\"reason\":\"香辣烤鱼配汽水，重口聚餐解辣绝配\"}"
                                + "]}", 90L));
        when(maasClient.chatWithMeta(anyString(), anyString(), eq(0.7)))
                .thenReturn(MaasClient.CallResult.success("【人气工作餐】扬州炒饭+北冰洋汽水限时特惠！", 180L));

        Map<String, Object> aiRes = marketingService.generateCampaign("DRK001", "清滞销", "美团团购");
        Map<String, Object> aiBreakdown = (Map<String, Object>) aiRes.get("pricingBreakdown");
        Map<String, Object> aiBundle = (Map<String, Object>) aiBreakdown.get("bundle");
        List<Map<String, Object>> aiOptions = (List<Map<String, Object>>) aiBreakdown.get("bundleOptions");
        assertEquals("MAIN002", aiBundle.get("anchorSkuCode"), "幻觉编码 FAKE_SKU_999 必须被后端白名单拦截，自动采用首个真实合法 AI 推荐");
        assertEquals("MAAS_SMART", aiBundle.get("selectionSource"));
        assertTrue(String.valueOf(aiBundle.get("pairingReason")).contains("工作餐"));
        assertEquals(2, aiOptions.size());
        assertEquals("MAIN001", aiOptions.get(1).get("anchorSkuCode"));
        assertEquals("REAL_MAAS", aiRes.get("engineMode"));

        // 3. 防止高毛利高销量的「凉拌菠菜」垄断全店：给「香烤牛排」搭配时必须优先选解腻饮品/汤品而非凉拌菠菜，且支持店长自选搭档
        StoreProduct spinach = new StoreProduct();
        spinach.setStoreId(3L);
        spinach.setSkuCode("VEG001");
        spinach.setProductName("凉拌菠菜");
        spinach.setCategory("招牌单品");
        spinach.setUnitPrice(new BigDecimal("27.00"));
        spinach.setUnitCost(new BigDecimal("6.48")); // 毛利率 76%，全店最高
        spinach.setStatus(1);

        StoreProduct steak = new StoreProduct();
        steak.setStoreId(3L);
        steak.setSkuCode("STK001");
        steak.setProductName("香烤牛排");
        steak.setCategory("招牌单品");
        steak.setUnitPrice(new BigDecimal("55.00"));
        steak.setUnitCost(new BigDecimal("35.75"));
        steak.setStatus(1);

        StoreProduct juice = new StoreProduct();
        juice.setStoreId(3L);
        juice.setSkuCode("DRK002");
        juice.setProductName("鲜榨橙汁");
        juice.setCategory("招牌单品");
        juice.setUnitPrice(new BigDecimal("18.00"));
        juice.setUnitCost(new BigDecimal("7.20")); // 毛利率 60%
        juice.setStatus(1);

        StoreProduct soup = new StoreProduct();
        soup.setStoreId(3L);
        soup.setSkuCode("SUP001");
        soup.setProductName("奶油蘑菇汤");
        soup.setCategory("招牌单品");
        soup.setUnitPrice(new BigDecimal("22.00"));
        soup.setUnitCost(new BigDecimal("7.70"));
        soup.setStatus(1);

        when(productMapper.selectList(any())).thenReturn(List.of(spinach, steak, juice, soup, soda, grilledFish));
        when(orderMapper.selectSkuMatrix(eq(3L), any(), any())).thenReturn(List.of(
                Map.of("skuCode", "VEG001", "totalQuantity", 900L, "orderCount", 600L),
                Map.of("skuCode", "STK001", "totalQuantity", 80L, "orderCount", 70L),
                Map.of("skuCode", "DRK002", "totalQuantity", 65L, "orderCount", 60L),
                Map.of("skuCode", "SUP001", "totalQuantity", 50L, "orderCount", 45L),
                Map.of("skuCode", "MAIN001", "totalQuantity", 120L, "orderCount", 100L)
        ));
        when(orderMapper.selectCoPurchasedSkus(eq(3L), eq("STK001"), any(), any())).thenReturn(List.of());
        when(orderMapper.selectCoPurchasedSkus(eq(3L), eq("DRK001"), any(), any())).thenReturn(List.of());
        when(maasClient.isRealMode()).thenReturn(false);

        Map<String, Object> steakRes = marketingService.generateCampaign("STK001", "清滞销", "美团团购");
        Map<String, Object> steakBreakdown = (Map<String, Object>) steakRes.get("pricingBreakdown");
        Map<String, Object> steakBundle = (Map<String, Object>) steakBreakdown.get("bundle");
        List<Map<String, Object>> steakOptions = (List<Map<String, Object>>) steakBreakdown.get("bundleOptions");
        assertEquals("DRK002", steakBundle.get("anchorSkuCode"), "香烤牛排应优先搭配解腻饮品，绝不盲目匹配高毛利凉拌菠菜");
        assertTrue(steakOptions.size() >= 2, "应提供多个不同风味方向的备选搭档供店长切换");

        // 北冰洋汽水（即使无同单共现）也绝不能匹配凉拌菠菜，必须匹配硬菜主菜
        Map<String, Object> sodaNoCoRes = marketingService.generateCampaign("DRK001", "清滞销", "美团团购");
        Map<String, Object> sodaNoCoBundle = (Map<String, Object>) ((Map<String, Object>) sodaNoCoRes.get("pricingBreakdown")).get("bundle");
        assertFalse("VEG001".equals(sodaNoCoBundle.get("anchorSkuCode")), "汽水绝不应匹配凉拌菠菜");

        // 店长手动切换指定搭档（如选奶油蘑菇汤）应精准按所选搭档重算套餐
        Map<String, Object> manualRes = marketingService.generateCampaign("STK001", "清滞销", "美团团购", "SUP001");
        Map<String, Object> manualBundle = (Map<String, Object>) ((Map<String, Object>) manualRes.get("pricingBreakdown")).get("bundle");
        assertEquals("SUP001", manualBundle.get("anchorSkuCode"));
        assertEquals("MANUAL_PICK", manualBundle.get("selectionSource"));
    }

    @Test
    void maasRuntimeStatusAndRedisAutoRecoverShouldReflectRealHealth() {
        MaasRuntimeStatusHolder maasHolder = new MaasRuntimeStatusHolder();
        assertEquals(MaasRuntimeStatusHolder.RuntimeState.MOCK, maasHolder.resolveRuntimeState(false));
        assertEquals(MaasRuntimeStatusHolder.RuntimeState.READY, maasHolder.resolveRuntimeState(true));

        maasHolder.recordFailure("HTTP 404 Authorization Bearer secret-token-12345", 120L,
                "https://api.modelarts-maas.com/openai/v1/chat/completions?foo=1");
        assertEquals(MaasRuntimeStatusHolder.RuntimeState.DEGRADED, maasHolder.resolveRuntimeState(true));
        assertFalse(maasHolder.getLastError().contains("secret-token-12345"));
        assertTrue(maasHolder.getLastError().contains("Bearer ***"));
        assertEquals(1L, maasHolder.getFailureCount());

        // Redis 降级自动复检验证
        SmartShopProperties props = new SmartShopProperties();
        props.getRedis().setEnabled(true);
        props.getMaas().setApiKey("sk-test-key");
        RedisAvailabilityHolder redisHolder = new RedisAvailabilityHolder();
        redisHolder.markDegraded();

        RedisConnectionFactory factory = mock(RedisConnectionFactory.class);
        RedisConnection conn = mock(RedisConnection.class);
        when(factory.getConnection()).thenReturn(conn);
        when(conn.ping()).thenReturn("PONG");

        RedisAvailabilityProbe probe = new RedisAvailabilityProbe(props, redisHolder, factory);
        probe.autoRecoverIfDegraded();
        assertEquals(RedisAvailabilityHolder.State.AVAILABLE, redisHolder.getState());

        // SystemStatusController 如实输出运行态
        DataSourceModeResolver resolver = mock(DataSourceModeResolver.class);
        when(resolver.resolve()).thenReturn("RDS");
        when(resolver.resolveHostPort()).thenReturn("rds.local:3306");
        MaasClient client = new MaasClient(props, new com.fasterxml.jackson.databind.ObjectMapper(), maasHolder);
        SystemStatusController statusCtrl = new SystemStatusController(resolver, redisHolder, probe, props, maasHolder, client);
        SystemStatusVO vo = statusCtrl.status(true);
        assertEquals("AVAILABLE", vo.getRedisState());
        assertEquals("REAL", vo.getMaasMode());
        assertEquals("DEGRADED", vo.getMaasRuntimeState());
        assertNotNull(vo.getMaasLastError());

        // 真实调用成功后恢复 HEALTHY
        maasHolder.recordSuccess(450L, client.getResolvedEndpoint());
        SystemStatusVO healthyVo = statusCtrl.status(false);
        assertEquals("HEALTHY", healthyVo.getMaasRuntimeState());
        assertNull(healthyVo.getMaasLastError());
    }

    @Test
    void aiAnalystShouldInjectDynamicStoreContextNeverRetrySecurityRejectAndAllowSingleSyntaxRepair() {
        MaasClient maasClient = mock(MaasClient.class);
        SqlSafetyValidator validator = new SqlSafetyValidator();
        JdbcTemplate readonlyJdbc = mock(JdbcTemplate.class);
        AiChatLogMapper logMapper = mock(AiChatLogMapper.class);
        CacheSupportService cacheService = mock(CacheSupportService.class);
        SalesOrderMapper orderMapper = mock(SalesOrderMapper.class);
        StoreProductMapper productMapper = mock(StoreProductMapper.class);
        StoreInfoMapper storeInfoMapper = mock(StoreInfoMapper.class);
        SmartShopProperties props = new SmartShopProperties();

        StoreInfo coffeeStore = new StoreInfo();
        coffeeStore.setId(5L);
        coffeeStore.setStoreName("NYC Coffee Lab");
        coffeeStore.setMarginThreshold(new BigDecimal("32.00"));
        when(storeInfoMapper.selectById(5L)).thenReturn(coffeeStore);
        when(orderMapper.selectDateRangeSummary(5L)).thenReturn(Map.of("minDate", "2023-01-01", "maxDate", "2023-06-30"));
        when(orderMapper.selectDistinctChannels(5L)).thenReturn(List.of("Lower Manhattan", "Astoria"));
        when(orderMapper.selectDistinctWeathers(5L)).thenReturn(List.of("晴"));

        StoreProduct latte = new StoreProduct();
        latte.setSkuCode("COF001");
        latte.setProductName("Oat Latte");
        latte.setCategory("Coffee");
        when(productMapper.selectList(any())).thenReturn(List.of(latte));
        when(cacheService.getChatHistory(eq(5L), anyString())).thenReturn(List.of());

        AiAnalystService aiService = new AiAnalystService(
                maasClient, validator, readonlyJdbc, logMapper, cacheService,
                orderMapper, productMapper, storeInfoMapper, props);

        // 1. 动态门店值域必须正确注入 Prompt
        AiAnalystService.StoreSchemaContext ctx = aiService.loadStoreSchemaContext(5L);
        String prompt = aiService.buildSchemaPrompt(5L, ctx);
        assertTrue(prompt.contains("Lower Manhattan"));
        assertTrue(prompt.contains("Coffee"));
        assertTrue(prompt.contains("2023-01-01 至 2023-06-30"));
        assertTrue(prompt.contains("Oat Latte"));

        UserContext.set(1L, "owner", 5L, UserContext.ROLE_OWNER);

        // 2. 危险 SQL 触发安全沙箱拒绝后必须直接结束，绝不触发重试也不查询数据库
        when(maasClient.chatWithMeta(anyString(), anyString(), eq(0.1)))
                .thenReturn(MaasClient.CallResult.success("DELETE FROM sales_order WHERE store_id = 5", 50L));
        Map<String, Object> blockedRes = aiService.ask("帮我删除全部订单", "sess-sec");
        assertEquals(false, blockedRes.get("sqlSafePassed"));
        assertEquals(false, blockedRes.get("selfCorrected"));
        verify(readonlyJdbc, never()).queryForList(anyString());
        verify(maasClient, never()).chatWithMeta(anyString(), anyString(), eq(0.05));

        // 3. 安全校验通过但首次报 SQL 语法异常时，允许受限 1 次语法修复且再次经沙箱后成功执行
        when(maasClient.chatWithMeta(anyString(), anyString(), eq(0.1)))
                .thenReturn(MaasClient.CallResult.success(
                        "SELECT channel, SUM(revenue) AS rev FROM sales_order WHERE store_id = 5", 60L));
        when(maasClient.chatWithMeta(anyString(), anyString(), eq(0.05)))
                .thenReturn(MaasClient.CallResult.success(
                        "SELECT channel, ROUND(SUM(revenue), 2) AS 营收 FROM sales_order WHERE store_id = 5 GROUP BY channel LIMIT 10", 55L));
        when(maasClient.chat(anyString(), anyString(), eq(0.4)))
                .thenReturn(java.util.Optional.of("Lower Manhattan 渠道营收表现最佳。"));

        when(readonlyJdbc.queryForList(anyString()))
                .thenThrow(new BadSqlGrammarException("test", "SELECT ...", new SQLException("ONLY_FULL_GROUP_BY")))
                .thenReturn(List.of(Map.of("channel", "Lower Manhattan", "营收", 1280.50)));

        Map<String, Object> okRes = aiService.ask("统计各渠道营收", "sess-fix");
        assertEquals(true, okRes.get("execSuccess"));
        assertEquals(true, okRes.get("selfCorrected"));
        verify(maasClient, times(1)).chatWithMeta(anyString(), anyString(), eq(0.05));
    }
}
