package com.smartshop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartshop.ai.MaasClient;
import com.smartshop.auth.UserContext;
import com.smartshop.entity.AnomalyAlert;
import com.smartshop.entity.StoreProduct;
import com.smartshop.mapper.AnomalyAlertMapper;
import com.smartshop.mapper.SalesOrderMapper;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 模块 1：经营诊断看板与异常感知核心服务（多门店隔离版）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DashboardService {

    private static final String ALERT_TYPE_LOW_MARGIN = "低毛利预警";
    private static final int MAX_SLOW_ALERTS_PER_SCAN = 12;

    private final SalesOrderMapper salesOrderMapper;
    private final StoreProductMapper storeProductMapper;
    private final AnomalyAlertMapper anomalyAlertMapper;
    private final CacheSupportService cacheSupportService;
    private final MaasClient maasClient;
    private final ObjectMapper objectMapper;

    /** 记录每个门店每个告警日期最近一次扫描使用的低毛利阈值，阈值变更时自动重算低毛利预警。 */
    private final Map<String, Double> scannedMarginThresholdMap = new ConcurrentHashMap<>();

    /**
     * 获取当前门店的经营诊断总览数据（集成按门店隔离的 Redis 缓存与耗时统计）。
     */
    public Map<String, Object> getOverview(int days, boolean forceRefresh) {
        Long storeId = UserContext.getStoreId();
        // 支持 7 / 14 / 30 / 90 / 180 天与 0（全部周期）
        int safeDays = (days == 0 || days == 7 || days == 14 || days == 30 || days == 90 || days == 180) ? days : 30;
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
        LocalDate startDate;
        if (safeDays == 0) {
            LocalDate minDate = salesOrderMapper.selectMinSaleDate(storeId);
            startDate = minDate != null ? minDate : maxDate;
        } else {
            startDate = maxDate.minusDays(safeDays - 1L);
        }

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
        List<Map<String, Object>> channelHourlyStats = salesOrderMapper.selectChannelHourlyStats(storeId, startDate, maxDate);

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
        result.put("channelHourlyStats", channelHourlyStats);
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

        List<AnomalyAlert> existingStoreAlerts = anomalyAlertMapper.selectList(
                new LambdaQueryWrapper<AnomalyAlert>()
                        .eq(AnomalyAlert::getStoreId, storeId));
        // 若存量表里仍留有旧版硬编码模板告警（例如统一推荐“下午茶加价购”或旧版固定雨天外卖文案），自动触发一次无感重扫升级
        boolean hasLegacyBoilerplate = containsLegacyBoilerplate(existingStoreAlerts);
        boolean effectiveForceRescan = forceRescan || hasLegacyBoilerplate;

        Map<String, Integer> resolvedKeyCounts = new LinkedHashMap<>();
        if (effectiveForceRescan) {
            for (AnomalyAlert old : existingStoreAlerts) {
                if (Integer.valueOf(1).equals(old.getStatus())) {
                    resolvedKeyCounts.merge(old.getAlertType() + "|" + old.getTargetName(), 1, Integer::sum);
                }
            }
            // 重扫时清理当前门店全部历史告警，避免旧日期残留记录混入最新 Top 20 列表
            anomalyAlertMapper.delete(new LambdaQueryWrapper<AnomalyAlert>()
                    .eq(AnomalyAlert::getStoreId, storeId));
        }

        Long existingCount = effectiveForceRescan
                ? 0L
                : anomalyAlertMapper.selectCount(
                        new LambdaQueryWrapper<AnomalyAlert>()
                                .eq(AnomalyAlert::getStoreId, storeId)
                                .eq(AnomalyAlert::getAlertDate, maxDate));
        if (existingCount == null || existingCount == 0L) {
            List<AnomalyAlert> generated = new ArrayList<>();

            // 1. 扫描近 7 日低毛利（< marginThreshold%）与滞销 SKU（按动销由低到高精选重点项）
            List<Map<String, Object>> weekSkus = salesOrderMapper.selectSkuMatrix(storeId, weekStart, maxDate);
            double avgQty = weekSkus.stream()
                    .mapToLong(r -> toLong(r.get("totalQuantity")))
                    .average().orElse(20.0);
            long slowThreshold = Math.max(6L, Math.round(avgQty * 0.25));

            List<Map<String, Object>> slowCandidates = new ArrayList<>();
            for (Map<String, Object> row : weekSkus) {
                String name = String.valueOf(row.get("productName"));
                String category = row.get("category") == null ? "" : String.valueOf(row.get("category"));
                BigDecimal margin = toDecimal(row.get("grossMarginPct"));
                long qty = toLong(row.get("totalQuantity"));

                if (margin.compareTo(BigDecimal.valueOf(marginThreshold)) < 0) {
                    generated.add(buildLowMarginAlert(storeId, maxDate, name, category, margin, marginThreshold, qty));
                }
                if (qty <= slowThreshold) {
                    slowCandidates.add(row);
                }
            }

            slowCandidates.sort(Comparator.comparingLong(r -> toLong(r.get("totalQuantity"))));
            for (Map<String, Object> row : slowCandidates.subList(0, Math.min(MAX_SLOW_ALERTS_PER_SCAN, slowCandidates.size()))) {
                String name = String.valueOf(row.get("productName"));
                String category = row.get("category") == null ? "" : String.valueOf(row.get("category"));
                long qty = toLong(row.get("totalQuantity"));
                generated.add(buildSlowMovingAlert(storeId, maxDate, name, category, qty, avgQty));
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
                    alert.setDescription(String.format("近 7 日总营收 ¥%.2f，较前一周（¥%.2f）环比下降 %.1f%%，建议及时排查客流与客单价波动原因。",
                            curRev.doubleValue(), prevRev.doubleValue(), Math.abs(changePct.doubleValue())));
                    alert.setAiSuggestion("建议在「AI 副驾分析」中对比近两周午晚市客流与主力畅销品动销变化，并针对工作日低谷时段推出双人套餐或满减引流活动。");
                    alert.setStatus(0);
                    generated.add(alert);
                }
            }

            // 3. 基于当前门店真实渠道分布生成数据驱动的渠道结构洞察（绝不对纯堂食店虚构外卖占比）
            AnomalyAlert channelAlert = buildRealChannelInsightAlert(storeId, maxDate, weekStart);
            if (channelAlert != null) {
                generated.add(channelAlert);
            }

            // 4. 若已接入华为云 MaaS 大模型，一次性打包为本轮异常批量生成定制化整改建议（仅 1 次 API 调用，省 Token 且精准）
            enrichSuggestionsWithMaas(generated);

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

        List<AnomalyAlert> refreshed = new ArrayList<>();
        List<Map<String, Object>> weekSkus = salesOrderMapper.selectSkuMatrix(storeId, weekStart, maxDate);
        for (Map<String, Object> row : weekSkus) {
            String name = String.valueOf(row.get("productName"));
            String category = row.get("category") == null ? "" : String.valueOf(row.get("category"));
            BigDecimal margin = toDecimal(row.get("grossMarginPct"));
            long qty = toLong(row.get("totalQuantity"));
            if (margin.compareTo(BigDecimal.valueOf(marginThreshold)) < 0) {
                AnomalyAlert alert = buildLowMarginAlert(storeId, maxDate, name, category, margin, marginThreshold, qty);
                int remain = resolvedTargetCounts.getOrDefault(name, 0);
                if (remain > 0) {
                    alert.setStatus(1);
                    resolvedTargetCounts.put(name, remain - 1);
                }
                refreshed.add(alert);
            }
        }
        enrichSuggestionsWithMaas(refreshed);
        for (AnomalyAlert alert : refreshed) {
            anomalyAlertMapper.insert(alert);
        }
    }

    private AnomalyAlert buildLowMarginAlert(
            Long storeId, LocalDate alertDate, String name, String category, BigDecimal margin, double marginThreshold, long qty) {
        AnomalyAlert alert = new AnomalyAlert();
        alert.setStoreId(storeId);
        alert.setAlertDate(alertDate);
        alert.setAlertType(ALERT_TYPE_LOW_MARGIN);
        alert.setSeverity("HIGH");
        alert.setTargetName(name);
        alert.setDescription(String.format("近 7 日「%s」毛利率仅 %.1f%%（低于设定警戒红线 %.0f%%），销量 %d 份，存在“卖得多赚得少”风险。",
                name, margin.doubleValue(), marginThreshold, qty));
        alert.setAiSuggestion(buildCategoryAwareLowMarginSuggestion(name, category));
        alert.setStatus(0);
        return alert;
    }

    private AnomalyAlert buildSlowMovingAlert(
            Long storeId, LocalDate alertDate, String name, String category, long qty, double avgQty) {
        AnomalyAlert alert = new AnomalyAlert();
        alert.setStoreId(storeId);
        alert.setAlertDate(alertDate);
        alert.setAlertType("滞销预警");
        alert.setSeverity("MEDIUM");
        alert.setTargetName(name);

        boolean packagedDrink = isPackagedDrinkOrAlcohol(name, category);
        if (packagedDrink) {
            alert.setDescription(String.format("近 7 日「%s」累计仅售出 %d 份（远低于全店 SKU 周均 %.0f 份），动销偏慢且占用冷柜与资金周转。",
                    name, qty, avgQty));
        } else {
            alert.setDescription(String.format("近 7 日「%s」累计仅售出 %d 份（远低于全店 SKU 周均 %.0f 份），存在原料临期损耗或菜单曝光不足风险。",
                    name, qty, avgQty));
        }
        alert.setAiSuggestion(buildCategoryAwareSlowMovingSuggestion(name, category));
        alert.setStatus(0);
        return alert;
    }

    /**
     * 基于近 7 日真实渠道营收占比生成渠道结构洞察（区分多渠道外卖与纯堂食门店）。
     */
    private AnomalyAlert buildRealChannelInsightAlert(Long storeId, LocalDate maxDate, LocalDate weekStart) {
        List<Map<String, Object>> channels = salesOrderMapper.selectChannelStats(storeId, weekStart, maxDate);
        if (channels == null || channels.isEmpty()) {
            return null;
        }
        BigDecimal totalRev = BigDecimal.ZERO;
        BigDecimal deliveryRev = BigDecimal.ZERO;
        for (Map<String, Object> ch : channels) {
            BigDecimal rev = toDecimal(ch.get("revenue"));
            totalRev = totalRev.add(rev);
            String chName = ch.get("channel") == null ? "" : String.valueOf(ch.get("channel")).toLowerCase(Locale.ROOT);
            if (containsAny(chName, "美团", "饿了么", "eleme", "meituan", "外卖", "京东", "抖音")) {
                deliveryRev = deliveryRev.add(rev);
            }
        }
        if (totalRev.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }

        AnomalyAlert channelAlert = new AnomalyAlert();
        channelAlert.setStoreId(storeId);
        channelAlert.setAlertDate(maxDate);
        channelAlert.setAlertType("渠道结构洞察");
        channelAlert.setSeverity("LOW");

        if (channels.size() == 1) {
            String onlyChannel = String.valueOf(channels.get(0).get("channel"));
            channelAlert.setTargetName(onlyChannel + "单渠道经营");
            channelAlert.setDescription(String.format("近 7 日全部订单均来自「%s」单一渠道（营收 ¥%.2f），抗客流波动能力较弱。",
                    onlyChannel, totalRev.doubleValue()));
            channelAlert.setAiSuggestion("建议评估拓展线上自提小程序或主流外卖平台承接周边办公/社区增量客流，并通过桌码领券沉淀复购会员。");
        } else if (deliveryRev.compareTo(BigDecimal.ZERO) > 0) {
            double deliveryShare = deliveryRev.multiply(BigDecimal.valueOf(100))
                    .divide(totalRev, 1, RoundingMode.HALF_UP).doubleValue();
            channelAlert.setTargetName("外卖与私域渠道");
            channelAlert.setDescription(String.format("近 7 日第三方外卖渠道营收占比达 %.1f%%（共 %d 个在营渠道），需重点关注平台抽佣对净利的侵蚀。",
                    deliveryShare, channels.size()));
            channelAlert.setAiSuggestion("建议在外卖包装内放置私域小程序复购立减券，并将高频老客逐步引导至低佣金小程序自提或堂食核销。");
        } else {
            Map<String, Object> topCh = channels.get(0);
            String topName = String.valueOf(topCh.get("channel"));
            double topShare = toDecimal(topCh.get("revenue")).multiply(BigDecimal.valueOf(100))
                    .divide(totalRev, 1, RoundingMode.HALF_UP).doubleValue();
            channelAlert.setTargetName("多渠道营收结构");
            channelAlert.setDescription(String.format("近 7 日「%s」贡献了 %.1f%% 的门店营收，其余 %d 个渠道仍有明显增长空间。",
                    topName, topShare, channels.size() - 1));
            channelAlert.setAiSuggestion("建议在「AI 副驾分析」中对比各渠道客单价与毛利率差异，优先向高毛利渠道倾斜主推套餐与曝光资源。");
        }
        channelAlert.setStatus(0);
        return channelAlert;
    }

    /**
     * 若已接入华为云 MaaS 大模型，一次性打包将本轮告警清单交给大模型生成高度贴合具体菜品与场景的整改建议。
     */
    private void enrichSuggestionsWithMaas(List<AnomalyAlert> alerts) {
        if (alerts == null || alerts.isEmpty() || maasClient == null || !maasClient.isRealMode()) {
            return;
        }
        try {
            String systemPrompt = "你是中小餐饮零售门店的资深经营诊断专家。请根据输入的经营异常列表，为每条异常生成一条具体、差异化、可直接落地的中文经营建议（45~75字）。\n"
                    + "严格要求：\n"
                    + "1. 必须贴合具体商品属性与消费场景（例如：罐装/瓶装啤酒推荐晚市烧烤/硬菜搭售或买三赠一，严禁推荐下午茶；海鲜/牛排侧重定量采购控损耗；主食/凉菜侧重套餐随心配）；\n"
                    + "2. 严禁所有商品套用同一套模板话术；\n"
                    + "3. 仅输出合法纯 JSON 数组，格式为 [{\"idx\":0,\"suggestion\":\"...\"}]，不要输出 Markdown 代码块或任何多余文字。";

            StringBuilder userPrompt = new StringBuilder("待诊断异常列表：\n");
            int limit = Math.min(20, alerts.size());
            for (int i = 0; i < limit; i++) {
                AnomalyAlert a = alerts.get(i);
                userPrompt.append(i)
                        .append(". [").append(a.getAlertType()).append("] ")
                        .append(a.getTargetName()).append("：")
                        .append(a.getDescription()).append("\n");
            }

            Optional<String> reply = maasClient.chat(systemPrompt, userPrompt.toString(), 0.35);
            if (reply.isEmpty()) {
                return;
            }
            String raw = reply.get().trim()
                    .replaceAll("(?s)^```json\\s*", "")
                    .replaceAll("(?s)^```\\s*", "")
                    .replaceAll("(?s)\\s*```$", "")
                    .trim();
            int start = raw.indexOf('[');
            int end = raw.lastIndexOf(']');
            if (start < 0 || end <= start) {
                return;
            }
            JsonNode arr = objectMapper.readTree(raw.substring(start, end + 1));
            if (!arr.isArray()) {
                return;
            }
            for (JsonNode node : arr) {
                if (node == null || !node.has("idx") || !node.has("suggestion")) {
                    continue;
                }
                int idx = node.get("idx").asInt(-1);
                String suggestion = node.get("suggestion").asText("").trim();
                if (idx >= 0 && idx < limit && StringUtils.hasText(suggestion)) {
                    alerts.get(idx).setAiSuggestion(suggestion.length() > 280 ? suggestion.substring(0, 280) : suggestion);
                }
            }
        } catch (Exception ex) {
            log.warn("批量调用华为云 MaaS 生成经营告警建议失败，自动保留分品类本地兜底建议: {}", ex.getMessage());
        }
    }

    private boolean containsLegacyBoilerplate(List<AnomalyAlert> alerts) {
        if (alerts == null || alerts.isEmpty()) {
            return false;
        }
        for (AnomalyAlert alert : alerts) {
            String desc = alert.getDescription() == null ? "" : alert.getDescription();
            String sug = alert.getAiSuggestion() == null ? "" : alert.getAiSuggestion();
            if (desc.contains("且易触发原料临期损耗")
                    || desc.contains("雨天外卖占比抬升")
                    || sug.contains("发起下午茶加价购或社群满减清库存活动")
                    || sug.contains("将外卖畅销单品备货权重提升 15%")) {
                return true;
            }
        }
        return false;
    }

    private String buildCategoryAwareSlowMovingSuggestion(String name, String category) {
        String text = ((name == null ? "" : name) + " " + (category == null ? "" : category)).toLowerCase(Locale.ROOT);
        if (isAlcoholDrink(name, category)) {
            return "罐装/瓶装酒水保质期长、不易临期报损；建议主打晚市与招牌硬菜/烤串绑定“加价购”或“买三赠一”搭售，提升桌均酒水渗透率并优化冷柜陈列位。";
        }
        if (isPackagedSoftDrink(name, category)) {
            return "瓶装/罐装软饮保质期长、无需压减鲜料备货；建议在点餐页设为解辣佐餐“加 5 元换购”或双人/家庭套餐标配饮品，并调整冷柜黄金视线陈列提升顺手点单率。";
        }
        if (containsAny(text, "饭", "白饭", "米饭", "面", "粉", "粥", "馒头", "包", "饼", "饺", "馄饨", "主食")) {
            return "主食类客单低但复购刚需强，建议检查规格与差价设置（如大小碗定价），将其打包进工作日单人/双人套餐，并在「智能备货」中按午晚市客流动态控量防剩餐。";
        }
        if (containsAny(text, "龙虾", "虾", "蟹", "海鱼", "鱼", "生蚝", "鲍鱼", "牛排", "牛肉", "羊腿", "羊排", "海鲜", "烧烤", "烤")) {
            return "高成本海鲜/硬菜备料损耗压力大，建议在「智能备货」中切换为低水位定量采购或按桌现点现配，并在「AI 营销工坊」发起招牌硬菜限时尝鲜券拉动点单率。";
        }
        if (containsAny(text, "咖啡", "拿铁", "美式", "奶茶", "柠檬茶", "果茶", "茶", "甜品", "蛋糕", "提拉米苏", "蛋挞", "面包", "烘焙", "coffee", "tea", "latte", "bakery", "cake")) {
            return "现制茶咖/烘焙甜点保质期短，建议在「智能备货」中立即压减明日半成品备料防临期报损，并在「AI 营销工坊」发起下午茶加价购或第二杯半价快速拉升动销。";
        }
        if (containsAny(text, "凉拌", "沙拉", "菠菜", "西兰花", "蔬菜", "青菜", "汤", "小菜", "小吃", "鸡翅", "薯条", "紫菜")) {
            return "凉菜/汤品/小吃极适合作为点单凑单伴侣，建议设为点餐页“主菜随心配/加 6 元换购”推荐位，同时根据午晚市翻台节奏精简前置切配备料量。";
        }
        return "建议在「智能备货」中参考近 7 日低水位适度压减备料基线以防损耗，并结合「AI 营销工坊」设计主菜组合套餐或会员专属尝鲜价提升菜单曝光与点单转化。";
    }

    private String buildCategoryAwareLowMarginSuggestion(String name, String category) {
        String text = ((name == null ? "" : name) + " " + (category == null ? "" : category)).toLowerCase(Locale.ROOT);
        if (isPackagedDrinkOrAlcohol(name, category)) {
            return "标品酒水饮料售价透明、单品提价空间小，建议复核进货渠道返点政策，同时绑定高毛利热菜组合套餐销售以摊薄综合成本。";
        }
        if (containsAny(text, "龙虾", "虾", "蟹", "鱼", "生蚝", "牛排", "牛肉", "羊腿", "海鲜")) {
            return "高价生鲜/肉类原料占比偏高，建议在「商品成本」中核算标准克重与出品损耗、与供应商重议阶梯采购价，或搭配高毛利饮品主食组成双人宴席套餐拉升综合毛利。";
        }
        if (containsAny(text, "咖啡", "拿铁", "美式", "奶茶", "饮品", "甜品", "烘焙", "coffee", "tea")) {
            return "建议避免对该饮品/甜品单独做低价直降，可通过推出大杯升杯加价、小料加购或“主食+饮品”组合套餐将综合毛利率拉升至 38% 以上。";
        }
        return "建议在「商品成本」中核对原料配方克重与采购进价，适度微调零售价或改为与高毛利招牌菜捆绑组合销售，扭转“卖得多赚得少”局面。";
    }

    private boolean isAlcoholDrink(String name, String category) {
        String text = ((name == null ? "" : name) + " " + (category == null ? "" : category)).toLowerCase(Locale.ROOT);
        return containsAny(text, "啤酒", "红酒", "干红", "白酒", "洋酒", "精酿", "果啤", "清酒", "梅酒", "扎啤",
                "百威", "嘉士伯", "青岛", "雪花", "燕京", "乌苏", "哈尔滨", "喜力", "科罗娜", "酒水", "beer", "wine");
    }

    private boolean isPackagedSoftDrink(String name, String category) {
        String text = ((name == null ? "" : name) + " " + (category == null ? "" : category)).toLowerCase(Locale.ROOT);
        return containsAny(text, "罐装", "瓶装", "听装", "汽水", "可乐", "雪碧", "芬达", "美年达", "苏打水",
                "矿泉水", "纯净水", "北冰洋", "大窑", "冰峰", "露露", "杏仁露", "核桃露", "椰汁", "椰树",
                "王老吉", "加多宝", "凉茶", "豆奶", "维他", "脉动", "红牛", "元气森林", "冰红茶", "饮料", "packaged", "bottle");
    }

    private boolean isPackagedDrinkOrAlcohol(String name, String category) {
        return isAlcoholDrink(name, category) || isPackagedSoftDrink(name, category);
    }

    private boolean containsAny(String text, String... keywords) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        for (String kw : keywords) {
            if (text.contains(kw)) {
                return true;
            }
        }
        return false;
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
        BigDecimal maxAllowedUnit = new BigDecimal("99999.99");
        if (product.getUnitPrice() == null || product.getUnitCost() == null
                || product.getUnitPrice().compareTo(BigDecimal.ZERO) <= 0
                || product.getUnitCost().compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("商品售价必须大于 0 且成本不能为负数");
        }
        if (product.getUnitPrice().compareTo(maxAllowedUnit) > 0
                || product.getUnitCost().compareTo(maxAllowedUnit) > 0) {
            throw new IllegalArgumentException("单品售价或成本上限为 99,999.99 元");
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
            boolean priceChanged = existing.getUnitPrice() == null
                    || existing.getUnitPrice().compareTo(product.getUnitPrice()) != 0;
            boolean costChanged = existing.getUnitCost() == null
                    || existing.getUnitCost().compareTo(product.getUnitCost()) != 0;
            // 若用户执行调价测算（修改售价）或修正单位成本，同步重算当前门店该 SKU 订单营收/成本/毛利，使大屏与告警即时联动
            if (priceChanged) {
                salesOrderMapper.recalculateSkuOrderRevenueAndProfit(
                        storeId, existing.getSkuCode(), product.getUnitPrice(), product.getUnitCost());
            } else if (costChanged) {
                salesOrderMapper.recalculateSkuOrderCosts(storeId, existing.getSkuCode(), product.getUnitCost());
            }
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
        String periodLabel = days == 0 ? "全部周期" : ("近 " + days + " 天");
        md.append("- **统计周期**：").append(kpi.get("startDate")).append(" 至 ").append(kpi.get("endDate"))
                .append("（").append(periodLabel).append("）\n");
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
