package com.smartshop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartshop.ai.MaasClient;
import com.smartshop.auth.UserContext;
import com.smartshop.entity.RestockPlan;
import com.smartshop.entity.StoreInfo;
import com.smartshop.entity.StoreProduct;
import com.smartshop.mapper.RestockPlanMapper;
import com.smartshop.mapper.SalesOrderMapper;
import com.smartshop.mapper.StoreInfoMapper;
import com.smartshop.mapper.StoreProductMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 模块 3：多因子智能备货建议与多起点滚动回测服务（多门店隔离 + 单次 MaaS 采购简报增强版）。
 *
 * <p>核心统计口径：
 * 1. 零销量营业日口径：窗口内凡是门店产生过任意订单的日期均计入营业日分母，某 SKU 当日未售出按 0 份计入日均；
 * 2. 周末/工作日周期系数：按历史营业日总销量 / 营业天数计算真实加权日均比值（含收缩平滑），杜绝按天气分组日均误相加；
 * 3. 天气样本质量校验：仅当历史数据存在多天气样本且样本量充足时启用数据驱动天气系数，否则透明回退至保守先验并提示；
 * 4. 多起点滚动回测：在历史营业日上滚动选取多个预测起点，仅用起点之前数据预测当日销量，输出真实 MAE/WMAPE 及
 *    基于历史成交销量的模拟过量/缺口对比，绝不使用人造下限保底；
 * 5. 华为云 MaaS 混合增强：全部备货份数与成本 100% 由统计模型精确算出后，单次轻量调用大模型生成「明日采购执行简报」
 *    及重点变动 Top 10 商品的品类化采购建议，彻底告别千篇一律的公式模板话。</p>
 */
@Slf4j
@Service
public class RestockService {

    /** 滚动回测最少需要的历史训练营业天数。 */
    private static final int MIN_HISTORY_DAYS_FOR_BACKTEST = 7;
    /** 滚动回测最多评估的连续预测起点数（营业日）。 */
    private static final int MAX_BACKTEST_ORIGINS = 7;
    /** 启用历史天气弹性系数所需的目标天气最少营业天数。 */
    private static final int MIN_TARGET_WEATHER_DAYS = 2;
    /** 启用历史天气弹性系数所需的非目标天气最少营业天数。 */
    private static final int MIN_OTHER_WEATHER_DAYS = 3;
    /** 单次 MaaS 请求重点增强的变动 SKU 数量上限。 */
    private static final int MAX_AI_ENHANCED_SKUS = 10;
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

    private final StoreProductMapper storeProductMapper;
    private final SalesOrderMapper salesOrderMapper;
    private final RestockPlanMapper restockPlanMapper;
    private final StoreInfoMapper storeInfoMapper;
    private final MaasClient maasClient;

    @Autowired
    public RestockService(
            StoreProductMapper storeProductMapper,
            SalesOrderMapper salesOrderMapper,
            RestockPlanMapper restockPlanMapper,
            StoreInfoMapper storeInfoMapper,
            MaasClient maasClient) {
        this.storeProductMapper = storeProductMapper;
        this.salesOrderMapper = salesOrderMapper;
        this.restockPlanMapper = restockPlanMapper;
        this.storeInfoMapper = storeInfoMapper;
        this.maasClient = maasClient;
    }

    /** 兼容既有单元测试的三参构造器。 */
    public RestockService(
            StoreProductMapper storeProductMapper,
            SalesOrderMapper salesOrderMapper,
            RestockPlanMapper restockPlanMapper) {
        this(storeProductMapper, salesOrderMapper, restockPlanMapper, null, null);
    }

