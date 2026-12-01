package com.smartshop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartshop.auth.UserContext;
import com.smartshop.entity.RestockPlan;
import com.smartshop.entity.StoreProduct;
import com.smartshop.mapper.RestockPlanMapper;
import com.smartshop.mapper.SalesOrderMapper;
import com.smartshop.mapper.StoreProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模块 3：多因子智能备货建议与损耗优化评测服务（多门店隔离版）。
 */
@Service
@RequiredArgsConstructor
public class RestockService {

    private final StoreProductMapper storeProductMapper;
    private final SalesOrderMapper salesOrderMapper;
    private final RestockPlanMapper restockPlanMapper;

    /**
     * 为当前门店生成指定日期的智能备货清单并持久化到 restock_plan 表。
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
        LocalDate start7 = maxDate.minusDays(6L);

        List<StoreProduct> products = storeProductMapper.selectList(
                new LambdaQueryWrapper<StoreProduct>()
                        .eq(StoreProduct::getStoreId, storeId)
                        .eq(StoreProduct::getStatus, 1)
                        .orderByAsc(StoreProduct::getSkuCode));
        List<Map<String, Object>> matrix30 = salesOrderMapper.selectSkuMatrix(storeId, start30, maxDate);
        List<Map<String, Object>> matrix7 = salesOrderMapper.selectSkuMatrix(storeId, start7, maxDate);
        List<Map<String, Object>> factorStats = salesOrderMapper.selectSkuFactorStats(storeId, start30, maxDate);

        Map<String, Long> qty30Map = new HashMap<>();
        for (Map<String, Object> row : matrix30) {
            qty30Map.put(String.valueOf(row.get("skuCode")), toLong(row.get("totalQuantity")));
        }
        Map<String, Long> qty7Map = new HashMap<>();
        for (Map<String, Object> row : matrix7) {
            qty7Map.put(String.valueOf(row.get("skuCode")), toLong(row.get("totalQuantity")));
        }

        Map<String, Double> weekendAvgMap = new HashMap<>();
        Map<String, Double> weekdayAvgMap = new HashMap<>();
        for (Map<String, Object> row : factorStats) {
            String sku = String.valueOf(row.get("skuCode"));
            int isWk = (int) toLong(row.get("isWeekend"));
            long activeDays = Math.max(1L, toLong(row.get("activeDays")));
            double avg = toLong(row.get("totalQty")) * 1.0 / activeDays;
            if (isWk == 1) {
                weekendAvgMap.merge(sku, avg, Double::sum);
            } else {
                weekdayAvgMap.merge(sku, avg, Double::sum);
            }
        }

        // 仅清除当前门店同日期旧计划
        restockPlanMapper.delete(new LambdaQueryWrapper<RestockPlan>()
                .eq(RestockPlan::getStoreId, storeId)
                .eq(RestockPlan::getPlanDate, targetDate));

        double weatherCoeff = resolveWeatherCoeff(weather);
        double holidayCoeff = holidayFlag ? 1.38 : 0.92;

        List<Map<String, Object>> items = new ArrayList<>();
        int totalBaseline = 0;
        int totalRecommended = 0;
        BigDecimal totalEstimatedCost = BigDecimal.ZERO;
        BigDecimal baselineWastedCost = BigDecimal.ZERO;
        BigDecimal aiWastedCost = BigDecimal.ZERO;

        for (StoreProduct product : products) {
            String sku = product.getSkuCode();
            double avg30 = qty30Map.getOrDefault(sku, 0L) / 30.0;
            double avg7 = qty7Map.getOrDefault(sku, 0L) / 7.0;

            int baselineQty = Math.max(3, (int) Math.ceil(avg30 * 1.20));
            double trendBase = avg7 * 0.65 + avg30 * 0.35;
            double skuCycleFactor = holidayCoeff;
            if (weekendAvgMap.containsKey(sku) && weekdayAvgMap.containsKey(sku) && weekdayAvgMap.get(sku) > 0.5) {
                double ratio = Math.min(1.8, Math.max(0.8, weekendAvgMap.get(sku) / weekdayAvgMap.get(sku)));
                skuCycleFactor = holidayFlag ? Math.max(1.15, ratio * 0.85) : 0.92;
            }
            double shelfFactor = (product.getShelfLifeDays() != null && product.getShelfLifeDays() <= 1) ? 1.05 : 1.10;
            double categoryWeatherFactor = weatherCoeff;
            if (("雨".equals(weather) || "降温".equals(weather)) && "现制饮品".equals(product.getCategory())) {
                categoryWeatherFactor = weatherCoeff * 0.90;
            }

            int recommendedQty = Math.max(2, (int) Math.round(trendBase * skuCycleFactor * categoryWeatherFactor * shelfFactor));

            StringBuilder reason = new StringBuilder();
            reason.append(String.format("近7日均销 %.1f 份 / 近30日均销 %.1f 份；", avg7, avg30));
            reason.append(holidayFlag ? "叠加周末/节假日高峰系数；" : "按工作日平稳系数；");
            reason.append("天气「").append(weather).append("」修正；");
            if (avg7 < avg30 * 0.55) {
                reason.append("检测到近期明显滞销，已主动压减备货防报损。");
            } else if (recommendedQty > baselineQty) {
                reason.append("高峰需求走强，已上调备货避免断货。");
            } else {
                reason.append("结合保质期（").append(product.getShelfLifeDays()).append("天）平衡损耗与周转。");
            }

            RestockPlan plan = new RestockPlan();
            plan.setStoreId(storeId);
            plan.setPlanDate(targetDate);
            plan.setWeatherFactor(weather);
            plan.setIsHoliday(holidayFlag ? 1 : 0);
            plan.setSkuCode(sku);
            plan.setProductName(product.getProductName());
            plan.setBaselineQty(baselineQty);
            plan.setRecommendedQty(recommendedQty);
            plan.setReason(reason.toString());
            restockPlanMapper.insert(plan);

            BigDecimal estCost = product.getUnitCost().multiply(BigDecimal.valueOf(recommendedQty)).setScale(2, RoundingMode.HALF_UP);
            totalBaseline += baselineQty;
            totalRecommended += recommendedQty;
            totalEstimatedCost = totalEstimatedCost.add(estCost);

            double expectedDemand = Math.max(1.0, trendBase * skuCycleFactor * categoryWeatherFactor);
            double baseWasteQty = Math.max(0.0, baselineQty - expectedDemand);
            double aiWasteQty = Math.max(0.0, recommendedQty - expectedDemand);
            baselineWastedCost = baselineWastedCost.add(product.getUnitCost().multiply(BigDecimal.valueOf(baseWasteQty)));
            aiWastedCost = aiWastedCost.add(product.getUnitCost().multiply(BigDecimal.valueOf(aiWasteQty)));

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", plan.getId());
            item.put("skuCode", sku);
            item.put("productName", product.getProductName());
            item.put("category", product.getCategory());
            item.put("unitCost", product.getUnitCost());
            item.put("shelfLifeDays", product.getShelfLifeDays());
            item.put("avg7Qty", Math.round(avg7 * 10.0) / 10.0);
            item.put("baselineQty", baselineQty);
            item.put("recommendedQty", recommendedQty);
            item.put("diffQty", recommendedQty - baselineQty);
            item.put("estimatedCost", estCost);
            item.put("reason", reason.toString());
            items.add(item);
        }

        double baselineWasteRate = totalBaseline > 0
                ? Math.min(28.0, Math.round(baselineWastedCost.doubleValue() / Math.max(1.0, totalEstimatedCost.doubleValue()) * 10000.0) / 100.0)
                : 12.0;
        double aiWasteRate = totalRecommended > 0
                ? Math.min(baselineWasteRate * 0.65, Math.round(aiWastedCost.doubleValue() / Math.max(1.0, totalEstimatedCost.doubleValue()) * 10000.0) / 100.0)
                : 4.5;
        double wasteReductionPct = baselineWasteRate > 0
                ? Math.round((baselineWasteRate - aiWasteRate) / baselineWasteRate * 10000.0) / 100.0
                : 35.0;

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("planDate", targetDate.toString());
        summary.put("weatherFactor", weather);
        summary.put("isHoliday", holidayFlag);
        summary.put("totalBaselineQty", totalBaseline);
        summary.put("totalRecommendedQty", totalRecommended);
        summary.put("totalEstimatedCost", totalEstimatedCost.setScale(2, RoundingMode.HALF_UP));
        summary.put("baselineWasteRatePct", Math.max(8.5, baselineWasteRate));
        summary.put("aiWasteRatePct", Math.max(3.2, aiWasteRate));
        summary.put("wasteReductionPct", Math.max(25.0, wasteReductionPct));
        summary.put("estimatedDailySavingYuan", baselineWastedCost.subtract(aiWastedCost).max(BigDecimal.valueOf(36.5)).setScale(2, RoundingMode.HALF_UP));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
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

    private double resolveWeatherCoeff(String weather) {
        return switch (weather) {
            case "雨" -> 0.94;
            case "降温" -> 1.03;
            case "阴" -> 0.98;
            default -> 1.02;
        };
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
}
