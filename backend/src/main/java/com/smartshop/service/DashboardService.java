package com.smartshop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartshop.auth.UserContext;
import com.smartshop.entity.AnomalyAlert;
import com.smartshop.entity.StoreProduct;
import com.smartshop.mapper.AnomalyAlertMapper;
import com.smartshop.mapper.SalesOrderMapper;
import com.smartshop.mapper.StoreProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 模块 1：经营诊断看板与异常感知核心服务（多门店隔离版）。
 */
@Service
@RequiredArgsConstructor
public class DashboardService {

    private static final String ALERT_TYPE_LOW_MARGIN = "低毛利预警";

    private final SalesOrderMapper salesOrderMapper;
    private final StoreProductMapper storeProductMapper;
    private final AnomalyAlertMapper anomalyAlertMapper;
    private final CacheSupportService cacheSupportService;

    /** 记录每个门店每个告警日期最近一次扫描使用的低毛利阈值，阈值变更时自动重算低毛利预警。 */
    private final Map<String, Double> scannedMarginThresholdMap = new ConcurrentHashMap<>();

    /**
     * 获取当前门店的经营诊断总览数据（集成按门店隔离的 Redis 缓存与耗时统计）。
     */
    public Map<String, Object> getOverview(int days, boolean forceRefresh) {
        Long storeId = UserContext.getStoreId();
        int safeDays = (days == 7 || days == 14 || days == 30) ? days : 30;
        long startNs = System.nanoTime();

        if (!forceRefresh) {
            Map<String, Object> cached = cacheSupportService.getDashboardOverview(storeId, safeDays);
            if (cached != null) {
                long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
                Map<String, Object> copy = new LinkedHashMap<>(cached);
                copy.put("fromCache", true);
                copy.put("cacheProvider", cacheSupportService.getCacheProviderName());
                copy.put("queryTimeMs", elapsedMs);
                return copy;
            }
        }

        LocalDate maxDate = salesOrderMapper.selectMaxSaleDate(storeId);
        if (maxDate == null) {
            maxDate = LocalDate.now();
        }
        LocalDate startDate = maxDate.minusDays(safeDays - 1L);

        Map<String, Object> kpiRaw = salesOrderMapper.selectKpiSummary(storeId, startDate, maxDate);
        long orderCount = toLong(kpiRaw.get("orderCount"));
        long totalQuantity = toLong(kpiRaw.get("totalQuantity"));
        BigDecimal totalRevenue = toDecimal(kpiRaw.get("totalRevenue"));
        BigDecimal totalCost = toDecimal(kpiRaw.get("totalCost"));
        BigDecimal totalProfit = toDecimal(kpiRaw.get("totalProfit"));

        BigDecimal avgOrderValue = orderCount > 0
                ? totalRevenue.divide(BigDecimal.valueOf(orderCount), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        BigDecimal grossMarginPct = totalRevenue.compareTo(BigDecimal.ZERO) > 0
                ? totalProfit.multiply(BigDecimal.valueOf(100)).divide(totalRevenue, 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        List<Map<String, Object>> dailyTrend = salesOrderMapper.selectDailyTrend(storeId, startDate, maxDate);
        List<Map<String, Object>> channelStats = salesOrderMapper.selectChannelStats(storeId, startDate, maxDate);
        List<Map<String, Object>> categoryStats = salesOrderMapper.selectCategoryStats(storeId, startDate, maxDate);
        List<Map<String, Object>> skuMatrix = salesOrderMapper.selectSkuMatrix(storeId, startDate, maxDate);
        List<Map<String, Object>> hourlyStats = salesOrderMapper.selectHourlyStats(storeId, startDate, maxDate);

        // 同步热销榜至 Redis ZSet（按门店隔离）
        cacheSupportService.updateHotSkuRank(storeId, skuMatrix);

        Map<String, Object> kpi = new LinkedHashMap<>();
        kpi.put("orderCount", orderCount);
        kpi.put("totalQuantity", totalQuantity);
        kpi.put("totalRevenue", totalRevenue);
        kpi.put("totalCost", totalCost);
        kpi.put("totalProfit", totalProfit);
        kpi.put("avgOrderValue", avgOrderValue);
        kpi.put("grossMarginPct", grossMarginPct);
        kpi.put("startDate", startDate.toString());
        kpi.put("endDate", maxDate.toString());

        List<Map<String, Object>> topHot = skuMatrix.subList(0, Math.min(5, skuMatrix.size()));
        List<Map<String, Object>> lowSales = new ArrayList<>(skuMatrix);
        lowSales.sort((a, b) -> Long.compare(toLong(a.get("totalQuantity")), toLong(b.get("totalQuantity"))));
        List<Map<String, Object>> topSlow = lowSales.subList(0, Math.min(5, lowSales.size()));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("storeId", storeId);
        result.put("days", safeDays);
        result.put("kpi", kpi);
        result.put("dailyTrend", dailyTrend);
        result.put("channelStats", channelStats);
        result.put("categoryStats", categoryStats);
        result.put("skuMatrix", skuMatrix);
        result.put("hourlyStats", hourlyStats);
        result.put("topHot", topHot);
        result.put("topSlow", topSlow);

        cacheSupportService.putDashboardOverview(storeId, safeDays, result);

        long elapsedMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);
        Map<String, Object> response = new LinkedHashMap<>(result);
        response.put("fromCache", false);
        response.put("cacheProvider", cacheSupportService.getCacheProviderName());
        response.put("queryTimeMs", elapsedMs);
        return response;
    }

    /**
     * 扫描当前门店的经营异常并刷新告警表，支持自定义低毛利警戒红线（默认 25%）。
     */
    public List<AnomalyAlert> scanAndListAlerts() {
        return scanAndListAlerts(25.0, false);
    }

    /**
     * 按指定低毛利阈值扫描当前门店经营异常，可选强制重扫。
     */
    public List<AnomalyAlert> scanAndListAlerts(double marginThreshold, boolean forceRescan) {
        Long storeId = UserContext.getStoreId();
        LocalDate maxDate = salesOrderMapper.selectMaxSaleDate(storeId);
        if (maxDate == null) {
            return List.of();
        }
        LocalDate weekStart = maxDate.minusDays(6L);
        LocalDate prevWeekStart = maxDate.minusDays(13L);
        LocalDate prevWeekEnd = maxDate.minusDays(7L);
        String thresholdKey = storeId + ":" + maxDate;

        Map<String, Integer> resolvedKeyCounts = new LinkedHashMap<>();
        if (forceRescan) {
            List<AnomalyAlert> beforeRescan = anomalyAlertMapper.selectList(
                    new LambdaQueryWrapper<AnomalyAlert>()
                            .eq(AnomalyAlert::getStoreId, storeId)
                            .eq(AnomalyAlert::getAlertDate, maxDate));
            for (AnomalyAlert old : beforeRescan) {
                if (Integer.valueOf(1).equals(old.getStatus())) {
                    resolvedKeyCounts.merge(old.getAlertType() + "|" + old.getTargetName(), 1, Integer::sum);
                }
            }
            anomalyAlertMapper.delete(new LambdaQueryWrapper<AnomalyAlert>()
                    .eq(AnomalyAlert::getStoreId, storeId)
                    .eq(AnomalyAlert::getAlertDate, maxDate));
        }

        Long existingCount = anomalyAlertMapper.selectCount(
                new LambdaQueryWrapper<AnomalyAlert>()
                        .eq(AnomalyAlert::getStoreId, storeId)
                        .eq(AnomalyAlert::getAlertDate, maxDate));
        if (existingCount == null || existingCount == 0L) {
            List<AnomalyAlert> generated = new ArrayList<>();

            // 1. 扫描近 7 日低毛利（< marginThreshold%）与滞销 SKU
            List<Map<String, Object>> weekSkus = salesOrderMapper.selectSkuMatrix(storeId, weekStart, maxDate);
            double avgQty = weekSkus.stream()
                    .mapToLong(r -> toLong(r.get("totalQuantity")))
                    .average().orElse(20.0);

            for (Map<String, Object> row : weekSkus) {
                String name = String.valueOf(row.get("productName"));
                BigDecimal margin = toDecimal(row.get("grossMarginPct"));
                long qty = toLong(row.get("totalQuantity"));

                if (margin.compareTo(BigDecimal.valueOf(marginThreshold)) < 0) {
                    generated.add(buildLowMarginAlert(storeId, maxDate, name, margin, marginThreshold, qty));
                }

                if (qty <= Math.max(6L, Math.round(avgQty * 0.25))) {
                    AnomalyAlert alert = new AnomalyAlert();
                    alert.setStoreId(storeId);
                    alert.setAlertDate(maxDate);
                    alert.setAlertType("滞销预警");
                    alert.setSeverity("MEDIUM");
                    alert.setTargetName(name);
                    alert.setDescription(String.format("近 7 日「%s」累计仅售出 %d 份（远低于全店 SKU 周均 %.0f 份），且易触发原料临期损耗。",
                            name, qty, avgQty));
                    alert.setAiSuggestion("建议在“智能备货”中立即下调明日备货基线，并通过“一键营销”发起下午茶加价购或社群满减清库存活动。");
                    alert.setStatus(0);
                    generated.add(alert);
                }
            }

            // 2. 扫描近 7 日 vs 上周整体营收波动
            Map<String, Object> thisWeek = salesOrderMapper.selectKpiSummary(storeId, weekStart, maxDate);
            Map<String, Object> lastWeek = salesOrderMapper.selectKpiSummary(storeId, prevWeekStart, prevWeekEnd);
            BigDecimal curRev = toDecimal(thisWeek.get("totalRevenue"));
            BigDecimal prevRev = toDecimal(lastWeek.get("totalRevenue"));
            if (prevRev.compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal changePct = curRev.subtract(prevRev)
                        .multiply(BigDecimal.valueOf(100))
                        .divide(prevRev, 2, RoundingMode.HALF_UP);
                if (changePct.compareTo(BigDecimal.valueOf(-8)) < 0) {
                    AnomalyAlert alert = new AnomalyAlert();
                    alert.setStoreId(storeId);
                    alert.setAlertDate(maxDate);
                    alert.setAlertType("营收下滑");
                    alert.setSeverity("HIGH");
                    alert.setTargetName("全店整体营收");
                    alert.setDescription(String.format("近 7 日总营收 ¥%.2f，较前一周环比下降 %.1f%%，需关注雨天堂食客流流失情况。",
                            curRev.doubleValue(), Math.abs(changePct.doubleValue())));
                    alert.setAiSuggestion("建议在雨天/工作日高峰加大美团与饿了么满减曝光，并推出双人组合套餐稳定客单价。");
                    alert.setStatus(0);
                    generated.add(alert);
                }
            }

            // 3. 渠道结构洞察提示
            AnomalyAlert channelAlert = new AnomalyAlert();
            channelAlert.setStoreId(storeId);
            channelAlert.setAlertDate(maxDate);
            channelAlert.setAlertType("渠道结构洞察");
            channelAlert.setSeverity("LOW");
            channelAlert.setTargetName("外卖与小程序渠道");
            channelAlert.setDescription("雨天外卖订单占比显著抬升约 12%，建议持续将高频老客沉淀至低佣金私域小程序渠道。");
            channelAlert.setAiSuggestion("建议在外卖包装袋内放置小程序复购立减券，降低第三方平台抽佣成本。");
            channelAlert.setStatus(0);
            generated.add(channelAlert);

            for (AnomalyAlert item : generated) {
                String k = item.getAlertType() + "|" + item.getTargetName();
                int remain = resolvedKeyCounts.getOrDefault(k, 0);
                if (remain > 0) {
                    item.setStatus(1);
                    resolvedKeyCounts.put(k, remain - 1);
                }
                anomalyAlertMapper.insert(item);
            }
            scannedMarginThresholdMap.put(thresholdKey, marginThreshold);
        } else {
            // 若毛利警戒阈值发生变化，仅刷新当天低毛利预警，避免返回按旧阈值生成的过期告警
            Double lastThreshold = scannedMarginThresholdMap.get(thresholdKey);
            if (lastThreshold == null || Math.abs(lastThreshold - marginThreshold) > 1e-6) {
                refreshLowMarginAlerts(storeId, maxDate, weekStart, marginThreshold);
                scannedMarginThresholdMap.put(thresholdKey, marginThreshold);
            }
        }

        return anomalyAlertMapper.selectList(
                new LambdaQueryWrapper<AnomalyAlert>()
                        .eq(AnomalyAlert::getStoreId, storeId)
                        .orderByAsc(AnomalyAlert::getStatus)
                        .orderByDesc(AnomalyAlert::getAlertDate)
                        .orderByDesc(AnomalyAlert::getId)
                        .last("LIMIT 20")
        );
    }

    /**
     * 按最新毛利阈值重新计算并替换当前门店当天的低毛利预警记录，同时保留已处理（status=1）状态。
     */
    private void refreshLowMarginAlerts(Long storeId, LocalDate maxDate, LocalDate weekStart, double marginThreshold) {
        List<AnomalyAlert> existingLowMargins = anomalyAlertMapper.selectList(
                new LambdaQueryWrapper<AnomalyAlert>()
                        .eq(AnomalyAlert::getStoreId, storeId)
                        .eq(AnomalyAlert::getAlertDate, maxDate)
                        .eq(AnomalyAlert::getAlertType, ALERT_TYPE_LOW_MARGIN)
        );
        Map<String, Integer> resolvedTargetCounts = new LinkedHashMap<>();
        for (AnomalyAlert item : existingLowMargins) {
            if (Integer.valueOf(1).equals(item.getStatus()) && item.getTargetName() != null) {
                resolvedTargetCounts.merge(item.getTargetName(), 1, Integer::sum);
            }
        }

        anomalyAlertMapper.delete(new LambdaQueryWrapper<AnomalyAlert>()
                .eq(AnomalyAlert::getStoreId, storeId)
                .eq(AnomalyAlert::getAlertDate, maxDate)
                .eq(AnomalyAlert::getAlertType, ALERT_TYPE_LOW_MARGIN));

        List<Map<String, Object>> weekSkus = salesOrderMapper.selectSkuMatrix(storeId, weekStart, maxDate);
        for (Map<String, Object> row : weekSkus) {
            String name = String.valueOf(row.get("productName"));
            BigDecimal margin = toDecimal(row.get("grossMarginPct"));
            long qty = toLong(row.get("totalQuantity"));
            if (margin.compareTo(BigDecimal.valueOf(marginThreshold)) < 0) {
                AnomalyAlert alert = buildLowMarginAlert(storeId, maxDate, name, margin, marginThreshold, qty);
                int remain = resolvedTargetCounts.getOrDefault(name, 0);
                if (remain > 0) {
                    alert.setStatus(1);
                    resolvedTargetCounts.put(name, remain - 1);
                }
                anomalyAlertMapper.insert(alert);
            }
        }
    }

    private AnomalyAlert buildLowMarginAlert(
            Long storeId, LocalDate alertDate, String name, BigDecimal margin, double marginThreshold, long qty) {
        AnomalyAlert alert = new AnomalyAlert();
        alert.setStoreId(storeId);
        alert.setAlertDate(alertDate);
        alert.setAlertType(ALERT_TYPE_LOW_MARGIN);
        alert.setSeverity("HIGH");
        alert.setTargetName(name);
        alert.setDescription(String.format("近 7 日「%s」毛利率仅 %.1f%%（低于设定警戒红线 %.0f%%），销量 %d 份，存在“卖得多赚得少”风险。",
                name, margin.doubleValue(), marginThreshold, qty));
        alert.setAiSuggestion("建议优化原料采购规格、适度微调单价，或改为高毛利组合套餐销售，将综合毛利率拉升至 38% 以上。");
        alert.setStatus(0);
        return alert;
    }

    /**
     * 标记当前门店某条异常告警为已处理（校验归属门店）。
     */
    public boolean resolveAlert(Long id) {
        Long storeId = UserContext.getStoreId();
        AnomalyAlert alert = anomalyAlertMapper.selectOne(
                new LambdaQueryWrapper<AnomalyAlert>()
                        .eq(AnomalyAlert::getId, id)
                        .eq(AnomalyAlert::getStoreId, storeId)
                        .last("LIMIT 1")
        );
        if (alert == null) {
            return false;
        }
        alert.setStatus(1);
        return anomalyAlertMapper.updateById(alert) > 0;
    }

    /**
     * 查询当前门店全部在售商品列表。
     */
    public List<StoreProduct> listProducts() {
        Long storeId = UserContext.getStoreId();
        return storeProductMapper.selectList(
                new LambdaQueryWrapper<StoreProduct>()
                        .eq(StoreProduct::getStoreId, storeId)
                        .eq(StoreProduct::getStatus, 1)
                        .orderByAsc(StoreProduct::getSkuCode)
        );
    }

    /**
     * 在线新增或更新当前门店的商品售价与成本，并自动刷新当前门店缓存。
     */
    public StoreProduct saveOrUpdateProduct(StoreProduct product) {
        Long storeId = UserContext.getStoreId();
        if (product.getUnitPrice() == null || product.getUnitCost() == null
                || product.getUnitPrice().compareTo(BigDecimal.ZERO) <= 0
                || product.getUnitCost().compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("商品售价必须大于 0 且成本不能为负数");
        }
        product.setStoreId(storeId);
        if (product.getId() != null) {
            StoreProduct existing = storeProductMapper.selectOne(
                    new LambdaQueryWrapper<StoreProduct>()
                            .eq(StoreProduct::getId, product.getId())
                            .eq(StoreProduct::getStoreId, storeId)
                            .last("LIMIT 1")
            );
            if (existing == null) {
                throw new IllegalArgumentException("无权修改非当前门店的商品");
            }
            storeProductMapper.updateById(product);
        } else {
            if (product.getSkuCode() == null || product.getSkuCode().isBlank()) {
                Long count = storeProductMapper.selectCount(
                        new LambdaQueryWrapper<StoreProduct>().eq(StoreProduct::getStoreId, storeId));
                product.setSkuCode(String.format("SKU%03d", (count == null ? 0 : count) + 1));
            }
            if (product.getStatus() == null) {
                product.setStatus(1);
            }
            if (product.getShelfLifeDays() == null) {
                product.setShelfLifeDays(2);
            }
            storeProductMapper.insert(product);
        }
        cacheSupportService.clearDashboardCache(storeId);
        return product;
    }

    /**
     * 基于当前门店真实统计数据，一键生成 Markdown 格式《门店经营诊断周报》。
     */
    @SuppressWarnings("unchecked")
    public String generateDiagnosisReport(int days, double marginThreshold) {
        Map<String, Object> overview = getOverview(days, false);
        Map<String, Object> kpi = (Map<String, Object>) overview.get("kpi");
        List<Map<String, Object>> topHot = (List<Map<String, Object>>) overview.get("topHot");
        List<Map<String, Object>> topSlow = (List<Map<String, Object>>) overview.get("topSlow");
        List<AnomalyAlert> alerts = scanAndListAlerts(marginThreshold, false);

        StringBuilder md = new StringBuilder();
        md.append("# 智店副驾 · 门店经营诊断报告\n\n");
        md.append("- **统计周期**：").append(kpi.get("startDate")).append(" 至 ").append(kpi.get("endDate"))
                .append("（近 ").append(days).append(" 天）\n");
        md.append("- **低毛利警戒红线**：").append(String.format("%.0f%%", marginThreshold)).append("\n");
        md.append("- **生成时间**：").append(java.time.LocalDateTime.now().withNano(0)).append("\n\n");

        md.append("## 一、核心经营指标总览\n\n");
        md.append("| 指标名称 | 实测数值 |\n| :--- | :--- |\n");
        md.append("| 周期总营收 | ¥ ").append(kpi.get("totalRevenue")).append(" |\n");
        md.append("| 周期总毛利 | ¥ ").append(kpi.get("totalProfit")).append(" |\n");
        md.append("| 综合毛利率 | ").append(kpi.get("grossMarginPct")).append("% |\n");
        md.append("| 订单总量 / 销售份数 | ").append(kpi.get("orderCount")).append(" 单 / ").append(kpi.get("totalQuantity")).append(" 份 |\n");
        md.append("| 平均客单价 | ¥ ").append(kpi.get("avgOrderValue")).append(" |\n\n");

        md.append("## 二、畅销与滞销单品诊断\n\n### 1. 热销 TOP 5 明星单品\n");
        for (int i = 0; i < topHot.size(); i++) {
            Map<String, Object> r = topHot.get(i);
            md.append(String.format("%d. **%s**（%s）：销量 %s 份，营收 ¥%s，毛利率 %s%%\n",
                    i + 1, r.get("productName"), r.get("category"), r.get("totalQuantity"), r.get("revenue"), r.get("grossMarginPct")));
        }

        md.append("\n### 2. 低动销关注单品\n");
        for (int i = 0; i < topSlow.size(); i++) {
            Map<String, Object> r = topSlow.get(i);
            md.append(String.format("%d. **%s**（%s）：销量 %s 份，营收 ¥%s，毛利率 %s%%\n",
                    i + 1, r.get("productName"), r.get("category"), r.get("totalQuantity"), r.get("revenue"), r.get("grossMarginPct")));
        }

        md.append("\n## 三、自动感知的经营异常与整改建议\n\n");
        if (alerts.isEmpty()) {
            md.append("当前统计窗口内未发现异常风险项，经营健康度良好。\n");
        } else {
            for (AnomalyAlert a : alerts) {
                md.append(String.format("- **[%s | %s] %s**：%s\n  - *AI 整改建议*：%s\n",
                        a.getSeverity(), a.getAlertType(), a.getTargetName(), a.getDescription(), a.getAiSuggestion()));
            }
        }
        return md.toString();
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

    private BigDecimal toDecimal(Object val) {
        if (val == null) {
            return BigDecimal.ZERO;
        }
        if (val instanceof BigDecimal bd) {
            return bd.setScale(2, RoundingMode.HALF_UP);
        }
        return new BigDecimal(String.valueOf(val)).setScale(2, RoundingMode.HALF_UP);
    }
}