    /**
     * 为当前门店生成指定日期的智能备货清单，持久化到 restock_plan 表，并附带真实多起点滚动回测结果。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> generatePlan(LocalDate planDate, String weatherFactor, Boolean isHoliday) {
        Long storeId = UserContext.getStoreId();
        LocalDate targetDate = planDate != null ? planDate : LocalDate.now().plusDays(1);
        String weather = (weatherFactor == null || weatherFactor.isBlank()) ? "晴" : weatherFactor.trim();
        DayOfWeek dow = targetDate.getDayOfWeek();
        boolean holidayFlag = isHoliday != null
                ? isHoliday
                : (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY);

        LocalDate maxDate = salesOrderMapper.selectMaxSaleDate(storeId);
        if (maxDate == null) {
            maxDate = LocalDate.now();
        }
        LocalDate start30 = maxDate.minusDays(29L);

        List<StoreProduct> products = storeProductMapper.selectList(
                new LambdaQueryWrapper<StoreProduct>()
                        .eq(StoreProduct::getStoreId, storeId)
                        .eq(StoreProduct::getStatus, 1)
                        .orderByAsc(StoreProduct::getSkuCode));

        List<BusinessDay> businessDays = loadBusinessDays(storeId, start30, maxDate);
        Map<LocalDate, Map<String, Long>> dailySkuSales = loadDailySkuSales(storeId, start30, maxDate);

        // 评估全窗口天气样本质量，避免全表默认「晴」时误称数据学习到了天气系数
        WeatherSampleProfile weatherProfile = evaluateWeatherSamples(businessDays, weather);

        // 仅清除当前门店同日期旧计划
        restockPlanMapper.delete(new LambdaQueryWrapper<RestockPlan>()
                .eq(RestockPlan::getStoreId, storeId)
                .eq(RestockPlan::getPlanDate, targetDate));

        List<Map<String, Object>> items = new ArrayList<>();
        int totalBaseline = 0;
        int totalRecommended = 0;
        BigDecimal totalEstimatedCost = BigDecimal.ZERO;
        BigDecimal totalBaselineCost = BigDecimal.ZERO;

        for (StoreProduct product : products) {
            SkuForecast forecast = forecastSku(product, businessDays, dailySkuSales, weather, holidayFlag, weatherProfile);

            BigDecimal unitCost = product.getUnitCost() == null ? BigDecimal.ZERO : product.getUnitCost();
            BigDecimal estCost = unitCost.multiply(BigDecimal.valueOf(forecast.recommendedQty)).setScale(2, RoundingMode.HALF_UP);
            BigDecimal baseCost = unitCost.multiply(BigDecimal.valueOf(forecast.baselineQty)).setScale(2, RoundingMode.HALF_UP);

            totalBaseline += forecast.baselineQty;
            totalRecommended += forecast.recommendedQty;
            totalEstimatedCost = totalEstimatedCost.add(estCost);
            totalBaselineCost = totalBaselineCost.add(baseCost);

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("skuCode", product.getSkuCode());
            item.put("productName", product.getProductName());
            item.put("category", product.getCategory());
            item.put("unitCost", unitCost);
            item.put("shelfLifeDays", product.getShelfLifeDays());
            item.put("avg7Qty", round1(forecast.avg7));
            item.put("avg30Qty", round1(forecast.avg30));
            item.put("predictedDemand", round1(forecast.predictedDemand));
            item.put("baselineQty", forecast.baselineQty);
            item.put("recommendedQty", forecast.recommendedQty);
            item.put("diffQty", forecast.recommendedQty - forecast.baselineQty);
            item.put("estimatedCost", estCost);
            item.put("reason", forecast.reason);
            item.put("aiEnhanced", false);
            items.add(item);
        }

        // 单次轻量调用华为云 MaaS 生成「明日采购执行简报」+ 重点变动 Top 10 商品定制建议（不改动任何预测份数与成本）
        Map<String, Object> aiBrief = enrichWithMaasBriefAndReasons(
                storeId, targetDate, weather, holidayFlag,
                totalBaseline, totalRecommended, totalBaselineCost, totalEstimatedCost, items);

        // 统一持久化至 restock_plan 表（包含大模型润色后的重点 SKU 原因）
        for (Map<String, Object> item : items) {
            RestockPlan plan = new RestockPlan();
            plan.setStoreId(storeId);
            plan.setPlanDate(targetDate);
            plan.setWeatherFactor(weather);
            plan.setIsHoliday(holidayFlag ? 1 : 0);
            plan.setSkuCode(String.valueOf(item.get("skuCode")));
            plan.setProductName(String.valueOf(item.get("productName")));
            plan.setBaselineQty(((Number) item.get("baselineQty")).intValue());
            plan.setRecommendedQty(((Number) item.get("recommendedQty")).intValue());
            plan.setReason(String.valueOf(item.get("reason")));
            restockPlanMapper.insert(plan);
            item.put("id", plan.getId());
        }

        // 执行严格无数据泄漏的多起点滚动回测（与真实成交销量对照）
        Map<String, Object> backtest = runRollingOriginBacktest(products, businessDays, dailySkuSales);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("planDate", targetDate.toString());
        summary.put("weatherFactor", weather);
        summary.put("isHoliday", holidayFlag);
        summary.put("historyBusinessDays", businessDays.size());
        summary.put("zeroSalesDayPolicy", "含零销量营业日：门店有营业流水的日期均计入分母，单品当日未售出按 0 份计");
        summary.put("weatherSampleMode", weatherProfile.mode);
        summary.put("weatherSampleNote", weatherProfile.note);
        summary.put("totalBaselineQty", totalBaseline);
        summary.put("totalRecommendedQty", totalRecommended);
        summary.put("totalBaselineCost", totalBaselineCost.setScale(2, RoundingMode.HALF_UP));
        summary.put("totalEstimatedCost", totalEstimatedCost.setScale(2, RoundingMode.HALF_UP));

        // 兼容指标直接来源于真实多起点滚动回测（无任何人为保底或硬编码下限）
        boolean btAvailable = Boolean.TRUE.equals(backtest.get("available"));
        summary.put("backtestAvailable", btAvailable);
        summary.put("baselineWasteRatePct", btAvailable ? backtest.get("baselineSimOverstockRatePct") : null);
        summary.put("aiWasteRatePct", btAvailable ? backtest.get("aiSimOverstockRatePct") : null);
        summary.put("wasteReductionPct", btAvailable ? backtest.get("simOverstockReductionPct") : null);
        summary.put("estimatedDailySavingYuan", btAvailable ? backtest.get("simDailySavingYuan") : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
        summary.put("baselineWmapePct", btAvailable ? backtest.get("baselineWmapePct") : null);
        summary.put("aiWmapePct", btAvailable ? backtest.get("aiWmapePct") : null);
        summary.put("aiSimFillRatePct", btAvailable ? backtest.get("aiSimFillRatePct") : null);
        summary.put("baselineSimFillRatePct", btAvailable ? backtest.get("baselineSimFillRatePct") : null);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("aiBrief", aiBrief);
        result.put("backtest", backtest);
        result.put("items", items);
        return result;
    }

    /**
     * 查询当前门店最近的智能备货计划历史记录。
     */
    public List<RestockPlan> listRecentPlans() {
        Long storeId = UserContext.getStoreId();
        return restockPlanMapper.selectList(
                new LambdaQueryWrapper<RestockPlan>()
                        .eq(RestockPlan::getStoreId, storeId)
                        .orderByDesc(RestockPlan::getId)
                        .last("LIMIT 30")
        );
    }

    /**
     * 多起点滚动回测（Rolling-Origin Backtest）：
     * 依次取最后最多 7 个营业日作为预测目标日，每个起点严格只使用目标日之前的历史数据，
     * 对照当日真实成交销量计算销量预测 MAE/WMAPE 及模拟备货过量/缺口指标。
     */
    Map<String, Object> runRollingOriginBacktest(
            List<StoreProduct> products,
            List<BusinessDay> businessDays,
            Map<LocalDate, Map<String, Long>> dailySkuSales) {

        Map<String, Object> bt = new LinkedHashMap<>();
        bt.put("methodologyNote", "多起点滚动回测：逐日仅使用预测日之前的历史营业日数据预测当日销量，并与当日实际成交销量对照；"
                + "模拟过量率与缺口率以实际成交销量近似需求（不含真实库存盘点与未记录缺货损失），仅供参考。");

        if (products.isEmpty() || businessDays.size() <= MIN_HISTORY_DAYS_FOR_BACKTEST) {
            bt.put("available", false);
            bt.put("originDays", 0);
            bt.put("reason", "当前门店有效营业日不足 " + (MIN_HISTORY_DAYS_FOR_BACKTEST + 1) + " 天（现有 "
                    + businessDays.size() + " 天），暂无法执行多起点滚动回测。");
            bt.put("dailySeries", List.of());
            return bt;
        }

        int originCount = Math.min(MAX_BACKTEST_ORIGINS, businessDays.size() - MIN_HISTORY_DAYS_FOR_BACKTEST);
        int startIdx = businessDays.size() - originCount;

        double totalActualQty = 0.0;
        double baselineAbsErr = 0.0;
        double aiAbsErr = 0.0;
        int samplePairs = 0;

        BigDecimal baselineTotalPrepCost = BigDecimal.ZERO;
        BigDecimal aiTotalPrepCost = BigDecimal.ZERO;
        BigDecimal baselineSimOverstockCost = BigDecimal.ZERO;
        BigDecimal aiSimOverstockCost = BigDecimal.ZERO;
        double baselineFulfilledQty = 0.0;
        double aiFulfilledQty = 0.0;
        long baselineOverstockQty = 0L;
        long aiOverstockQty = 0L;
        long baselineShortageQty = 0L;
        long aiShortageQty = 0L;

        List<Map<String, Object>> dailySeries = new ArrayList<>(originCount);

        for (int idx = startIdx; idx < businessDays.size(); idx++) {
            BusinessDay targetDay = businessDays.get(idx);
            // 严格切分：仅保留目标日之前的历史营业日，杜绝未来数据泄漏
            List<BusinessDay> historySlice = businessDays.subList(0, idx);
            WeatherSampleProfile sliceWeatherProfile = evaluateWeatherSamples(historySlice, targetDay.weather);
            Map<String, Long> actualMap = dailySkuSales.getOrDefault(targetDay.date, Map.of());

            long dayActualTotal = 0L;
            double dayBaselinePredTotal = 0.0;
            double dayAiPredTotal = 0.0;
            long dayBaselinePrepTotal = 0L;
            long dayAiPrepTotal = 0L;

            for (StoreProduct product : products) {
                SkuForecast f = forecastSku(
                        product, historySlice, dailySkuSales, targetDay.weather, targetDay.isWeekend, sliceWeatherProfile);
                long actual = actualMap.getOrDefault(product.getSkuCode(), 0L);
                BigDecimal unitCost = product.getUnitCost() == null ? BigDecimal.ZERO : product.getUnitCost();

                totalActualQty += actual;
                baselineAbsErr += Math.abs(f.baselineDemand - actual);
                aiAbsErr += Math.abs(f.predictedDemand - actual);
                samplePairs++;

                long baseOver = Math.max(0L, f.baselineQty - actual);
                long aiOver = Math.max(0L, f.recommendedQty - actual);
                long baseShort = Math.max(0L, actual - f.baselineQty);
                long aiShort = Math.max(0L, actual - f.recommendedQty);

                baselineOverstockQty += baseOver;
                aiOverstockQty += aiOver;
                baselineShortageQty += baseShort;
                aiShortageQty += aiShort;
                baselineFulfilledQty += Math.min(f.baselineQty, actual);
                aiFulfilledQty += Math.min(f.recommendedQty, actual);

                baselineTotalPrepCost = baselineTotalPrepCost.add(unitCost.multiply(BigDecimal.valueOf(f.baselineQty)));
                aiTotalPrepCost = aiTotalPrepCost.add(unitCost.multiply(BigDecimal.valueOf(f.recommendedQty)));
                baselineSimOverstockCost = baselineSimOverstockCost.add(unitCost.multiply(BigDecimal.valueOf(baseOver)));
                aiSimOverstockCost = aiSimOverstockCost.add(unitCost.multiply(BigDecimal.valueOf(aiOver)));

                dayActualTotal += actual;
                dayBaselinePredTotal += f.baselineDemand;
                dayAiPredTotal += f.predictedDemand;
                dayBaselinePrepTotal += f.baselineQty;
                dayAiPrepTotal += f.recommendedQty;
            }

            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", targetDay.date.toString());
            point.put("weather", targetDay.weather);
            point.put("isWeekend", targetDay.isWeekend);
            point.put("actualQty", dayActualTotal);
            point.put("baselinePredictedQty", round1(dayBaselinePredTotal));
            point.put("aiPredictedQty", round1(dayAiPredTotal));
            point.put("baselinePrepQty", dayBaselinePrepTotal);
            point.put("aiPrepQty", dayAiPrepTotal);
            dailySeries.add(point);
        }

        double baselineMae = samplePairs > 0 ? round2(baselineAbsErr / samplePairs) : 0.0;
        double aiMae = samplePairs > 0 ? round2(aiAbsErr / samplePairs) : 0.0;
        double baselineWmapePct = totalActualQty > 0 ? round2(baselineAbsErr / totalActualQty * 100.0) : 0.0;
        double aiWmapePct = totalActualQty > 0 ? round2(aiAbsErr / totalActualQty * 100.0) : 0.0;
        double wmapeDeltaPct = round2(baselineWmapePct - aiWmapePct);

        double baselineSimOverstockRatePct = baselineTotalPrepCost.compareTo(BigDecimal.ZERO) > 0
                ? round2(baselineSimOverstockCost.doubleValue() / baselineTotalPrepCost.doubleValue() * 100.0)
                : 0.0;
        double aiSimOverstockRatePct = aiTotalPrepCost.compareTo(BigDecimal.ZERO) > 0
                ? round2(aiSimOverstockCost.doubleValue() / aiTotalPrepCost.doubleValue() * 100.0)
                : 0.0;
        double simOverstockReductionPct = baselineSimOverstockRatePct > 0
                ? round2((baselineSimOverstockRatePct - aiSimOverstockRatePct) / baselineSimOverstockRatePct * 100.0)
                : 0.0;

        double baselineSimFillRatePct = totalActualQty > 0 ? round2(baselineFulfilledQty / totalActualQty * 100.0) : 100.0;
        double aiSimFillRatePct = totalActualQty > 0 ? round2(aiFulfilledQty / totalActualQty * 100.0) : 100.0;

        BigDecimal simDailySavingYuan = baselineSimOverstockCost
                .subtract(aiSimOverstockCost)
                .divide(BigDecimal.valueOf(originCount), 2, RoundingMode.HALF_UP);

        bt.put("available", true);
        bt.put("originDays", originCount);
        bt.put("startDate", businessDays.get(startIdx).date.toString());
        bt.put("endDate", businessDays.get(businessDays.size() - 1).date.toString());
        bt.put("totalActualQty", Math.round(totalActualQty));
        bt.put("baselineMae", baselineMae);
        bt.put("aiMae", aiMae);
        bt.put("baselineWmapePct", baselineWmapePct);
        bt.put("aiWmapePct", aiWmapePct);
        bt.put("wmapeDeltaPct", wmapeDeltaPct);
        bt.put("baselineSimOverstockRatePct", baselineSimOverstockRatePct);
        bt.put("aiSimOverstockRatePct", aiSimOverstockRatePct);
        bt.put("simOverstockReductionPct", simOverstockReductionPct);
        bt.put("baselineSimFillRatePct", baselineSimFillRatePct);
        bt.put("aiSimFillRatePct", aiSimFillRatePct);
        bt.put("baselineOverstockQty", baselineOverstockQty);
        bt.put("aiOverstockQty", aiOverstockQty);
        bt.put("baselineShortageQty", baselineShortageQty);
        bt.put("aiShortageQty", aiShortageQty);
        bt.put("simDailySavingYuan", simDailySavingYuan);
        bt.put("dailySeries", dailySeries);
        return bt;
    }

    /**
     * 单 SKU 销量预测与备货建议核心纯函数（在线预测与滚动回测完全共用）。
     */
    SkuForecast forecastSku(
            StoreProduct product,
            List<BusinessDay> historyDays,
            Map<LocalDate, Map<String, Long>> dailySkuSales,
            String targetWeather,
            boolean targetIsHoliday,
            WeatherSampleProfile weatherProfile) {

        String sku = product.getSkuCode();
        if (historyDays.isEmpty()) {
            return new SkuForecast(0.0, 0.0, 0.0, 0.0, 0, 0,
                    "当前门店暂无历史营业流水，建议导入账单或填充示例数据后再生成备货单。");
        }

        int totalDays = historyDays.size();
        LocalDate latestHistDate = historyDays.get(totalDays - 1).date;
        LocalDate recent7Cutoff = latestHistDate.minusDays(6L);

        long totalQtyAll = 0L;
        long totalQtyRecent7 = 0L;
        int recent7BizDays = 0;

        long weekendQty = 0L;
        int weekendBizDays = 0;
        long weekdayQty = 0L;
        int weekdayBizDays = 0;

        long storeWeekendQty = 0L;
        long storeWeekdayQty = 0L;

        long targetWeatherQty = 0L;
        int targetWeatherDays = 0;
        long otherWeatherQty = 0L;
        int otherWeatherDays = 0;

        for (BusinessDay day : historyDays) {
            Map<String, Long> dayMap = dailySkuSales.getOrDefault(day.date, Map.of());
            long qty = dayMap.getOrDefault(sku, 0L);
            long storeDayTotal = 0L;
            for (Long v : dayMap.values()) {
                storeDayTotal += v;
            }

            totalQtyAll += qty;
            if (!day.date.isBefore(recent7Cutoff)) {
                totalQtyRecent7 += qty;
                recent7BizDays++;
            }

            if (day.isWeekend) {
                weekendQty += qty;
                weekendBizDays++;
                storeWeekendQty += storeDayTotal;
            } else {
                weekdayQty += qty;
                weekdayBizDays++;
                storeWeekdayQty += storeDayTotal;
            }

            if (targetWeather.equals(day.weather)) {
                targetWeatherQty += qty;
                targetWeatherDays++;
            } else {
                otherWeatherQty += qty;
                otherWeatherDays++;
            }
        }

        // 严格按含零销量营业日计算日均销量
        double avgAll = totalQtyAll * 1.0 / totalDays;
        double avg7 = recent7BizDays > 0 ? totalQtyRecent7 * 1.0 / recent7BizDays : avgAll;

        // 传统固定经验基线：基于窗口整体营业日均销量（加 15% 经验冗余）
        double baselineDemand = avgAll;
        int baselineQty = baselineDemand <= 0.05 ? 0 : Math.max(1, (int) Math.ceil(baselineDemand * 1.15));

        // 趋势基线：近 7 天权重 65% + 全窗口权重 35%
        double trendBase = avg7 * 0.65 + avgAll * 0.35;

        // 1. 星期周期系数（基于总销量 / 营业天数真实加权比值，严禁不同天气组日均相加）
        double cycleFactor = resolveCycleFactor(
                targetIsHoliday,
                weekendQty, weekendBizDays,
                weekdayQty, weekdayBizDays,
                storeWeekendQty, storeWeekdayQty
        );

        // 2. 天气修正系数（仅当历史具备多天气方差与足够样本时启用数据驱动估计，否则使用保守先验）
        double weatherCoeff;
        String weatherSourceDesc;
        if (weatherProfile.dataDriven && targetWeatherDays >= MIN_TARGET_WEATHER_DAYS && otherWeatherDays >= MIN_OTHER_WEATHER_DAYS) {
            double targetWAvg = targetWeatherQty * 1.0 / targetWeatherDays;
            double otherWAvg = otherWeatherQty * 1.0 / otherWeatherDays;
            if (otherWAvg > 0.3) {
                double rawRatio = targetWAvg / otherWAvg;
                // 向 1.0 收缩 50% 抑制小样本过拟合，并限制在 [0.82, 1.22]
                double shrunk = 1.0 + (rawRatio - 1.0) * 0.5;
                weatherCoeff = clamp(shrunk, 0.82, 1.22);
                weatherSourceDesc = String.format("历史「%s」样本弹性 ×%.2f", targetWeather, weatherCoeff);
            } else {
                weatherCoeff = resolveConservativeWeatherPrior(targetWeather, product.getCategory());
                weatherSourceDesc = String.format("天气「%s」保守先验 ×%.2f", targetWeather, weatherCoeff);
            }
        } else {
            weatherCoeff = resolveConservativeWeatherPrior(targetWeather, product.getCategory());
            weatherSourceDesc = weatherProfile.singleWeatherOnly
                    ? String.format("历史天气样本单一，采用「%s」保守先验 ×%.2f", targetWeather, weatherCoeff)
                    : String.format("天气「%s」保守先验 ×%.2f", targetWeather, weatherCoeff);
        }

        double predictedDemand = Math.max(0.0, trendBase * cycleFactor * weatherCoeff);

        // 3. 保质期安全库存缓冲（短保防报损，中长保防缺货）
        int shelfDays = (product.getShelfLifeDays() == null || product.getShelfLifeDays() < 1) ? 1 : product.getShelfLifeDays();
        double shelfBuffer = shelfDays <= 1 ? 1.04 : (shelfDays <= 3 ? 1.08 : 1.12);
        int recommendedQty = predictedDemand <= 0.15 ? 0 : Math.max(1, (int) Math.round(predictedDemand * shelfBuffer));

        // 4. 生成精炼、去重的单品推荐原因（不再每行重复全店共性的“含零销日/天气样本单一”废话）
        String dayTypeLabel = targetIsHoliday ? "周末" : "工作日";
        int diffQty = recommendedQty - baselineQty;
        StringBuilder reason = new StringBuilder();
        if (totalQtyAll == 0L) {
            reason.append("近 30 天无动销，建议暂不备货（0 份）。");
        } else if (diffQty > 0) {
            reason.append(String.format("近 7 日均销 %.1f 份，%s需求看涨（×%.2f），增备 %d 份防高峰断货。",
                    avg7, dayTypeLabel, cycleFactor, diffQty));
        } else if (avg7 < avgAll * 0.60 && diffQty < 0) {
            reason.append(String.format("近 7 日销量回落至 %.1f 份/天（月均 %.1f 份），减备 %d 份防积压。",
                    avg7, avgAll, Math.abs(diffQty)));
        } else if (diffQty < 0) {
            reason.append(String.format("近 7 日均销 %.1f 份，按保质期 %d 天精简 %d 份减少余料。",
                    avg7, shelfDays, Math.abs(diffQty)));
        } else if (shelfDays <= 2) {
            reason.append(String.format("短保鲜品（保质期 %d 天），近 7 日均销 %.1f 份，维持 %d 份严控报损。",
                    shelfDays, avg7, recommendedQty));
        } else if (shelfDays >= 14) {
            reason.append(String.format("耐储商品（保质期 %d 天），近 7 日均销 %.1f 份，稳健备货 %d 份。",
                    shelfDays, avg7, recommendedQty));
        } else {
            reason.append(String.format("近 7 日均销 %.1f 份，结合%s系数 ×%.2f 维持 %d 份备货。",
                    avg7, dayTypeLabel, cycleFactor, recommendedQty));
        }
        // 仅当天气系数对销量确有明显影响（非 1.00 占位）时，简短补充天气影响
        if (totalQtyAll > 0L && Math.abs(weatherCoeff - 1.0) >= 0.04) {
            reason.append(String.format("受「%s」天气影响 ×%.2f。", targetWeather, weatherCoeff));
        }

        return new SkuForecast(avg7, avgAll, baselineDemand, predictedDemand, baselineQty, recommendedQty, reason.toString());
    }

    /**
     * 单次轻量调用华为云 MaaS，生成「AI 明日采购执行简报」+ 重点变动 Top 10 商品的品类化定制采购建议。
     * 所有备货份数与成本 100% 由统计模型确定，大模型只负责提炼重点与润色品类建议，绝不改数字。
     */
    private Map<String, Object> enrichWithMaasBriefAndReasons(
            Long storeId,
            LocalDate targetDate,
            String weather,
            boolean isHoliday,
            int totalBaseline,
            int totalRecommended,
            BigDecimal totalBaselineCost,
            BigDecimal totalEstimatedCost,
            List<Map<String, Object>> items) {

        List<Map<String, Object>> localHighlights = buildLocalBriefPoints(
                weather, isHoliday, totalBaseline, totalRecommended, totalBaselineCost, totalEstimatedCost, items);

        Map<String, Object> briefResult = new LinkedHashMap<>();
        briefResult.put("engineMode", "LOCAL_RULE");
        briefResult.put("enhancedSkuCount", 0);
        briefResult.put("points", localHighlights);

        if (maasClient == null || !maasClient.isRealMode() || items.isEmpty()) {
            return briefResult;
        }

        // 筛选最值得店长关注的 Top 10 重点单品（按变动幅度降序，其次按建议备货量降序）
        List<Map<String, Object>> focusItems = items.stream()
                .filter(i -> ((Number) i.get("recommendedQty")).intValue() > 0
                        || ((Number) i.get("baselineQty")).intValue() > 0)
                .sorted(Comparator
                        .comparingInt((Map<String, Object> i) -> Math.abs(((Number) i.get("diffQty")).intValue())).reversed()
                        .thenComparing(Comparator.comparingInt((Map<String, Object> i) -> ((Number) i.get("recommendedQty")).intValue()).reversed()))
                .limit(MAX_AI_ENHANCED_SKUS)
                .toList();

        if (focusItems.isEmpty()) {
            return briefResult;
        }

        String storeName = "当前门店";
        String industryType = "餐饮零售";
        if (storeInfoMapper != null) {
            StoreInfo info = storeInfoMapper.selectById(storeId);
            if (info != null) {
                if (StringUtils.hasText(info.getStoreName())) {
                    storeName = info.getStoreName();
                }
                if (StringUtils.hasText(info.getIndustryType())) {
                    industryType = info.getIndustryType();
                }
            }
        }

        try {
            StringBuilder prompt = new StringBuilder();
            prompt.append(String.format("门店：%s（业态：%s），目标备货日：%s（%s，天气：%s）。\n",
                    storeName, industryType, targetDate, isHoliday ? "周末/节假日" : "常规工作日", weather));
            prompt.append(String.format("统计模型已算定全店总量：建议备货 %d 份（老经验 %d 份），预计进货成本 ¥%.2f（老经验 ¥%.2f）。\n",
                    totalRecommended, totalBaseline, totalEstimatedCost.doubleValue(), totalBaselineCost.doubleValue()));
            prompt.append("以下是明天最关键的 Top ").append(focusItems.size()).append(" 款重点商品明细（严禁擅自改动建议份数）：\n");

            Map<String, Map<String, Object>> focusBySku = new LinkedHashMap<>();
            for (Map<String, Object> it : focusItems) {
                String sku = String.valueOf(it.get("skuCode"));
                focusBySku.put(sku.toUpperCase(Locale.ROOT), it);
                prompt.append(String.format("- %s | %s | 品类:%s | 保质期:%s天 | 近7日均销:%s | 老经验:%s份 | AI建议:%s份(调整%+d) | 成本:¥%s\n",
                        sku, it.get("productName"), it.get("category"), it.get("shelfLifeDays"),
                        it.get("avg7Qty"), it.get("baselineQty"), it.get("recommendedQty"),
                        ((Number) it.get("diffQty")).intValue(), it.get("estimatedCost")));
            }
            prompt.append("请用老板一眼看懂的大白话，仅返回紧凑 JSON（禁止 Markdown 代码块与额外说明）：\n");
            prompt.append("{\"brief\":[\"明日采购重点1（45字内，点名具体爆款与份数）\",\"明日控损防浪费重点2（45字内）\",\"结合明日天气与客流日类型的备料提醒3（45字内）\"],"
                    + "\"skuNotes\":{\"SKU编码\":\"结合该商品真实属性、保质期与销量趋势的1句差异化采购建议（26字内，不要千篇一律）\"}}");

            MaasClient.CallResult call = maasClient.chatWithMeta(
                    "你是精通餐饮与实体门店供应链备货的资深店长顾问，擅长用简洁、有区分度的接地气中文给出可落地的次日采购简报。必须严格遵守统计模型给出的份数并返回标准 JSON。",
                    prompt.toString(),
                    0.35
            );
            if (!call.isSuccess() || !StringUtils.hasText(call.getContent())) {
                return briefResult;
            }
            String jsonText = extractFirstJsonObject(call.getContent());
            if (!StringUtils.hasText(jsonText)) {
                return briefResult;
            }
            JsonNode root = JSON_MAPPER.readTree(jsonText);

            List<Map<String, Object>> aiPoints = new ArrayList<>();
            JsonNode briefArr = root.path("brief");
            if (briefArr.isArray()) {
                String[] defaultTags = {"备货重点", "控损提醒", "备料建议"};
                int idx = 0;
                for (JsonNode n : briefArr) {
                    String txt = n.asText("").trim();
                    if (StringUtils.hasText(txt) && aiPoints.size() < 3) {
                        Map<String, Object> pt = new LinkedHashMap<>();
                        pt.put("tag", defaultTags[Math.min(idx, defaultTags.length - 1)]);
                        pt.put("text", txt);
                        aiPoints.add(pt);
                        idx++;
                    }
                }
            }

            int enhancedCount = 0;
            JsonNode notesObj = root.path("skuNotes");
            if (notesObj.isObject()) {
                var fieldIter = notesObj.fields();
                while (fieldIter.hasNext()) {
                    var entry = fieldIter.next();
                    String skuKey = entry.getKey() == null ? "" : entry.getKey().trim().toUpperCase(Locale.ROOT);
                    String noteText = entry.getValue() == null ? "" : entry.getValue().asText("").trim();
                    Map<String, Object> targetItem = focusBySku.get(skuKey);
                    if (targetItem != null && StringUtils.hasText(noteText)) {
                        targetItem.put("reason", noteText);
                        targetItem.put("aiEnhanced", true);
                        enhancedCount++;
                    }
                }
            }

            if (!aiPoints.isEmpty()) {
                briefResult.put("points", aiPoints);
                briefResult.put("engineMode", "REAL_MAAS");
                briefResult.put("enhancedSkuCount", enhancedCount);
            } else if (enhancedCount > 0) {
                briefResult.put("engineMode", "REAL_MAAS");
                briefResult.put("enhancedSkuCount", enhancedCount);
            }
            return briefResult;
        } catch (Exception ex) {
            log.warn("智能备货 MaaS 采购简报生成异常，已回退本地简报: {}", ex.getMessage());
            return briefResult;
        }
    }

    private List<Map<String, Object>> buildLocalBriefPoints(
            String weather,
            boolean isHoliday,
            int totalBaseline,
            int totalRecommended,
            BigDecimal totalBaselineCost,
            BigDecimal totalEstimatedCost,
            List<Map<String, Object>> items) {

        List<Map<String, Object>> points = new ArrayList<>();
        // 1. 主力进货重点
        List<Map<String, Object>> topDemand = items.stream()
                .filter(i -> ((Number) i.get("recommendedQty")).intValue() > 0)
                .sorted(Comparator.comparingInt((Map<String, Object> i) -> ((Number) i.get("recommendedQty")).intValue()).reversed())
                .limit(2)
                .toList();
        String topNames = topDemand.isEmpty()
                ? "暂未检测到有效动销商品"
                : String.join("、", topDemand.stream()
                .map(i -> i.get("productName") + "（" + i.get("recommendedQty") + "份）")
                .toList());
        points.add(Map.of("tag", "备货重点",
                "text", "明日全店建议备货 " + totalRecommended + " 份，主力单品优先保障：" + topNames + "。"));

        // 2. 控损省钱重点
        int diffQty = totalRecommended - totalBaseline;
        BigDecimal costDiff = totalBaselineCost.subtract(totalEstimatedCost).setScale(2, RoundingMode.HALF_UP);
        if (diffQty < 0 && costDiff.compareTo(BigDecimal.ZERO) > 0) {
            points.add(Map.of("tag", "控损提醒",
                    "text", "相比老经验减少 " + Math.abs(diffQty) + " 份冗余备货，预计少压货 ¥" + costDiff + "，重点盯紧近 7 日销量回落单品。"));
        } else if (diffQty > 0) {
            points.add(Map.of("tag", "防断货",
                    "text", "明日需求高于日常均值，已较老经验增备 " + diffQty + " 份，建议提前确认核心原料库存。"));
        } else {
            points.add(Map.of("tag", "周转平衡",
                    "text", "明日备货总量与日常经验基本持平，短保鲜品建议分早午两批备料降低损耗。"));
        }

        // 3. 天气与客流提醒
        points.add(Map.of("tag", "备料建议",
                "text", "明日为" + (isHoliday ? "周末/节假日" : "常规工作日") + "（天气：" + weather + "），高峰时段前 1 小时建议完成主力品半成品预备。"));
        return points;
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
     * 基于真实营业日总销量/营业天数比值计算工作日/周末修正系数（带收缩平滑与全店后备）。
     */
    private double resolveCycleFactor(
            boolean targetIsHoliday,
            long skuWeekendQty, int weekendDays,
            long skuWeekdayQty, int weekdayDays,
            long storeWeekendQty, long storeWeekdayQty) {

        if (weekendDays == 0 || weekdayDays == 0) {
            return targetIsHoliday ? 1.15 : 0.96;
        }

        double overallBizAvg = (skuWeekendQty + skuWeekdayQty) * 1.0 / (weekendDays + weekdayDays);
        if (overallBizAvg > 0.35) {
            double skuWkEndAvg = skuWeekendQty * 1.0 / weekendDays;
            double skuWkDayAvg = skuWeekdayQty * 1.0 / weekdayDays;
            double targetAvg = targetIsHoliday ? skuWkEndAvg : skuWkDayAvg;
            double rawFactor = targetAvg / overallBizAvg;
            // 小样本温和向 1.0 收缩（权重随营业天数平滑递增）
            double weight = Math.min(0.80, (weekendDays + weekdayDays) / 25.0);
            double smoothed = 1.0 + (rawFactor - 1.0) * weight;
            return clamp(smoothed, 0.72, 1.65);
        }

        // 单品销量稀疏时回退到全店整体周末/工作日结构比
        double storeOverallAvg = (storeWeekendQty + storeWeekdayQty) * 1.0 / (weekendDays + weekdayDays);
        if (storeOverallAvg > 0.5) {
            double storeTargetAvg = targetIsHoliday
                    ? (storeWeekendQty * 1.0 / weekendDays)
                    : (storeWeekdayQty * 1.0 / weekdayDays);
            double rawStoreFactor = storeTargetAvg / storeOverallAvg;
            return clamp(1.0 + (rawStoreFactor - 1.0) * 0.65, 0.78, 1.50);
        }
        return targetIsHoliday ? 1.15 : 0.96;
    }

    /**
     * 评估历史营业日天气列的数据质量：
     * 导入异构账单缺失天气列时系统默认填充「晴」，此时严禁误判为数据驱动天气规律。
     */
    private WeatherSampleProfile evaluateWeatherSamples(List<BusinessDay> historyDays, String targetWeather) {
        if (historyDays.isEmpty()) {
            return new WeatherSampleProfile("CONSERVATIVE_PRIOR", false, true,
                    "尚无历史营业日样本，当前采用保守天气先验系数。");
        }
        Set<String> distinctWeathers = new HashSet<>();
        int targetCount = 0;
        int otherCount = 0;
        for (BusinessDay day : historyDays) {
            String w = (day.weather == null || day.weather.isBlank()) ? "晴" : day.weather.trim();
            distinctWeathers.add(w);
            if (targetWeather.equals(w)) {
                targetCount++;
            } else {
                otherCount++;
            }
        }
        if (distinctWeathers.size() <= 1) {
            String only = distinctWeathers.iterator().next();
            return new WeatherSampleProfile(
                    "CONSERVATIVE_PRIOR",
                    false,
                    true,
                    String.format("历史 %d 个营业日天气记录均为「%s」（可能为缺失天气列的默认填充），暂不拟合历史天气弹性，采用保守先验系数。",
                            historyDays.size(), only)
            );
        }
        if (targetCount >= MIN_TARGET_WEATHER_DAYS && otherCount >= MIN_OTHER_WEATHER_DAYS) {
            return new WeatherSampleProfile(
                    "DATA_DRIVEN",
                    true,
                    false,
                    String.format("历史 %d 个营业日包含 %d 种天气（其中「%s」%d 天、其他天气 %d 天），已启用带平滑收缩的历史天气弹性估计。",
                            historyDays.size(), distinctWeathers.size(), targetWeather, targetCount, otherCount)
            );
        }
        return new WeatherSampleProfile(
                "CONSERVATIVE_PRIOR",
                false,
                false,
                String.format("历史「%s」样本仅 %d 天（不足 %d 天阈值），当前采用保守天气先验系数以避免小样本过拟合。",
                        targetWeather, targetCount, MIN_TARGET_WEATHER_DAYS)
        );
    }

    private double resolveConservativeWeatherPrior(String weather, String category) {
        double base = switch (weather) {
            case "雨" -> 0.95;
            case "降温" -> 1.02;
            case "阴" -> 0.99;
            default -> 1.00;
        };
        if (("雨".equals(weather) || "降温".equals(weather))
                && category != null && (category.contains("饮品") || category.contains("茶饮"))) {
            return base * 0.94;
        }
        return base;
    }

    private List<BusinessDay> loadBusinessDays(Long storeId, LocalDate startDate, LocalDate endDate) {
        List<Map<String, Object>> rows = salesOrderMapper.selectBusinessDayMeta(storeId, startDate, endDate);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<BusinessDay> result = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            LocalDate date = toLocalDate(row.get("saleDate"));
            if (date == null) {
                continue;
            }
            boolean isWeekend = toLong(row.get("isWeekend")) == 1L;
            String weather = row.get("weather") == null || String.valueOf(row.get("weather")).isBlank()
                    ? "晴"
                    : String.valueOf(row.get("weather")).trim();
            result.add(new BusinessDay(date, isWeekend, weather));
        }
        result.sort(Comparator.comparing(d -> d.date));
        return result;
    }

    private Map<LocalDate, Map<String, Long>> loadDailySkuSales(Long storeId, LocalDate startDate, LocalDate endDate) {
        List<Map<String, Object>> rows = salesOrderMapper.selectDailySkuSales(storeId, startDate, endDate);
        Map<LocalDate, Map<String, Long>> byDate = new HashMap<>();
        if (rows == null) {
            return byDate;
        }
        for (Map<String, Object> row : rows) {
            LocalDate date = toLocalDate(row.get("saleDate"));
            Object skuObj = row.get("skuCode");
            if (date == null || skuObj == null) {
                continue;
            }
            byDate.computeIfAbsent(date, k -> new HashMap<>())
                    .merge(String.valueOf(skuObj), toLong(row.get("totalQty")), Long::sum);
        }
        return byDate;
    }

    private LocalDate toLocalDate(Object val) {
        if (val == null) {
            return null;
        }
        if (val instanceof LocalDate ld) {
            return ld;
        }
        if (val instanceof Date sqlDate) {
            return sqlDate.toLocalDate();
        }
        return LocalDate.parse(String.valueOf(val).substring(0, 10));
    }

    private double clamp(double val, double min, double max) {
        return Math.max(min, Math.min(max, val));
    }

    private double round1(double val) {
        return Math.round(val * 10.0) / 10.0;
    }

    private double round2(double val) {
        return Math.round(val * 100.0) / 100.0;
    }

    private long toLong(Object val) {
        if (val == null) {
            return 0L;
        }
        if (val instanceof Number num) {
            return num.longValue();
        }
        return Long.parseLong(String.valueOf(val));
    }

    /** 历史营业日元数据（包级可见，便于单元测试验证聚合与回测口径）。 */
    record BusinessDay(LocalDate date, boolean isWeekend, String weather) {
    }

    /** 天气样本质量评估结果。 */
    record WeatherSampleProfile(String mode, boolean dataDriven, boolean singleWeatherOnly, String note) {
    }

    /** 单 SKU 预测结果。 */
    record SkuForecast(
            double avg7,
            double avg30,
            double baselineDemand,
            double predictedDemand,
            int baselineQty,
            int recommendedQty,
            String reason) {
    }
}
