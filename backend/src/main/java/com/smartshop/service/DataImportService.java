package com.smartshop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartshop.ai.MaasClient;
import com.smartshop.auth.UserContext;
import com.smartshop.entity.AnomalyAlert;
import com.smartshop.entity.ImportBatch;
import com.smartshop.entity.MarketingCampaign;
import com.smartshop.entity.RestockPlan;
import com.smartshop.entity.SalesOrder;
import com.smartshop.entity.StoreInfo;
import com.smartshop.entity.StoreProduct;
import com.smartshop.mapper.AnomalyAlertMapper;
import com.smartshop.mapper.ImportBatchMapper;
import com.smartshop.mapper.MarketingCampaignMapper;
import com.smartshop.mapper.RestockPlanMapper;
import com.smartshop.mapper.SalesOrderMapper;
import com.smartshop.mapper.StoreInfoMapper;
import com.smartshop.mapper.StoreProductMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Statement;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模块 1：数据接入、AI 异构账单智能识别与零代码自适应清洗引擎（Smart ETL）及按门店隔离的演示数据服务。
 */
@Slf4j
@Service
public class DataImportService {

    private static final int BATCH_SIZE = 500;
    /** 对应数据库 DECIMAL(10,2) 金额列绝对值上限，防止越界金额被静默截断失真。 */
    private static final BigDecimal MAX_MONEY_VALUE = new BigDecimal("99999999.99");
    /** 单笔订单行商品数量合理上限，防止异常脏数字导致总价溢出。 */
    private static final int MAX_ORDER_QUANTITY = 1_000_000;
    private static final Pattern DATE_SAMPLE_PATTERN = Pattern.compile(
            "^(\\d{4}[-/.]\\d{1,2}[-/.]\\d{1,2}|\\d{1,2}[-/.]\\d{1,2}[-/.]\\d{2,4})(\\s+\\d{1,2}:\\d{2}(:\\d{2})?)?$"
    );
    private static final Pattern TIME_SAMPLE_PATTERN = Pattern.compile("^\\d{1,2}:\\d{2}(:\\d{2})?(\\s*[AP]M)?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern HOUR_EXTRACT_PATTERN = Pattern.compile("(\\d{1,2}):\\d{2}");
    private static final Pattern INTEGER_PATTERN = Pattern.compile("^-?\\d+$");
    private static final Pattern DECIMAL_PATTERN = Pattern.compile("^[¥$€£￥]?\\s*-?\\d+(\\.\\d+)?\\s*%?$");

    private static final List<DateTimeFormatter> SUPPORTED_DATE_FORMATTERS = List.of(
            DateTimeFormatter.ofPattern("yyyy-M-d"),
            DateTimeFormatter.ofPattern("yyyy/M/d"),
            DateTimeFormatter.ofPattern("yyyy.M.d"),
            DateTimeFormatter.ofPattern("M/d/yyyy"),
            DateTimeFormatter.ofPattern("M-d-yyyy"),
            DateTimeFormatter.ofPattern("M/d/yy"),
            DateTimeFormatter.ofPattern("M-d-yy")
    );

    private final SalesOrderMapper salesOrderMapper;
    private final StoreProductMapper storeProductMapper;
    private final AnomalyAlertMapper anomalyAlertMapper;
    private final RestockPlanMapper restockPlanMapper;
    private final MarketingCampaignMapper marketingCampaignMapper;
    private final StoreInfoMapper storeInfoMapper;
    private final ImportBatchMapper importBatchMapper;
    private final CacheSupportService cacheSupportService;
    private final JdbcTemplate jdbcTemplate;
    private final MaasClient maasClient;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    /** 按门店 ID 粒度的导入互斥锁（置于编程式事务外层，确保事务提交后才释放锁，避免并发未提交读）。 */
    private final Map<Long, ReentrantLock> storeImportLocks = new ConcurrentHashMap<>();

    @Autowired
    public DataImportService(
            SalesOrderMapper salesOrderMapper,
            StoreProductMapper storeProductMapper,
            AnomalyAlertMapper anomalyAlertMapper,
            RestockPlanMapper restockPlanMapper,
            MarketingCampaignMapper marketingCampaignMapper,
            StoreInfoMapper storeInfoMapper,
            ImportBatchMapper importBatchMapper,
            CacheSupportService cacheSupportService,
            JdbcTemplate jdbcTemplate,
            MaasClient maasClient,
            ObjectMapper objectMapper,
            @Autowired(required = false) TransactionTemplate transactionTemplate) {
        this.salesOrderMapper = salesOrderMapper;
        this.storeProductMapper = storeProductMapper;
        this.anomalyAlertMapper = anomalyAlertMapper;
        this.restockPlanMapper = restockPlanMapper;
        this.marketingCampaignMapper = marketingCampaignMapper;
        this.storeInfoMapper = storeInfoMapper;
        this.importBatchMapper = importBatchMapper;
        this.cacheSupportService = cacheSupportService;
        this.jdbcTemplate = jdbcTemplate;
        this.maasClient = maasClient;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionTemplate;
    }

    /** 便于单元测试直接构造（无 Spring TransactionTemplate 时直接执行）。 */
    public DataImportService(
            SalesOrderMapper salesOrderMapper,
            StoreProductMapper storeProductMapper,
            AnomalyAlertMapper anomalyAlertMapper,
            RestockPlanMapper restockPlanMapper,
            MarketingCampaignMapper marketingCampaignMapper,
            StoreInfoMapper storeInfoMapper,
            ImportBatchMapper importBatchMapper,
            CacheSupportService cacheSupportService,
            JdbcTemplate jdbcTemplate,
            MaasClient maasClient,
            ObjectMapper objectMapper) {
        this(salesOrderMapper, storeProductMapper, anomalyAlertMapper, restockPlanMapper, marketingCampaignMapper,
                storeInfoMapper, importBatchMapper, cacheSupportService, jdbcTemplate, maasClient, objectMapper, null);
    }

    private <T> T executeInTransaction(Supplier<T> action) {
        if (transactionTemplate == null) {
            return action.get();
        }
        return transactionTemplate.execute(status -> action.get());
    }

    /**
     * 解析并清洗上传的 POS/外卖订单 CSV 文件，仅写入当前门店（store_id），并在数据库层原子幂等去重。
     */
    public Map<String, Object> importCsv(MultipartFile file) {
        Long storeId = UserContext.getStoreId();
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请先选择要上传的 CSV 文件");
        }
        ReentrantLock storeLock = storeImportLocks.computeIfAbsent(storeId, k -> new ReentrantLock());
        storeLock.lock();
        try {
            return executeInTransaction(() -> doImportCsv(storeId, file));
        } finally {
            storeLock.unlock();
        }
    }

    private Map<String, Object> doImportCsv(Long storeId, MultipartFile file) {
        // 加载当前门店商品主数据用于自动补全成本/品名
        Map<String, StoreProduct> productMap = new HashMap<>();
        for (StoreProduct p : storeProductMapper.selectList(
                new LambdaQueryWrapper<StoreProduct>().eq(StoreProduct::getStoreId, storeId))) {
            productMap.put(p.getSkuCode(), p);
        }

        // 加载当前门店已有指纹用于预过滤，最终仍由数据库唯一索引 uk_store_row_fp 原子兜底
        Set<String> existingRowFingerprints = new HashSet<>();
        Map<String, Integer> existingLegacyFingerprintCounts = new HashMap<>();
        loadExistingOrderFingerprints(storeId, existingRowFingerprints, existingLegacyFingerprintCounts);

        int totalRows = 0;
        int importedRows = 0;
        int skippedRows = 0;
        int duplicateSkippedRows = 0;
        int repairedRows = 0;
        int newSkuCount = 0;
        LocalDate minDate = null;
        LocalDate maxDate = null;
        Map<String, Integer> batchBaseKeySeq = new HashMap<>();
        Map<String, Integer> autoOrderSeqCounter = new HashMap<>();
        Map<String, StoreProduct> pendingNewProducts = new LinkedHashMap<>();
        List<SalesOrder> parsedOrders = new ArrayList<>();
        List<String> errorSamples = new ArrayList<>();

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            boolean isFirstLine = true;
            while ((line = reader.readLine()) != null) {
                if (isFirstLine) {
                    line = line.replace("\uFEFF", "");
                    isFirstLine = false;
                    if (line.toLowerCase().contains("order_no") || line.contains("订单")) {
                        continue;
                    }
                }
                if (!StringUtils.hasText(line)) {
                    continue;
                }
                totalRows++;
                String[] cols = line.split(",", -1);
                if (cols.length < 7) {
                    skippedRows++;
                    if (errorSamples.size() < 5) {
                        errorSamples.add("第 " + totalRows + " 行字段数不足，已跳过");
                    }
                    continue;
                }

                try {
                    String orderNo = cols[0].trim();
                    LocalDate saleDate = LocalDate.parse(cols[1].trim());
                    int saleHour = Math.max(0, Math.min(23, Integer.parseInt(cols[2].trim())));
                    String channel = StringUtils.hasText(cols[3]) ? cols[3].trim() : "堂食";
                    String skuCode = cols[4].trim();
                    String productName = cols[5].trim();
                    int qty = Integer.parseInt(cols[6].trim());

                    if (qty <= 0 || qty > MAX_ORDER_QUANTITY || !StringUtils.hasText(skuCode)) {
                        skippedRows++;
                        if (errorSamples.size() < 5) {
                            errorSamples.add("第 " + totalRows + " 行销量非法/越界或 SKU 为空，已过滤");
                        }
                        continue;
                    }

                    StoreProduct matchedProduct = productMap.get(skuCode);
                    if (!StringUtils.hasText(productName) && matchedProduct != null) {
                        productName = matchedProduct.getProductName();
                        repairedRows++;
                    }
                    String resolvedName = StringUtils.hasText(productName) ? productName : skuCode;

                    BigDecimal revenue;
                    if (cols.length > 7 && StringUtils.hasText(cols[7])) {
                        revenue = new BigDecimal(cols[7].trim()).setScale(2, RoundingMode.HALF_UP);
                    } else if (matchedProduct != null) {
                        revenue = matchedProduct.getUnitPrice().multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP);
                        repairedRows++;
                    } else {
                        skippedRows++;
                        continue;
                    }

                    BigDecimal costAmount;
                    if (cols.length > 8 && StringUtils.hasText(cols[8])) {
                        costAmount = new BigDecimal(cols[8].trim()).setScale(2, RoundingMode.HALF_UP);
                    } else if (matchedProduct != null) {
                        costAmount = matchedProduct.getUnitCost().multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP);
                        repairedRows++;
                    } else {
                        costAmount = revenue.multiply(BigDecimal.valueOf(0.45)).setScale(2, RoundingMode.HALF_UP);
                        repairedRows++;
                    }

                    BigDecimal profit = revenue.subtract(costAmount).setScale(2, RoundingMode.HALF_UP);
                    BigDecimal unitPrice = revenue.divide(BigDecimal.valueOf(qty), 2, RoundingMode.HALF_UP);
                    BigDecimal unitCost = costAmount.divide(BigDecimal.valueOf(qty), 2, RoundingMode.HALF_UP);
                    if (revenue.compareTo(BigDecimal.ZERO) <= 0
                            || !isMoneyWithinRange(revenue, false)
                            || !isMoneyWithinRange(costAmount, false)
                            || !isMoneyWithinRange(profit, true)
                            || !isMoneyWithinRange(unitPrice, false)
                            || !isMoneyWithinRange(unitCost, false)) {
                        skippedRows++;
                        addErrorSample(errorSamples, "第 " + totalRows + " 行金额或成本超出允许范围（上限 99,999,999.99），已过滤");
                        continue;
                    }

                    if (!StringUtils.hasText(orderNo)) {
                        String key = saleDate + "|" + saleHour + "|" + channel + "|" + skuCode + "|" + qty + "|" + revenue.toPlainString();
                        int seq = autoOrderSeqCounter.merge(key, 1, Integer::sum);
                        orderNo = "CSV" + storeId + "-" + Integer.toHexString((key + "#" + seq).hashCode()).toUpperCase(Locale.ROOT);
                    }

                    // 计算包含原始业务日期的稳定行指纹，不同日期复用小票号绝不漏单
                    String baseKey = buildOrderBaseKey(saleDate, orderNo, skuCode, saleHour, channel, qty, revenue);
                    int seqInBatch = batchBaseKeySeq.merge(baseKey, 1, Integer::sum);
                    String rowFingerprint = buildStableRowFingerprint(baseKey, seqInBatch);
                    if (existingRowFingerprints.contains(rowFingerprint)
                            || seqInBatch <= existingLegacyFingerprintCounts.getOrDefault(baseKey, 0)) {
                        duplicateSkippedRows++;
                        skippedRows++;
                        addErrorSample(errorSamples, "订单 " + orderNo + "（" + resolvedName + "）已存在，已自动幂等去重");
                        continue;
                    }

                    if (matchedProduct == null && !pendingNewProducts.containsKey(skuCode)) {
                        StoreProduct autoProduct = new StoreProduct();
                        autoProduct.setStoreId(storeId);
                        autoProduct.setSkuCode(skuCode);
                        autoProduct.setProductName(resolvedName);
                        autoProduct.setCategory("招牌单品");
                        autoProduct.setUnitPrice(revenue.divide(BigDecimal.valueOf(qty), 2, RoundingMode.HALF_UP));
                        autoProduct.setUnitCost(costAmount.divide(BigDecimal.valueOf(qty), 2, RoundingMode.HALF_UP));
                        autoProduct.setShelfLifeDays(2);
                        autoProduct.setStatus(1);
                        pendingNewProducts.put(skuCode, autoProduct);
                    }

                    String weather = (cols.length > 9 && StringUtils.hasText(cols[9])) ? cols[9].trim() : "晴";
                    DayOfWeek dow = saleDate.getDayOfWeek();
                    int isWeekend = (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) ? 1 : 0;

                    if (minDate == null || saleDate.isBefore(minDate)) {
                        minDate = saleDate;
                    }
                    if (maxDate == null || saleDate.isAfter(maxDate)) {
                        maxDate = saleDate;
                    }

                    SalesOrder order = new SalesOrder();
                    order.setStoreId(storeId);
                    order.setOrderNo(orderNo);
                    order.setSaleDate(saleDate);
                    order.setSaleHour(saleHour);
                    order.setChannel(channel);
                    order.setSkuCode(skuCode);
                    order.setProductName(resolvedName);
                    order.setQuantity(qty);
                    order.setRevenue(revenue);
                    order.setCostAmount(costAmount);
                    order.setProfit(revenue.subtract(costAmount).setScale(2, RoundingMode.HALF_UP));
                    order.setWeather(weather);
                    order.setIsWeekend(isWeekend);
                    order.setRowFingerprint(rowFingerprint);

                    parsedOrders.add(order);
                } catch (Exception rowEx) {
                    skippedRows++;
                    if (errorSamples.size() < 5) {
                        errorSamples.add("第 " + totalRows + " 行解析失败: " + rowEx.getMessage());
                    }
                }
            }
        } catch (Exception ex) {
            throw new IllegalArgumentException("读取 CSV 文件失败: " + ex.getMessage());
        }

        String alignedDateRange = (minDate != null && maxDate != null) ? (minDate + " 至 " + maxDate) : "";
        Long batchId = null;
        if (!parsedOrders.isEmpty()) {
            String rawFileName = StringUtils.hasText(file.getOriginalFilename()) ? file.getOriginalFilename() : "POS流水.csv";
            ImportBatch batch = createImportBatchRecord(
                    storeId, rawFileName, "CSV", totalRows, parsedOrders.size(), 0, alignedDateRange);
            batchId = batch.getId();

            List<Object[]> orderArgs = new ArrayList<>(parsedOrders.size());
            Set<String> insertedSkuCandidates = new HashSet<>();
            for (SalesOrder order : parsedOrders) {
                insertedSkuCandidates.add(order.getSkuCode());
                orderArgs.add(new Object[]{
                        storeId, batchId, order.getOrderNo(), order.getSaleDate(), order.getSaleHour(),
                        order.getChannel(), order.getSkuCode(), order.getProductName(), order.getQuantity(),
                        order.getRevenue(), order.getCostAmount(), order.getProfit(), order.getWeather(),
                        order.getIsWeekend(), order.getRowFingerprint()
                });
            }

            int actualInserted = batchInsertOrdersAtomically(storeId, batchId, orderArgs);
            int dbDuplicateSkipped = Math.max(0, parsedOrders.size() - actualInserted);
            duplicateSkippedRows += dbDuplicateSkipped;
            skippedRows += dbDuplicateSkipped;
            importedRows = actualInserted;

            if (actualInserted == 0) {
                if (importBatchMapper != null && batchId != null) {
                    importBatchMapper.deleteById(batchId);
                }
                batchId = null;
            } else {
                newSkuCount = insertPendingNewProducts(pendingNewProducts, insertedSkuCandidates);
                if (importBatchMapper != null && batchId != null) {
                    batch.setImportedRows(actualInserted);
                    batch.setNewSkuCount(newSkuCount);
                    importBatchMapper.updateById(batch);
                }
                cacheSupportService.clearDashboardCache(storeId);
                anomalyAlertMapper.delete(new LambdaQueryWrapper<AnomalyAlert>()
                        .eq(AnomalyAlert::getStoreId, storeId)
                        .eq(AnomalyAlert::getStatus, 0));
            }
        }

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("batchId", batchId);
        report.put("fileName", file.getOriginalFilename());
        report.put("totalRows", totalRows);
        report.put("importedRows", importedRows);
        report.put("newSkuCount", newSkuCount);
        report.put("repairedRows", repairedRows);
        report.put("duplicateSkippedRows", duplicateSkippedRows);
        report.put("skippedRows", skippedRows);
        report.put("alignedDateRange", alignedDateRange);
        report.put("errorSamples", errorSamples);
        return report;
    }

    /**
     * 仅重置当前门店的 30 天脱敏示例数据（保护真实导入流水与其他门店数据不被破坏）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> initDemoData() {
        return initDemoData(false);
    }

    /**
     * 仅重置当前门店的 30 天脱敏示例数据；若检测到真实导入流水或自定义商品则保护拦截。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> initDemoData(boolean forceOverwrite) {
        Long storeId = UserContext.getStoreId();
        assertNoRealSalesOrders(storeId);
        assertNoCustomProducts(storeId, forceOverwrite);

        StoreInfo store = storeInfoMapper.selectById(storeId);
        String industryType = (store != null && StringUtils.hasText(store.getIndustryType()))
                ? store.getIndustryType()
                : "轻食餐吧";
        return seedStoreDemoData(storeId, industryType);
    }

    /** 预置演示商品编码集合（用于识别用户是否手动新增了自定义商品）。 */
    private static final Set<String> BUILTIN_DEMO_SKUS = Set.of(
            "SKU001", "SKU002", "SKU003", "SKU004", "SKU005", "SKU006", "SKU007",
            "SKU008", "SKU009", "SKU010", "SKU011", "SKU012", "SKU013",
            "TEA001", "TEA002", "TEA003", "TEA004", "TEA005", "TEA006", "TEA007", "TEA008"
    );

    private void assertNoCustomProducts(Long storeId, boolean forceOverwrite) {
        if (forceOverwrite) {
            return;
        }
        List<StoreProduct> existingProducts = storeProductMapper.selectList(
                new LambdaQueryWrapper<StoreProduct>().eq(StoreProduct::getStoreId, storeId));
        long customCount = existingProducts.stream()
                .filter(p -> p.getSkuCode() == null || !BUILTIN_DEMO_SKUS.contains(p.getSkuCode().trim().toUpperCase(Locale.ROOT)))
                .count();
        if (customCount > 0L) {
            throw new IllegalArgumentException(
                    "检测到当前门店维护了 " + customCount + " 个自定义商品档案，为防止误删已拦截演示数据重置。"
                            + "如需强制覆盖，请传入 forceOverwrite=true 确认操作。");
        }
    }

    /**
     * 校验指定门店不存在真实导入流水（演示流水统一以 {@code S<storeId>-} 开头），防止真实经营数据被误删。
     */
    private void assertNoRealSalesOrders(Long storeId) {
        String demoPrefix = "S" + storeId + "-";
        Long realOrderCount = salesOrderMapper.selectCount(
                new LambdaQueryWrapper<SalesOrder>()
                        .eq(SalesOrder::getStoreId, storeId)
                        .notLikeRight(SalesOrder::getOrderNo, demoPrefix)
        );
        if (realOrderCount != null && realOrderCount > 0L) {
            throw new IllegalArgumentException(
                    "检测到当前门店包含 " + realOrderCount + " 条真实导入订单流水，为保障经营数据安全，已禁止执行演示数据重置。"
                            + "如需体验演示数据，请在「个人与门店设置」中新建独立演示门店。");
        }
    }

    /**
     * 为指定门店清空并灌入 30 天贴合业态的脱敏示例数据（含低毛利与滞销埋点）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> seedStoreDemoData(Long storeId, String industryType) {
        assertNoRealSalesOrders(storeId);
        long startMs = System.currentTimeMillis();

        // 1. 仅清理当前门店业务表数据，不影响其他门店，并将历史有效批次标记为已失效
        salesOrderMapper.delete(new LambdaQueryWrapper<SalesOrder>().eq(SalesOrder::getStoreId, storeId));
        storeProductMapper.delete(new LambdaQueryWrapper<StoreProduct>().eq(StoreProduct::getStoreId, storeId));
        anomalyAlertMapper.delete(new LambdaQueryWrapper<AnomalyAlert>().eq(AnomalyAlert::getStoreId, storeId));
        restockPlanMapper.delete(new LambdaQueryWrapper<RestockPlan>().eq(RestockPlan::getStoreId, storeId));
        marketingCampaignMapper.delete(new LambdaQueryWrapper<MarketingCampaign>().eq(MarketingCampaign::getStoreId, storeId));
        markStoreActiveBatchesRolledBack(storeId);

        // 2. 按业态选择对应的商品矩阵与订单密度
        boolean isTeaCafe = industryType != null && (industryType.contains("茶") || industryType.contains("咖"));
        List<StoreProduct> products = isTeaCafe ? buildTeaCafeProducts(storeId) : buildRestaurantProducts(storeId);
        for (StoreProduct p : products) {
            storeProductMapper.insert(p);
        }

        // 3. 创建导入批次审计记录，并批量生成关联 batch_id 的 30 天差异化订单流水
        LocalDate today = LocalDate.now();
        String dateRange = today.minusDays(29) + " 至 " + today;
        String demoSourceName = "30天脱敏门店示例集（" + (isTeaCafe ? "现制茶饮" : "轻食餐吧") + "）";
        List<Object[]> rawOrderRows = generate30DaysOrderBatch(storeId, products, isTeaCafe);
        ImportBatch batch = createImportBatchRecord(
                storeId, demoSourceName, "DEMO", rawOrderRows.size(), rawOrderRows.size(), products.size(), dateRange);
        Long batchId = batch.getId();

        List<Object[]> batchArgs = new ArrayList<>(rawOrderRows.size());
        for (Object[] row : rawOrderRows) {
            batchArgs.add(prependBatchIdAfterStoreId(row, batchId));
        }

        jdbcTemplate.batchUpdate(
                "INSERT INTO sales_order (store_id, batch_id, order_no, sale_date, sale_hour, channel, sku_code, product_name, "
                        + "quantity, revenue, cost_amount, profit, weather, is_weekend) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                batchArgs
        );

        cacheSupportService.clearDashboardCache(storeId);

        long costMs = System.currentTimeMillis() - startMs;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("batchId", batchId);
        result.put("storeId", storeId);
        result.put("productCount", products.size());
        result.put("orderCount", batchArgs.size());
        result.put("elapsedMs", costMs);
        result.put("message", String.format("已为当前门店重置 30 天脱敏数据集：共 %d 个 SKU、%d 条订单流水（耗时 %d ms）",
                products.size(), batchArgs.size(), costMs));
        return result;
    }

    /**
     * 生成可下载的标准 CSV 导入模板内容（含 3 条示例行）。
     */
    public String buildCsvTemplate() {
        LocalDate today = LocalDate.now();
        return "order_no,sale_date,sale_hour,channel,sku_code,product_name,quantity,revenue,cost_amount,weather\n"
                + "SO_CSV_001," + today + ",12,堂食,SKU001,招牌红烧牛肉面,2,44.00,18.00,晴\n"
                + "SO_CSV_002," + today + ",13,美团外卖,SKU005,手作柠檬茶,3,36.00,10.80,雨\n"
                + "SO_CSV_003," + today + ",18,饿了么,SKU012,牛肉面欢享套餐,1,28.00,11.00,雨\n";
    }

    private List<StoreProduct> buildRestaurantProducts(Long storeId) {
        return List.of(
                createProduct(storeId, "SKU001", "招牌红烧牛肉面", "招牌主食", "22.00", "9.00", 1),
                createProduct(storeId, "SKU002", "老坛酸菜肉丝面", "招牌主食", "18.00", "7.20", 1),
                createProduct(storeId, "SKU003", "台式卤肉饭", "招牌主食", "16.00", "6.40", 1),
                createProduct(storeId, "SKU004", "黄金蛋炒饭", "招牌主食", "15.00", "5.50", 1),
                createProduct(storeId, "SKU005", "手作柠檬茶", "现制饮品", "12.00", "3.60", 1),
                createProduct(storeId, "SKU006", "珍珠奶茶", "现制饮品", "13.00", "4.20", 1),
                createProduct(storeId, "SKU007", "鲜榨橙汁", "现制饮品", "15.00", "11.50", 1),
                createProduct(storeId, "SKU008", "燕麦拿铁", "现制饮品", "18.00", "6.80", 1),
                createProduct(storeId, "SKU009", "现炸鸡米花", "小吃甜品", "9.00", "3.00", 1),
                createProduct(storeId, "SKU010", "脆皮鸡翅", "小吃甜品", "8.00", "6.50", 1),
                createProduct(storeId, "SKU011", "提拉米苏", "小吃甜品", "12.00", "4.50", 2),
                createProduct(storeId, "SKU012", "牛肉面欢享套餐", "套餐", "28.00", "11.00", 1),
                createProduct(storeId, "SKU013", "双人欢聚套餐", "套餐", "58.00", "24.50", 1)
        );
    }

    private List<StoreProduct> buildTeaCafeProducts(Long storeId) {
        return List.of(
                createProduct(storeId, "TEA001", "生椰冰拿铁", "精品咖啡", "19.00", "5.80", 1),
                createProduct(storeId, "TEA002", "桂花乌龙轻乳茶", "现制茶饮", "16.00", "4.50", 1),
                createProduct(storeId, "TEA003", "冷萃美式咖啡", "精品咖啡", "15.00", "3.60", 1),
                createProduct(storeId, "TEA004", "鲜果满杯杨枝甘露", "现制茶饮", "22.00", "16.80", 1),
                createProduct(storeId, "TEA005", "海盐芝士厚乳拿铁", "精品咖啡", "21.00", "6.90", 1),
                createProduct(storeId, "TEA006", "巴斯克焦香芝士", "烘焙甜点", "24.00", "8.80", 2),
                createProduct(storeId, "TEA007", "现烤黄油牛角包", "烘焙甜点", "14.00", "6.20", 1),
                createProduct(storeId, "TEA008", "抹茶千层蛋糕", "烘焙甜点", "26.00", "10.50", 2)
        );
    }

    private StoreProduct createProduct(Long storeId, String sku, String name, String cat, String price, String cost, int shelf) {
        StoreProduct p = new StoreProduct();
        p.setStoreId(storeId);
        p.setSkuCode(sku);
        p.setProductName(name);
        p.setCategory(cat);
        p.setUnitPrice(new BigDecimal(price));
        p.setUnitCost(new BigDecimal(cost));
        p.setShelfLifeDays(shelf);
        p.setStatus(1);
        return p;
    }

    private List<Object[]> generate30DaysOrderBatch(Long storeId, List<StoreProduct> products, boolean isTeaCafe) {
        List<Object[]> batch = new ArrayList<>();
        Random random = new Random(storeId * 7919L + 2026L);
        LocalDate today = LocalDate.now();

        for (int off = 29; off >= 0; off--) {
            LocalDate date = today.minusDays(off);
            DayOfWeek dow = date.getDayOfWeek();
            int isWeekend = (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) ? 1 : 0;
            String weather;
            if (off == 4 || off == 9 || off == 15 || off == 21 || off == 27) {
                weather = "雨";
            } else if (off % 10 == 7 || off % 10 == 8) {
                weather = "阴";
            } else if (off % 10 == 9) {
                weather = "降温";
            } else {
                weather = "晴";
            }

            int baseCnt = isTeaCafe ? (isWeekend == 1 ? 36 : 24) : (isWeekend == 1 ? 74 : 49);
            int dailyCnt = (int) Math.round(baseCnt * (0.85 + 0.30 * random.nextDouble()) * ("雨".equals(weather) ? 0.95 : 1.0));

            for (int n = 1; n <= dailyCnt; n++) {
                StoreProduct picked = pickProduct(products, random, off <= 6, isTeaCafe);
                int hour = pickHour(random, isTeaCafe);
                String channel = pickChannel(random, weather, isTeaCafe);
                int qty = random.nextDouble() < 0.65 ? 1 : (random.nextDouble() < 0.85 ? 2 : 3);

                BigDecimal revenue = picked.getUnitPrice().multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP);
                BigDecimal cost = picked.getUnitCost().multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP);
                BigDecimal profit = revenue.subtract(cost).setScale(2, RoundingMode.HALF_UP);
                String orderNo = String.format("S%d-%s%03d", storeId, date.toString().replace("-", ""), n);

                batch.add(new Object[]{
                        storeId, orderNo, date, hour, channel,
                        picked.getSkuCode(), picked.getProductName(),
                        qty, revenue, cost, profit, weather, isWeekend
                });
            }
        }
        return batch;
    }

    private StoreProduct pickProduct(List<StoreProduct> products, Random random, boolean recent7, boolean isTeaCafe) {
        double r = random.nextDouble();
        if (isTeaCafe) {
            if (r < 0.24) return products.get(0);
            if (r < 0.44) return products.get(1);
            if (r < 0.58) return products.get(2);
            if (r < 0.67) return products.get(3);
            if (r < 0.80) return products.get(4);
            if (r < 0.90) return products.get(5);
            if (r < 0.97) return products.get(6);
            return recent7 ? products.get(0) : products.get(7);
        }
        if (r < 0.15) return products.get(0);
        if (r < 0.27) return products.get(1);
        if (r < 0.38) return products.get(2);
        if (r < 0.48) return products.get(3);
        if (r < 0.58) return products.get(4);
        if (r < 0.69) return products.get(5);
        if (r < 0.72) return products.get(6);
        if (r < 0.78) return products.get(7);
        if (r < 0.85) return products.get(8);
        if (r < 0.88) return products.get(9);
        if (r < 0.90) return recent7 ? products.get(11) : products.get(10);
        if (r < 0.96) return products.get(11);
        return products.get(12);
    }

    private int pickHour(Random random, boolean isTeaCafe) {
        double r = random.nextDouble();
        if (isTeaCafe) {
            int[] hours = {9, 10, 14, 15, 16, 17, 19, 20};
            return hours[Math.min(hours.length - 1, (int) (r * hours.length))];
        }
        if (r < 0.35) return 11 + random.nextInt(3);
        if (r < 0.66) return 17 + random.nextInt(3);
        if (r < 0.85) return 14 + random.nextInt(3);
        return 9 + random.nextInt(12);
    }

    private String pickChannel(Random random, String weather, boolean isTeaCafe) {
        double r = random.nextDouble();
        if (isTeaCafe) {
            if (r < 0.36) return "小程序";
            if (r < 0.64) return "堂食";
            if (r < 0.85) return "美团外卖";
            return "饿了么";
        }
        if ("雨".equals(weather)) {
            if (r < 0.40) return "堂食";
            if (r < 0.70) return "美团外卖";
            if (r < 0.92) return "饿了么";
            return "小程序";
        }
        if (r < 0.55) return "堂食";
        if (r < 0.80) return "美团外卖";
        if (r < 0.95) return "饿了么";
        return "小程序";
    }

    // ============================================================
    // AI 异构账单智能识别与零代码自适应清洗引擎（AI Smart ETL）
    // ============================================================

    private record TargetFieldSpec(String key, String label, boolean required, String autoDeriveHint) {
    }

    private static final List<TargetFieldSpec> TARGET_FIELD_SPECS = List.of(
            new TargetFieldSpec("orderNo", "订单编号", false, "未映射时自动生成唯一流水单号"),
            new TargetFieldSpec("saleDate", "销售日期", true, "必填，支持多种中英文及时间戳日期格式"),
            new TargetFieldSpec("saleHour", "销售时段/时间", false, "支持从 07:06:11 自动提取小时，缺省默认 12 点"),
            new TargetFieldSpec("channel", "销售渠道/门店位置", false, "未映射时默认归类为「堂食」"),
            new TargetFieldSpec("skuCode", "商品编码 (SKU)", false, "未映射时按商品名称自动生成稳定 SKU 编码"),
            new TargetFieldSpec("productName", "商品名称", true, "必填，用于菜品盈利矩阵与 AI 经营归因"),
            new TargetFieldSpec("category", "商品品类", false, "未映射时默认归类为「招牌单品」"),
            new TargetFieldSpec("quantity", "销售数量", true, "必填，自动过滤 <= 0 的异常脏数据行"),
            new TargetFieldSpec("revenue", "实收金额 (营收)", false, "与「商品单价」二选一；缺省时按 单价×数量 自动推导"),
            new TargetFieldSpec("unitPrice", "商品单价", false, "用于自动推导实收金额及新 SKU 建档单价"),
            new TargetFieldSpec("costAmount", "成本金额", false, "缺省时按商品品类行业参考成本率智能估算"),
            new TargetFieldSpec("weather", "当日天气", false, "未映射时默认按「晴」处理")
    );

    /**
     * AI 智能表头识别与字段映射（优先华为云 MaaS，未配置 Key 或异常时无缝降级至多语言启发式语义引擎）。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> inferMapping(Map<String, Object> req) {
        String fileName = req == null ? "" : String.valueOf(req.getOrDefault("fileName", "")).trim();
        List<String> headers = extractStringList(req == null ? null : req.get("headers"));
        if (headers.isEmpty()) {
            throw new IllegalArgumentException("未检测到有效表头列，请检查上传文件格式");
        }
        List<List<String>> sampleRows = extractSampleRows(req == null ? null : req.get("sampleRows"));

        Map<String, List<String>> columnSamples = new LinkedHashMap<>();
        for (int i = 0; i < headers.size(); i++) {
            List<String> samples = new ArrayList<>();
            for (List<String> row : sampleRows) {
                if (i < row.size() && StringUtils.hasText(row.get(i))) {
                    samples.add(row.get(i).trim());
                }
            }
            columnSamples.put(headers.get(i), samples);
        }

        // 1. 先计算启发式映射（既作兜底，也可用于校验与置信度补全）
        Map<String, MatchCandidate> ruleMatches = inferByHeuristicEngine(headers, columnSamples);
        Map<String, MatchCandidate> finalMatches = new LinkedHashMap<>(ruleMatches);
        String engineMode = "RULE_ENGINE";

        // 2. 若已配置华为云 MaaS API Key，优先使用大模型进行语义推理
        if (maasClient.isRealMode()) {
            Optional<Map<String, String>> maasMapping = inferByMaas(fileName, headers, sampleRows);
            if (maasMapping.isPresent() && !maasMapping.get().isEmpty()) {
                Set<String> validHeaderSet = new HashSet<>(headers);
                Set<String> usedCols = new HashSet<>();
                Map<String, MatchCandidate> maasResolved = new LinkedHashMap<>();
                for (TargetFieldSpec spec : TARGET_FIELD_SPECS) {
                    String col = maasMapping.get().get(spec.key());
                    if (StringUtils.hasText(col) && validHeaderSet.contains(col) && !usedCols.contains(col)) {
                        maasResolved.put(spec.key(), new MatchCandidate(spec.key(), col, 96));
                        usedCols.add(col);
                    }
                }
                // 确保核心必填字段被有效覆盖后采用 MaaS 结果，缺失字段由启发式引擎补全
                if (maasResolved.containsKey("saleDate") && maasResolved.containsKey("productName")) {
                    for (Map.Entry<String, MatchCandidate> entry : ruleMatches.entrySet()) {
                        if (!maasResolved.containsKey(entry.getKey()) && !usedCols.contains(entry.getValue().sourceColumn)) {
                            maasResolved.put(entry.getKey(), entry.getValue());
                            usedCols.add(entry.getValue().sourceColumn);
                        }
                    }
                    finalMatches = maasResolved;
                    engineMode = "REAL_MAAS";
                }
            }
        }

        // 3. 组装返回结构与智能补全说明
        Map<String, String> mappingOut = new LinkedHashMap<>();
        List<Map<String, Object>> fieldItems = new ArrayList<>();
        for (TargetFieldSpec spec : TARGET_FIELD_SPECS) {
            MatchCandidate match = finalMatches.get(spec.key());
            String sourceCol = match == null ? "" : match.sourceColumn;
            int confidence = match == null ? 0 : match.confidence;
            mappingOut.put(spec.key(), sourceCol);

            List<String> samples = StringUtils.hasText(sourceCol)
                    ? columnSamples.getOrDefault(sourceCol, List.of())
                    : List.of();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("fieldKey", spec.key());
            item.put("label", spec.label());
            item.put("required", spec.required());
            item.put("sourceColumn", sourceCol);
            item.put("confidence", confidence);
            item.put("sampleValues", samples.subList(0, Math.min(3, samples.size())));
            item.put("autoDeriveHint", spec.autoDeriveHint());
            fieldItems.add(item);
        }

        List<String> autoFillNotes = buildAutoFillNotes(mappingOut);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("engineMode", engineMode);
        response.put("fileName", fileName);
        response.put("headers", headers);
        response.put("fields", fieldItems);
        response.put("mapping", mappingOut);
        response.put("autoFillNotes", autoFillNotes);
        return response;
    }

    /**
     * 按用户确认的字段映射批量清洗、自动建档新 SKU 并高性能入库至当前登录门店（严格多租户隔离）。
     *
     * <p>并发安全：门店级互斥锁置于编程式事务外层（事务提交后才释放锁），同时在数据库层通过
     * {@code UNIQUE KEY uk_store_row_fp (store_id, row_fingerprint)} + {@code INSERT IGNORE}
     * 兜底原子去重，彻底杜绝并发重复记账。</p>
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> importMappedData(Map<String, Object> req) {
        Long storeId = UserContext.getStoreId();
        ReentrantLock storeLock = storeImportLocks.computeIfAbsent(storeId, k -> new ReentrantLock());
        storeLock.lock();
        try {
            return executeInTransaction(() -> doImportMappedData(storeId, req));
        } finally {
            storeLock.unlock();
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> doImportMappedData(Long storeId, Map<String, Object> req) {
        long startMs = System.currentTimeMillis();

        if (req == null) {
            throw new IllegalArgumentException("导入请求体不能为空");
        }
        String fileName = String.valueOf(req.getOrDefault("fileName", "异构账单.xlsx")).trim();
        Map<String, String> mapping = extractStringMap(req.get("mapping"));
        Map<String, Object> options = req.get("options") instanceof Map<?, ?> m
                ? (Map<String, Object>) m
                : Collections.emptyMap();
        List<Map<String, Object>> rows = req.get("rows") instanceof List<?> list
                ? (List<Map<String, Object>>) list
                : Collections.emptyList();

        if (rows.isEmpty()) {
            throw new IllegalArgumentException("未检测到待导入的数据行，请重新选择文件或调整导入规模");
        }

        // 1. 校验核心必填映射
        String saleDateCol = mapping.getOrDefault("saleDate", "").trim();
        String productNameCol = mapping.getOrDefault("productName", "").trim();
        String quantityCol = mapping.getOrDefault("quantity", "").trim();
        String revenueCol = mapping.getOrDefault("revenue", "").trim();
        String unitPriceCol = mapping.getOrDefault("unitPrice", "").trim();
        if (!StringUtils.hasText(saleDateCol) || !StringUtils.hasText(productNameCol) || !StringUtils.hasText(quantityCol)) {
            throw new IllegalArgumentException("请至少完成「销售日期」「商品名称」「销售数量」三项必填字段映射");
        }
        if (!StringUtils.hasText(revenueCol) && !StringUtils.hasText(unitPriceCol)) {
            throw new IllegalArgumentException("「实收金额」与「商品单价」至少需要映射其中一项，以便计算订单营收");
        }

        String orderNoCol = mapping.getOrDefault("orderNo", "").trim();
        String saleHourCol = mapping.getOrDefault("saleHour", "").trim();
        String channelCol = mapping.getOrDefault("channel", "").trim();
        String skuCodeCol = mapping.getOrDefault("skuCode", "").trim();
        String categoryCol = mapping.getOrDefault("category", "").trim();
        String costAmountCol = mapping.getOrDefault("costAmount", "").trim();
        String weatherCol = mapping.getOrDefault("weather", "").trim();

        boolean alignDatesToRecent = parseBoolean(options.get("alignDatesToRecent"), true);
        boolean clearExisting = parseBoolean(options.get("clearExisting"), false);
        double defaultCostRatePct = parseDouble(options.get("defaultCostRatePct"), 42.0);
        if (defaultCostRatePct < 5.0 || defaultCostRatePct > 90.0) {
            defaultCostRatePct = 42.0;
        }

        String costMode = String.valueOf(options.getOrDefault("costMode", "auto")).trim().toLowerCase(Locale.ROOT);
        boolean costColIsUnitCost = switch (costMode) {
            case "unit" -> true;
            case "total" -> false;
            default -> isUnitCostColumn(costAmountCol);
        };

        // 2. 加载当前门店已有商品主数据与已有订单稳定指纹（仅当前 storeId）
        Map<String, StoreProduct> existingProducts = new HashMap<>();
        Set<String> existingRowFingerprints = new HashSet<>();
        Map<String, Integer> existingLegacyFingerprintCounts = new HashMap<>();
        if (!clearExisting) {
            for (StoreProduct p : storeProductMapper.selectList(
                    new LambdaQueryWrapper<StoreProduct>().eq(StoreProduct::getStoreId, storeId))) {
                existingProducts.put(p.getSkuCode(), p);
            }
            loadExistingOrderFingerprints(storeId, existingRowFingerprints, existingLegacyFingerprintCounts);
        }

        // 3. 第一遍清洗转换：过滤脏数据、推导营收/成本、收集新 SKU 档案
        int totalRows = rows.size();
        int skippedRows = 0;
        int duplicateSkippedRows = 0;
        int derivedRevenueRows = 0;
        int estimatedCostRows = 0;
        List<String> errorSamples = new ArrayList<>();
        List<CleanedOrderRow> cleanedRows = new ArrayList<>(rows.size());
        Map<String, StoreProduct> pendingNewProducts = new LinkedHashMap<>();
        Map<String, Integer> autoOrderSeqCounter = new HashMap<>();
        LocalDate maxOrigDate = null;

        for (int idx = 0; idx < rows.size(); idx++) {
            Map<String, Object> rawRow = rows.get(idx);
            int rowNum = idx + 1;
            if (rawRow == null || rawRow.isEmpty()) {
                skippedRows++;
                continue;
            }
            try {
                LocalDate saleDate = parseFlexibleDate(getCell(rawRow, saleDateCol));
                if (saleDate == null) {
                    skippedRows++;
                    addErrorSample(errorSamples, "第 " + rowNum + " 行日期无法解析（" + getCell(rawRow, saleDateCol) + "），已跳过");
                    continue;
                }

                String productName = truncate(getCell(rawRow, productNameCol), 100);
                if (!StringUtils.hasText(productName)) {
                    skippedRows++;
                    addErrorSample(errorSamples, "第 " + rowNum + " 行商品名称为空，已跳过");
                    continue;
                }

                Integer qty = parsePositiveInt(getCell(rawRow, quantityCol));
                if (qty == null || qty <= 0 || qty > MAX_ORDER_QUANTITY) {
                    skippedRows++;
                    addErrorSample(errorSamples, "第 " + rowNum + " 行销售数量非法或超出上限（" + getCell(rawRow, quantityCol) + "），已过滤");
                    continue;
                }

                String category = truncate(getCell(rawRow, categoryCol), 50);
                if (!StringUtils.hasText(category)) {
                    category = "招牌单品";
                }

                String rawSku = getCell(rawRow, skuCodeCol);
                String skuCode = normalizeSkuCode(rawSku, productName);

                BigDecimal revenue = null;
                BigDecimal unitPrice = null;
                if (StringUtils.hasText(revenueCol)) {
                    revenue = parsePositiveMoney(getCell(rawRow, revenueCol));
                }
                if (StringUtils.hasText(unitPriceCol)) {
                    unitPrice = parsePositiveMoney(getCell(rawRow, unitPriceCol));
                }

                if (revenue == null && unitPrice != null) {
                    revenue = unitPrice.multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP);
                    derivedRevenueRows++;
                } else if (revenue != null && unitPrice == null) {
                    unitPrice = revenue.divide(BigDecimal.valueOf(qty), 2, RoundingMode.HALF_UP);
                }
                if (revenue == null || revenue.compareTo(BigDecimal.ZERO) <= 0) {
                    skippedRows++;
                    addErrorSample(errorSamples, "第 " + rowNum + " 行金额/单价无效，已过滤");
                    continue;
                }
                if (unitPrice == null || unitPrice.compareTo(BigDecimal.ZERO) <= 0) {
                    unitPrice = revenue.divide(BigDecimal.valueOf(qty), 2, RoundingMode.HALF_UP);
                }

                BigDecimal costAmount = null;
                if (StringUtils.hasText(costAmountCol)) {
                    BigDecimal rawCost = parseNonNegativeMoney(getCell(rawRow, costAmountCol));
                    if (rawCost != null) {
                        // 若源列为单位成本（如 unit_cost / 进货价），自动乘以销量换算为订单行总成本
                        costAmount = costColIsUnitCost
                                ? rawCost.multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP)
                                : rawCost;
                    }
                }
                if (costAmount == null) {
                    StoreProduct matched = existingProducts.get(skuCode);
                    if (matched != null && matched.getUnitCost() != null) {
                        costAmount = matched.getUnitCost().multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP);
                    } else {
                        double rate = resolveIndustryCostRate(category, productName, defaultCostRatePct);
                        costAmount = revenue.multiply(BigDecimal.valueOf(rate / 100.0)).setScale(2, RoundingMode.HALF_UP);
                    }
                    estimatedCostRows++;
                }

                BigDecimal profit = revenue.subtract(costAmount).setScale(2, RoundingMode.HALF_UP);
                BigDecimal unitCost = costAmount.divide(BigDecimal.valueOf(qty), 2, RoundingMode.HALF_UP);

                // 入库前严格校验金额范围（DECIMAL(10,2) 上限 99,999,999.99），杜绝数据库静默截断失真
                if (!isMoneyWithinRange(revenue, false)
                        || !isMoneyWithinRange(unitPrice, false)
                        || !isMoneyWithinRange(costAmount, false)
                        || !isMoneyWithinRange(unitCost, false)
                        || !isMoneyWithinRange(profit, true)) {
                    skippedRows++;
                    addErrorSample(errorSamples, "第 " + rowNum + " 行金额/成本超出数据库允许范围（上限 99,999,999.99），已过滤");
                    continue;
                }

                int saleHour = parseFlexibleHour(getCell(rawRow, saleHourCol));
                String channel = truncate(getCell(rawRow, channelCol), 32);
                if (!StringUtils.hasText(channel)) {
                    channel = "堂食";
                }
                String weather = truncate(getCell(rawRow, weatherCol), 20);
                if (!StringUtils.hasText(weather)) {
                    weather = "晴";
                }
                String orderNo = truncate(getCell(rawRow, orderNoCol), 64);
                if (!StringUtils.hasText(orderNo)) {
                    // 基于业务内容生成确定性幂等单号，防止同一无单号账单重试时重复入库
                    String baseKey = saleDate + "|" + saleHour + "|" + channel + "|" + skuCode + "|" + qty + "|" + revenue.toPlainString();
                    int seq = autoOrderSeqCounter.merge(baseKey, 1, Integer::sum);
                    orderNo = "ETL" + storeId + "-" + Integer.toHexString((baseKey + "#" + seq).hashCode()).toUpperCase(Locale.ROOT);
                }

                if (maxOrigDate == null || saleDate.isAfter(maxOrigDate)) {
                    maxOrigDate = saleDate;
                }

                cleanedRows.add(new CleanedOrderRow(
                        orderNo, saleDate, saleHour, channel, skuCode, productName,
                        qty, revenue, costAmount, profit, weather
                ));

                // 自动收集需要建档的新 SKU
                if (!existingProducts.containsKey(skuCode) && !pendingNewProducts.containsKey(skuCode)) {
                    StoreProduct np = new StoreProduct();
                    np.setStoreId(storeId);
                    np.setSkuCode(skuCode);
                    np.setProductName(productName);
                    np.setCategory(category);
                    np.setUnitPrice(unitPrice);
                    np.setUnitCost(unitCost);
                    np.setShelfLifeDays(resolveDefaultShelfLifeDays(category));
                    np.setStatus(1);
                    pendingNewProducts.put(skuCode, np);
                }
            } catch (Exception rowEx) {
                skippedRows++;
                addErrorSample(errorSamples, "第 " + rowNum + " 行清洗异常: " + rowEx.getMessage());
            }
        }

        if (cleanedRows.isEmpty()) {
            throw new IllegalArgumentException("有效数据行数为 0，请检查日期、数量与金额列映射是否正确");
        }

        // 严格保护：开启「清空旧数据」覆盖导入时，若本批账单存在校验失败行，拒绝清空旧历史数据
        if (clearExisting && skippedRows > 0) {
            throw new IllegalArgumentException(
                    "检测到 " + skippedRows + " 行账单数据校验失败，为防止不完整账单覆盖清空当前门店历史数据，已中止覆盖导入。"
                            + "请先修正无效行或关闭「导入前清空当前门店旧数据」开关后再试。");
        }

        // 4. 历史日期平滑对齐至近 30 天（保留原始客流周期曲线）并执行幂等防重过滤
        long offsetDays = 0L;
        if (alignDatesToRecent && maxOrigDate != null) {
            offsetDays = ChronoUnit.DAYS.between(maxOrigDate, LocalDate.now());
        }

        LocalDate minFinalDate = null;
        LocalDate maxFinalDate = null;
        Map<String, Integer> batchBaseKeySeq = new HashMap<>();
        List<Object[]> orderBatchArgs = new ArrayList<>(cleanedRows.size());
        Set<String> activeOrderSkus = new HashSet<>();
        for (CleanedOrderRow row : cleanedRows) {
            LocalDate finalDate = offsetDays == 0L ? row.saleDate : row.saleDate.plusDays(offsetDays);
            // 基于原始业务日期（row.saleDate，非平移后日期）+ 业务键 + 批次内出现序号生成稳定 SHA-256 指纹：
            // 1. 不同日期复用相同小票号 -> 指纹不同，绝不漏单；
            // 2. 同一账单开启日期对齐跨天重试 -> 原始业务日期不变，指纹完全一致，精准去重；
            // 3. 同账单内合法的多条相同明细 -> seqInBatch 递增区分，绝不误杀。
            String baseKey = buildOrderBaseKey(
                    row.saleDate, row.orderNo, row.skuCode, row.saleHour, row.channel, row.quantity, row.revenue);
            int seqInBatch = batchBaseKeySeq.merge(baseKey, 1, Integer::sum);
            String rowFingerprint = buildStableRowFingerprint(baseKey, seqInBatch);
            if (!clearExisting && (existingRowFingerprints.contains(rowFingerprint)
                    || seqInBatch <= existingLegacyFingerprintCounts.getOrDefault(baseKey, 0))) {
                duplicateSkippedRows++;
                skippedRows++;
                addErrorSample(errorSamples, "订单 " + row.orderNo + "（" + row.productName + "）已存在，已自动幂等去重");
                continue;
            }
            if (minFinalDate == null || finalDate.isBefore(minFinalDate)) {
                minFinalDate = finalDate;
            }
            if (maxFinalDate == null || finalDate.isAfter(maxFinalDate)) {
                maxFinalDate = finalDate;
            }
            DayOfWeek dow = finalDate.getDayOfWeek();
            int isWeekend = (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) ? 1 : 0;
            activeOrderSkus.add(row.skuCode);
            orderBatchArgs.add(new Object[]{
                    storeId, row.orderNo, finalDate, row.saleHour, row.channel,
                    row.skuCode, row.productName, row.quantity, row.revenue,
                    row.costAmount, row.profit, row.weather, isWeekend, rowFingerprint
            });
        }

        // 5. 若勾选清空旧数据，仅清理当前门店业务表并将历史批次标记失效（严格按 store_id 隔离）
        if (clearExisting) {
            salesOrderMapper.delete(new LambdaQueryWrapper<SalesOrder>().eq(SalesOrder::getStoreId, storeId));
            storeProductMapper.delete(new LambdaQueryWrapper<StoreProduct>().eq(StoreProduct::getStoreId, storeId));
            anomalyAlertMapper.delete(new LambdaQueryWrapper<AnomalyAlert>().eq(AnomalyAlert::getStoreId, storeId));
            markStoreActiveBatchesRolledBack(storeId);
        }

        String alignedDateRange = (minFinalDate != null && maxFinalDate != null)
                ? (minFinalDate + " 至 " + maxFinalDate)
                : "";

        // 6. 先写批次记录并通过数据库层唯一键 uk_store_row_fp + INSERT IGNORE 原子去重写入订单
        Long batchId = null;
        int actualInsertedRows = 0;
        int newSkuCount = 0;
        if (!orderBatchArgs.isEmpty()) {
            ImportBatch batch = createImportBatchRecord(
                    storeId, fileName, "SMART_ETL", totalRows, orderBatchArgs.size(), 0, alignedDateRange);
            batchId = batch.getId();

            List<Object[]> orderArgsWithBatch = new ArrayList<>(orderBatchArgs.size());
            for (Object[] row : orderBatchArgs) {
                orderArgsWithBatch.add(prependBatchIdAfterStoreId(row, batchId));
            }
            actualInsertedRows = batchInsertOrdersAtomically(storeId, batchId, orderArgsWithBatch);
            int dbDuplicateSkipped = Math.max(0, orderBatchArgs.size() - actualInsertedRows);
            if (dbDuplicateSkipped > 0) {
                duplicateSkippedRows += dbDuplicateSkipped;
                skippedRows += dbDuplicateSkipped;
                addErrorSample(errorSamples, "并发或重复提交的 " + dbDuplicateSkipped + " 条订单已由数据库唯一约束原子去重");
            }

            if (actualInsertedRows == 0) {
                // 全部被数据库层原子去重，清理空批次且绝不建档无订单引用的僵尸 SKU
                if (importBatchMapper != null && batchId != null) {
                    importBatchMapper.deleteById(batchId);
                }
                batchId = null;
            } else {
                // 7. 仅对实际落库订单涉及的新 SKU 执行批量建档（INSERT IGNORE 遵循 uk_store_sku）
                newSkuCount = insertPendingNewProducts(pendingNewProducts, activeOrderSkus);
                if (importBatchMapper != null && batchId != null) {
                    batch.setImportedRows(actualInsertedRows);
                    batch.setNewSkuCount(newSkuCount);
                    importBatchMapper.updateById(batch);
                }
                // 8. 刷新当前门店看板缓存并清理未处理旧告警以便大屏重新扫描
                cacheSupportService.clearDashboardCache(storeId);
                anomalyAlertMapper.delete(new LambdaQueryWrapper<AnomalyAlert>()
                        .eq(AnomalyAlert::getStoreId, storeId)
                        .eq(AnomalyAlert::getStatus, 0));
            }
        }

        long elapsedMs = System.currentTimeMillis() - startMs;

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("batchId", batchId);
        report.put("fileName", fileName);
        report.put("storeId", storeId);
        report.put("totalRows", totalRows);
        report.put("importedRows", actualInsertedRows);
        report.put("newSkuCount", newSkuCount);
        report.put("derivedRevenueRows", derivedRevenueRows);
        report.put("estimatedCostRows", estimatedCostRows);
        report.put("duplicateSkippedRows", duplicateSkippedRows);
        report.put("skippedRows", skippedRows);
        report.put("alignedDateRange", alignedDateRange);
        report.put("elapsedMs", elapsedMs);
        report.put("errorSamples", errorSamples);
        return report;
    }

    private boolean isUnitCostColumn(String colName) {
        if (!StringUtils.hasText(colName)) {
            return false;
        }
        String norm = colName.trim().toLowerCase(Locale.ROOT).replaceAll("[\\s\\-]+", "_");
        return containsAny(norm, "unit_cost", "unitcost", "单位成本", "单品成本", "单价成本", "进货价", "进价");
    }

    /**
     * 加载当前门店已有订单的稳定行指纹集合（同时兼容未填充 row_fingerprint 的历史旧流水）。
     */
    private void loadExistingOrderFingerprints(
            Long storeId, Set<String> existingRowFingerprints, Map<String, Integer> existingLegacyFingerprintCounts) {
        for (SalesOrder existing : salesOrderMapper.selectList(
                new LambdaQueryWrapper<SalesOrder>().eq(SalesOrder::getStoreId, storeId))) {
            if (StringUtils.hasText(existing.getRowFingerprint())) {
                existingRowFingerprints.add(existing.getRowFingerprint().trim());
            } else {
                String legacyBaseKey = buildOrderBaseKey(
                        existing.getSaleDate(), existing.getOrderNo(), existing.getSkuCode(),
                        existing.getSaleHour(), existing.getChannel(), existing.getQuantity(), existing.getRevenue());
                existingLegacyFingerprintCounts.merge(legacyBaseKey, 1, Integer::sum);
            }
        }
    }

    /**
     * 构造包含原始业务日期的稳定账单行基础键（确保不同日期复用相同小票号绝不碰撞）。
     */
    private String buildOrderBaseKey(
            LocalDate origSaleDate, String orderNo, String skuCode,
            Integer saleHour, String channel, Integer quantity, BigDecimal revenue) {
        String dateStr = origSaleDate == null ? "" : origSaleDate.toString();
        String revStr = revenue == null ? "0.00" : revenue.setScale(2, RoundingMode.HALF_UP).toPlainString();
        return dateStr + "|"
                + (orderNo == null ? "" : orderNo.trim()) + "|"
                + (skuCode == null ? "" : skuCode.trim()) + "|"
                + (saleHour == null ? 0 : saleHour) + "|"
                + (channel == null ? "" : channel.trim()) + "|"
                + (quantity == null ? 0 : quantity) + "|"
                + revStr;
    }

    /**
     * 基于原始业务键与批次内同键出现序号生成 64 位 SHA-256 稳定行指纹（用于数据库唯一索引原子去重）。
     */
    private String buildStableRowFingerprint(String baseKey, int seqInBatch) {
        String raw = baseKey + "#" + seqInBatch;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 缺少 SHA-256 算法实现", ex);
        }
    }

    /**
     * 校验金额是否满足数据库 DECIMAL(10,2) 边界范围（绝对值不超过 99,999,999.99）。
     */
    private boolean isMoneyWithinRange(BigDecimal amount, boolean allowNegative) {
        if (amount == null) {
            return false;
        }
        if (allowNegative) {
            return amount.abs().compareTo(MAX_MONEY_VALUE) <= 0;
        }
        return amount.compareTo(BigDecimal.ZERO) >= 0 && amount.compareTo(MAX_MONEY_VALUE) <= 0;
    }

    /**
     * 通过 ON DUPLICATE KEY UPDATE id = id + UNIQUE KEY uk_store_row_fp (store_id, row_fingerprint)
     * 仅对行指纹唯一键冲突执行原子跳过，同时保留严格 SQL 模式拦截任何越界/类型异常；
     * 写完后直接以数据库内当前 (store_id, batch_id) 实际关联订单数为准返回真实入库行数，
     * 彻底屏蔽 Connector/J 在不同 useAffectedRows 配置下把无变化匹配计为 1 的差异。
     */
    private int batchInsertOrdersAtomically(Long storeId, Long batchId, List<Object[]> orderArgsWithBatch) {
        String sql = "INSERT INTO sales_order (store_id, batch_id, order_no, sale_date, sale_hour, channel, "
                + "sku_code, product_name, quantity, revenue, cost_amount, profit, weather, is_weekend, row_fingerprint) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) "
                + "ON DUPLICATE KEY UPDATE id = id";
        int totalAffected = 0;
        for (int from = 0; from < orderArgsWithBatch.size(); from += BATCH_SIZE) {
            int to = Math.min(from + BATCH_SIZE, orderArgsWithBatch.size());
            int[] counts = jdbcTemplate.batchUpdate(sql, orderArgsWithBatch.subList(from, to));
            if (counts != null) {
                for (int c : counts) {
                    if (c >= 0) {
                        totalAffected += c;
                    }
                }
            }
        }
        // 以数据库当前批次实际落库关联行数为唯一真相源（唯一键冲突的行保持原批次 batch_id，不会被计入本批次）
        if (batchId != null && salesOrderMapper != null) {
            Long dbCount = salesOrderMapper.selectCount(
                    new LambdaQueryWrapper<SalesOrder>()
                            .eq(SalesOrder::getStoreId, storeId)
                            .eq(SalesOrder::getBatchId, batchId)
            );
            return dbCount == null ? 0 : dbCount.intValue();
        }
        return totalAffected;
    }

    /**
     * 仅对本次实际有订单落库的商品 SKU 执行幂等建档，避免残留无订单引用的孤立商品。
     */
    private int insertPendingNewProducts(Map<String, StoreProduct> pendingNewProducts, Set<String> activeOrderSkus) {
        if (pendingNewProducts.isEmpty() || activeOrderSkus.isEmpty()) {
            return 0;
        }
        List<Object[]> skuBatchArgs = new ArrayList<>();
        for (StoreProduct p : pendingNewProducts.values()) {
            if (!activeOrderSkus.contains(p.getSkuCode())) {
                continue;
            }
            skuBatchArgs.add(new Object[]{
                    p.getStoreId(), p.getSkuCode(), p.getProductName(), p.getCategory(),
                    p.getUnitPrice(), p.getUnitCost(), p.getShelfLifeDays(), p.getStatus()
            });
        }
        if (skuBatchArgs.isEmpty()) {
            return 0;
        }
        batchInsert(
                "INSERT IGNORE INTO store_product (store_id, sku_code, product_name, category, unit_price, unit_cost, shelf_life_days, status) "
                        + "VALUES (?,?,?,?,?,?,?,?)",
                skuBatchArgs
        );
        return skuBatchArgs.size();
    }

    private void batchInsert(String sql, List<Object[]> allArgs) {
        for (int from = 0; from < allArgs.size(); from += BATCH_SIZE) {
            int to = Math.min(from + BATCH_SIZE, allArgs.size());
            jdbcTemplate.batchUpdate(sql, allArgs.subList(from, to));
        }
    }

    private Optional<Map<String, String>> inferByMaas(String fileName, List<String> headers, List<List<String>> sampleRows) {
        String systemPrompt = "你是中小餐饮零售数据工程专家，负责将任意异构 POS/外卖账单的表头映射到系统标准字段。\n"
                + "请仅输出一个合法的纯 JSON 对象，不要包含 Markdown 代码块、解释或多余文字。\n"
                + "JSON 的 key 只能从以下 12 个标准字段中选择："
                + "orderNo, saleDate, saleHour, channel, skuCode, productName, category, quantity, revenue, unitPrice, costAmount, weather。\n"
                + "JSON 的 value 必须是输入 headers 中完全一致的原始列名；若某字段无对应列，请设为空字符串 \"\"。\n"
                + "注意：若同时存在 product_detail 与 product_type，优先将更具体的 product_detail 映射为 productName，将 product_category 映射为 category；"
                + "若仅有单价 unit_price 而无总金额列，请将 unit_price 映射到 unitPrice 而不要误映射到 revenue。";

        StringBuilder userPrompt = new StringBuilder();
        userPrompt.append("文件名：").append(fileName).append("\n");
        userPrompt.append("原始表头：").append(headers).append("\n");
        userPrompt.append("前 ").append(Math.min(5, sampleRows.size())).append(" 行样本：\n");
        for (int i = 0; i < Math.min(5, sampleRows.size()); i++) {
            userPrompt.append("Row ").append(i + 1).append(": ").append(sampleRows.get(i)).append("\n");
        }

        Optional<String> reply = maasClient.chat(systemPrompt, userPrompt.toString(), 0.1);
        if (reply.isEmpty()) {
            return Optional.empty();
        }
        try {
            String raw = reply.get().trim()
                    .replaceAll("(?s)^```json\\s*", "")
                    .replaceAll("(?s)^```\\s*", "")
                    .replaceAll("(?s)\\s*```$", "")
                    .trim();
            int start = raw.indexOf('{');
            int end = raw.lastIndexOf('}');
            if (start < 0 || end <= start) {
                return Optional.empty();
            }
            JsonNode node = objectMapper.readTree(raw.substring(start, end + 1));
            Map<String, String> parsed = new LinkedHashMap<>();
            for (TargetFieldSpec spec : TARGET_FIELD_SPECS) {
                JsonNode val = node.get(spec.key());
                if (val != null && val.isTextual() && StringUtils.hasText(val.asText())) {
                    parsed.put(spec.key(), val.asText().trim());
                }
            }
            return Optional.of(parsed);
        } catch (Exception ex) {
            log.warn("解析华为云 MaaS 字段映射 JSON 失败，降级至本地语义引擎: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    private Map<String, MatchCandidate> inferByHeuristicEngine(
            List<String> headers, Map<String, List<String>> columnSamples) {
        List<MatchCandidate> candidates = new ArrayList<>();
        for (TargetFieldSpec spec : TARGET_FIELD_SPECS) {
            for (String header : headers) {
                int score = scoreFieldMatch(spec.key(), header, columnSamples.getOrDefault(header, List.of()));
                if (score >= 55) {
                    candidates.add(new MatchCandidate(spec.key(), header, Math.min(99, score)));
                }
            }
        }
        // 贪心按置信度降序一对一分配，防止同一原始列重复映射到多个目标字段
        candidates.sort(Comparator.comparingInt((MatchCandidate c) -> c.confidence).reversed());
        Map<String, MatchCandidate> assigned = new LinkedHashMap<>();
        Set<String> usedColumns = new HashSet<>();
        for (MatchCandidate c : candidates) {
            if (!assigned.containsKey(c.fieldKey) && !usedColumns.contains(c.sourceColumn)) {
                assigned.put(c.fieldKey, c);
                usedColumns.add(c.sourceColumn);
            }
        }
        return assigned;
    }

    private int scoreFieldMatch(String fieldKey, String header, List<String> samples) {
        String norm = header.trim().toLowerCase(Locale.ROOT).replaceAll("[\\s\\-]+", "_");
        int score = 0;

        switch (fieldKey) {
            case "orderNo" -> {
                if (matchesAny(norm, "order_no", "order_id", "transaction_id", "bill_no", "receipt_no", "订单号", "订单编号", "流水号", "交易单号", "单号")) {
                    score = 96;
                } else if (containsAny(norm, "order", "transaction_id", "bill", "receipt", "订单", "流水", "单号")
                        && !containsAny(norm, "date", "time", "qty", "amount", "日期", "时间", "数量", "金额")) {
                    score = 78;
                }
            }
            case "saleDate" -> {
                if (matchesAny(norm, "sale_date", "transaction_date", "order_date", "biz_date", "date", "销售日期", "交易日期", "下单日期", "营业日期", "日期")) {
                    score = 98;
                } else if (containsAny(norm, "date", "日期", "下单时间", "交易时间") && !containsAny(norm, "update", "create")) {
                    score = 80;
                }
                if (isMostlyMatching(samples, DATE_SAMPLE_PATTERN)) {
                    score = Math.max(score + 10, 86);
                }
            }
            case "saleHour" -> {
                if (matchesAny(norm, "sale_hour", "transaction_time", "order_time", "sale_time", "hour", "time", "销售小时", "销售时段", "交易时间", "下单时间", "时段")) {
                    score = 96;
                } else if (containsAny(norm, "time", "hour", "时间", "时段", "小时") && !containsAny(norm, "date", "日期")) {
                    score = 80;
                }
                if (isMostlyMatching(samples, TIME_SAMPLE_PATTERN)) {
                    score = Math.max(score + 10, 88);
                }
            }
            case "channel" -> {
                if (matchesAny(norm, "channel", "store_location", "sales_channel", "platform", "source", "渠道", "销售渠道", "平台", "来源", "门店位置", "门店名称", "就餐方式")) {
                    score = 94;
                } else if (containsAny(norm, "channel", "location", "platform", "渠道", "平台", "门店", "外卖")) {
                    score = 76;
                }
            }
            case "skuCode" -> {
                if (matchesAny(norm, "sku_code", "sku", "product_id", "item_id", "item_code", "goods_id", "商品编码", "商品id", "菜品编码", "sku编码", "货号")) {
                    score = 96;
                } else if (containsAny(norm, "sku", "product_id", "item_code", "编码", "货号")) {
                    score = 78;
                }
            }
            case "productName" -> {
                if (matchesAny(norm, "product_name", "product_detail", "item_name", "dish_name", "goods_name", "商品名称", "菜品名称", "品名", "菜名", "商品明细")) {
                    score = 97;
                } else if (containsAny(norm, "product_detail", "product_name", "dish", "item_name", "商品", "菜品", "品名")
                        && !containsAny(norm, "id", "code", "category", "type", "price", "cost", "编码", "品类", "分类", "价", "成本")) {
                    score = 82;
                } else if ("product_type".equals(norm)) {
                    // 仅当不存在更具体的 product_detail / product_name 时兜底使用 product_type
                    score = 68;
                }
            }
            case "category" -> {
                if (matchesAny(norm, "category", "product_category", "item_category", "dish_category", "品类", "商品品类", "菜品分类", "分类", "大类")) {
                    score = 96;
                } else if (containsAny(norm, "category", "品类", "分类", "大类")) {
                    score = 80;
                } else if ("product_type".equals(norm)) {
                    score = 66;
                }
            }
            case "quantity" -> {
                if (matchesAny(norm, "quantity", "transaction_qty", "qty", "sale_qty", "count", "num", "销售数量", "数量", "销量", "份数", "件数")) {
                    score = 97;
                } else if (containsAny(norm, "qty", "quantity", "数量", "销量", "份数") && !containsAny(norm, "amount", "price", "金额")) {
                    score = 82;
                }
                if (score > 0 && isMostlyMatching(samples, INTEGER_PATTERN)) {
                    score = Math.min(99, score + 4);
                }
            }
            case "revenue" -> {
                if (matchesAny(norm, "revenue", "total_amount", "pay_amount", "net_sales", "sales_amount", "amount", "subtotal", "实收金额", "营业额", "实付金额", "销售金额", "营收", "小计")) {
                    score = 96;
                } else if (containsAny(norm, "revenue", "amount", "sales", "实收", "实付", "营业额", "营收", "总价", "金额")
                        && !containsAny(norm, "cost", "unit", "成本", "单价")) {
                    score = 80;
                }
                if (score > 0 && isMostlyMatching(samples, DECIMAL_PATTERN)) {
                    score = Math.min(99, score + 4);
                }
            }
            case "unitPrice" -> {
                if (matchesAny(norm, "unit_price", "price", "retail_price", "sell_price", "商品单价", "单价", "零售价", "售价")) {
                    score = 97;
                } else if (containsAny(norm, "price", "单价", "售价") && !containsAny(norm, "cost", "total", "成本", "总")) {
                    score = 82;
                }
                if (score > 0 && isMostlyMatching(samples, DECIMAL_PATTERN)) {
                    score = Math.min(99, score + 4);
                }
            }
            case "costAmount" -> {
                if (matchesAny(norm, "cost_amount", "cost", "unit_cost", "total_cost", "成本金额", "成本", "原料成本", "进货价")) {
                    score = 96;
                } else if (containsAny(norm, "cost", "成本", "进价")) {
                    score = 80;
                }
            }
            case "weather" -> {
                if (matchesAny(norm, "weather", "天气", "当日天气", "气象")) {
                    score = 96;
                }
            }
            default -> {
            }
        }
        return score;
    }

    private List<String> buildAutoFillNotes(Map<String, String> mapping) {
        List<String> notes = new ArrayList<>();
        if (!StringUtils.hasText(mapping.get("revenue")) && StringUtils.hasText(mapping.get("unitPrice"))) {
            notes.add("未检测到总营收列，入库时将自动按「单价 × 数量」推导实收金额。");
        }
        if (!StringUtils.hasText(mapping.get("costAmount"))) {
            notes.add("未检测到成本列，入库时将按品类行业参考成本率（咖啡/茶饮 32%、烘焙甜品 42% 等）智能估算成本与毛利。");
        } else if (isUnitCostColumn(mapping.get("costAmount"))) {
            notes.add("检测到单位成本列（" + mapping.get("costAmount") + "），入库时将自动按「单位成本 × 数量」换算订单行总成本。");
        }
        if (!StringUtils.hasText(mapping.get("skuCode"))) {
            notes.add("未检测到 SKU 编码列，系统将按商品名称自动生成稳定编码并完成新 SKU 建档。");
        }
        if (!StringUtils.hasText(mapping.get("weather"))) {
            notes.add("未检测到天气列，默认补全为「晴」，不影响看板营收、毛利与客单价诊断。");
        }
        if (notes.isEmpty()) {
            notes.add("全部核心经营字段均已精准识别，可直接执行一键清洗入库。");
        }
        return notes;
    }

    private double resolveIndustryCostRate(String category, String productName, double fallbackPct) {
        String text = ((category == null ? "" : category) + " " + (productName == null ? "" : productName))
                .toLowerCase(Locale.ROOT);
        if (containsAny(text, "coffee", "tea", "espresso", "latte", "americano", "咖啡", "茶", "饮品", "拿铁", "美式", "柠檬")) {
            return 32.0;
        }
        if (containsAny(text, "drinking chocolate", "chocolate", "特调", "可可", "奶昔", "果昔")) {
            return 38.0;
        }
        if (containsAny(text, "bakery", "pastry", "cake", "scone", "muffin", "croissant", "烘焙", "甜品", "甜点", "小吃", "面包", "蛋糕")) {
            return 42.0;
        }
        if (containsAny(text, "packaged", "branded", "merch", "beans", "loose tea", "flavour", "syrup", "礼盒", "周边", "包装", "咖啡豆", "茶叶")) {
            return 58.0;
        }
        return fallbackPct;
    }

    private int resolveDefaultShelfLifeDays(String category) {
        String lower = category == null ? "" : category.toLowerCase(Locale.ROOT);
        if (containsAny(lower, "packaged", "beans", "branded", "flavour", "包装", "礼盒", "咖啡豆")) {
            return 30;
        }
        if (containsAny(lower, "bakery", "甜品", "烘焙", "蛋糕")) {
            return 2;
        }
        return 1;
    }

    private LocalDate parseFlexibleDate(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String text = raw.trim();
        // 兼容带时间戳的日期字符串（例如 2023-01-01 00:00:00 或 2023-01-01T07:06:11）
        int tIdx = text.indexOf('T');
        if (tIdx > 0) {
            text = text.substring(0, tIdx).trim();
        }
        int spaceIdx = text.indexOf(' ');
        if (spaceIdx > 0) {
            text = text.substring(0, spaceIdx).trim();
        }
        // 兼容纯 8 位紧凑日期 yyyyMMdd
        if (text.matches("^\\d{8}$")) {
            try {
                return LocalDate.parse(text, DateTimeFormatter.BASIC_ISO_DATE);
            } catch (Exception ignored) {
            }
        }
        // 兼容 Excel 序列号兜底（如 44927 -> 2023-01-01）
        if (text.matches("^\\d{5}(\\.\\d+)?$")) {
            try {
                long serial = (long) Double.parseDouble(text);
                if (serial >= 25569 && serial <= 73050) {
                    return LocalDate.of(1899, 12, 30).plusDays(serial);
                }
            } catch (Exception ignored) {
            }
        }
        for (DateTimeFormatter fmt : SUPPORTED_DATE_FORMATTERS) {
            try {
                return LocalDate.parse(text, fmt);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private int parseFlexibleHour(String raw) {
        if (!StringUtils.hasText(raw)) {
            return 12;
        }
        String text = raw.trim();
        Matcher m = HOUR_EXTRACT_PATTERN.matcher(text);
        if (m.find()) {
            int h = Integer.parseInt(m.group(1));
            String upper = text.toUpperCase(Locale.ROOT);
            if (upper.contains("PM") && h < 12) {
                h += 12;
            } else if (upper.contains("AM") && h == 12) {
                h = 0;
            }
            return Math.max(0, Math.min(23, h));
        }
        try {
            double val = Double.parseDouble(text);
            // 兼容 Excel 小数时间（0.0 ~ 1.0）
            if (val > 0 && val < 1) {
                return Math.max(0, Math.min(23, (int) Math.floor(val * 24.0)));
            }
            return Math.max(0, Math.min(23, (int) Math.round(val)));
        } catch (Exception ignored) {
            return 12;
        }
    }

    private Integer parsePositiveInt(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            String cleaned = raw.trim().replace(",", "");
            double d = Double.parseDouble(cleaned);
            int val = (int) Math.round(d);
            return val > 0 ? val : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private BigDecimal parsePositiveMoney(String raw) {
        BigDecimal bd = parseNonNegativeMoney(raw);
        return (bd != null && bd.compareTo(BigDecimal.ZERO) > 0) ? bd : null;
    }

    private BigDecimal parseNonNegativeMoney(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            String cleaned = raw.trim().replaceAll("[¥￥$€£,\\s]", "");
            if (!StringUtils.hasText(cleaned)) {
                return null;
            }
            BigDecimal bd = new BigDecimal(cleaned).setScale(2, RoundingMode.HALF_UP);
            return bd.compareTo(BigDecimal.ZERO) >= 0 ? bd : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private String normalizeSkuCode(String rawSku, String productName) {
        if (StringUtils.hasText(rawSku)) {
            String trimmed = rawSku.trim();
            if (trimmed.matches("^\\d+$")) {
                return "SKU" + trimmed;
            }
            return truncate(trimmed, 32);
        }
        int hash = Math.abs(productName.hashCode()) % 100000;
        return String.format("AUTO%05d", hash);
    }

    private boolean matchesAny(String text, String... candidates) {
        for (String c : candidates) {
            if (text.equals(c)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsAny(String text, String... keywords) {
        for (String k : keywords) {
            if (text.contains(k)) {
                return true;
            }
        }
        return false;
    }

    private boolean isMostlyMatching(List<String> samples, Pattern pattern) {
        if (samples == null || samples.isEmpty()) {
            return false;
        }
        int hit = 0;
        for (String s : samples) {
            if (pattern.matcher(s.trim()).matches()) {
                hit++;
            }
        }
        return hit * 2 >= samples.size() && hit > 0;
    }

    private List<String> extractStringList(Object obj) {
        if (!(obj instanceof List<?> list)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            if (item != null && StringUtils.hasText(String.valueOf(item))) {
                out.add(String.valueOf(item).trim());
            }
        }
        return out;
    }

    private List<List<String>> extractSampleRows(Object obj) {
        if (!(obj instanceof List<?> list)) {
            return List.of();
        }
        List<List<String>> rows = new ArrayList<>();
        for (Object rowObj : list) {
            if (rowObj instanceof List<?> inner) {
                List<String> row = new ArrayList<>();
                for (Object cell : inner) {
                    row.add(cell == null ? "" : String.valueOf(cell).trim());
                }
                rows.add(row);
            }
        }
        return rows;
    }

    private Map<String, String> extractStringMap(Object obj) {
        if (!(obj instanceof Map<?, ?> map)) {
            return Collections.emptyMap();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                out.put(String.valueOf(entry.getKey()).trim(), String.valueOf(entry.getValue()).trim());
            }
        }
        return out;
    }

    private String getCell(Map<String, Object> row, String col) {
        if (!StringUtils.hasText(col) || row == null) {
            return "";
        }
        Object val = row.get(col);
        return val == null ? "" : String.valueOf(val).trim();
    }

    private boolean parseBoolean(Object val, boolean defaultVal) {
        if (val == null) {
            return defaultVal;
        }
        if (val instanceof Boolean b) {
            return b;
        }
        return Boolean.parseBoolean(String.valueOf(val));
    }

    private double parseDouble(Object val, double defaultVal) {
        if (val == null) {
            return defaultVal;
        }
        try {
            return Double.parseDouble(String.valueOf(val));
        } catch (Exception ex) {
            return defaultVal;
        }
    }

    private String truncate(String str, int maxLen) {
        if (str == null) {
            return "";
        }
        return str.length() <= maxLen ? str : str.substring(0, maxLen);
    }

    private void addErrorSample(List<String> samples, String msg) {
        if (samples.size() < 5) {
            samples.add(msg);
        }
    }

    private record MatchCandidate(String fieldKey, String sourceColumn, int confidence) {
    }

    private record CleanedOrderRow(
            String orderNo, LocalDate saleDate, int saleHour, String channel,
            String skuCode, String productName, int quantity,
            BigDecimal revenue, BigDecimal costAmount, BigDecimal profit, String weather) {
    }

    // ============================================================
    // 能力 A：门店级账单导入批次审计、单批次撤销回滚与一键清空恢复空白店
    // ============================================================

    /**
     * 查询当前登录门店最近 20 条导入批次记录（按时间/ID 倒序）。
     */
    public List<ImportBatch> listCurrentStoreBatches() {
        Long storeId = UserContext.getStoreId();
        return importBatchMapper.selectList(
                new LambdaQueryWrapper<ImportBatch>()
                        .eq(ImportBatch::getStoreId, storeId)
                        .orderByDesc(ImportBatch::getId)
                        .last("LIMIT 20")
        );
    }

    /**
     * 门店级单批次撤销回滚（严格校验批次归属当前登录门店且处于有效状态）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> rollbackCurrentStoreBatch(Long batchId) {
        Long storeId = UserContext.getStoreId();
        if (batchId == null || batchId <= 0) {
            throw new IllegalArgumentException("无效的导入批次 ID");
        }
        ImportBatch batch = importBatchMapper.selectOne(
                new LambdaQueryWrapper<ImportBatch>()
                        .eq(ImportBatch::getId, batchId)
                        .eq(ImportBatch::getStoreId, storeId)
                        .last("LIMIT 1")
        );
        if (batch == null) {
            throw new IllegalArgumentException("导入批次不存在或不属于当前门店");
        }
        return executeBatchRollback(batch);
    }

    /**
     * 平台管理员跨门店撤销指定导入批次（供 AdminService 调用）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> rollbackBatchByAdmin(Long batchId) {
        if (batchId == null || batchId <= 0) {
            throw new IllegalArgumentException("无效的导入批次 ID");
        }
        ImportBatch batch = importBatchMapper.selectById(batchId);
        if (batch == null) {
            throw new IllegalArgumentException("未找到指定的导入批次记录");
        }
        return executeBatchRollback(batch);
    }

    /**
     * 执行单个导入批次的精准回滚：按 (store_id, batch_id) 删除对应订单，并自动清理不再被任何有效订单引用的孤立 SKU，最后刷新看板缓存与未处理告警。
     */
    private Map<String, Object> executeBatchRollback(ImportBatch batch) {
        if (!Integer.valueOf(1).equals(batch.getStatus())) {
            throw new IllegalArgumentException("该批次已撤销或已清空，无需重复回滚");
        }
        Long storeId = batch.getStoreId();
        List<String> batchSkuCodes = jdbcTemplate.queryForList(
                "SELECT DISTINCT sku_code FROM sales_order WHERE store_id = ? AND batch_id = ?",
                String.class,
                storeId,
                batch.getId()
        );

        int deletedOrders = salesOrderMapper.delete(
                new LambdaQueryWrapper<SalesOrder>()
                        .eq(SalesOrder::getStoreId, storeId)
                        .eq(SalesOrder::getBatchId, batch.getId())
        );

        int deletedSkus = 0;
        for (String skuCode : batchSkuCodes) {
            if (!StringUtils.hasText(skuCode)) {
                continue;
            }
            Long remainingRefs = salesOrderMapper.selectCount(
                    new LambdaQueryWrapper<SalesOrder>()
                            .eq(SalesOrder::getStoreId, storeId)
                            .eq(SalesOrder::getSkuCode, skuCode)
            );
            if (remainingRefs == null || remainingRefs == 0L) {
                deletedSkus += storeProductMapper.delete(
                        new LambdaQueryWrapper<StoreProduct>()
                                .eq(StoreProduct::getStoreId, storeId)
                                .eq(StoreProduct::getSkuCode, skuCode)
                );
            }
        }

        LocalDateTime now = LocalDateTime.now();
        batch.setStatus(0);
        batch.setRolledBackAt(now);
        importBatchMapper.updateById(batch);

        // 清理对应门店看板缓存与未处理告警，确保大屏与指标立即反映回滚结果
        cacheSupportService.clearDashboardCache(storeId);
        anomalyAlertMapper.delete(
                new LambdaQueryWrapper<AnomalyAlert>()
                        .eq(AnomalyAlert::getStoreId, storeId)
                        .eq(AnomalyAlert::getStatus, 0)
        );

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("batchId", batch.getId());
        res.put("storeId", storeId);
        res.put("fileName", batch.getFileName());
        res.put("deletedOrders", deletedOrders);
        res.put("deletedSkus", deletedSkus);
        res.put("rolledBackAt", now);
        res.put("message", String.format("已撤销批次 #%d（%s），回滚删除 %d 条订单流水并清理 %d 个孤立商品 SKU",
                batch.getId(), batch.getFileName(), deletedOrders, deletedSkus));
        return res;
    }

    /**
     * 一键清空当前登录门店全部业务数据并恢复空白门店（保留 store_info 门店本身）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> clearCurrentStoreData() {
        Long storeId = UserContext.getStoreId();
        return clearStoreBusinessData(storeId);
    }

    /**
     * 清空指定门店全部业务数据（严格按 store_id 隔离，保留 store_info 门店档案，清理缓存并将有效批次标为已撤销）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> clearStoreBusinessData(Long storeId) {
        if (storeId == null || storeId <= 0) {
            throw new IllegalArgumentException("无效的门店 ID");
        }
        int deletedOrders = salesOrderMapper.delete(new LambdaQueryWrapper<SalesOrder>().eq(SalesOrder::getStoreId, storeId));
        int deletedProducts = storeProductMapper.delete(new LambdaQueryWrapper<StoreProduct>().eq(StoreProduct::getStoreId, storeId));
        int deletedRestocks = restockPlanMapper.delete(new LambdaQueryWrapper<RestockPlan>().eq(RestockPlan::getStoreId, storeId));
        int deletedCampaigns = marketingCampaignMapper.delete(new LambdaQueryWrapper<MarketingCampaign>().eq(MarketingCampaign::getStoreId, storeId));
        int deletedAlerts = anomalyAlertMapper.delete(new LambdaQueryWrapper<AnomalyAlert>().eq(AnomalyAlert::getStoreId, storeId));

        // 保留批次审计留痕，将当前门店所有有效批次统一标记为 0（已清空/已撤销）
        markStoreActiveBatchesRolledBack(storeId);
        cacheSupportService.clearDashboardCache(storeId);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("storeId", storeId);
        res.put("deletedOrders", deletedOrders);
        res.put("deletedProducts", deletedProducts);
        res.put("deletedRestocks", deletedRestocks);
        res.put("deletedCampaigns", deletedCampaigns);
        res.put("deletedAlerts", deletedAlerts);
        res.put("message", String.format("已清空门店全部业务数据（订单 %d 条、商品 %d 个、备货 %d 条、营销 %d 条、告警 %d 条），门店已恢复为空白状态",
                deletedOrders, deletedProducts, deletedRestocks, deletedCampaigns, deletedAlerts));
        return res;
    }

    /**
     * 插入一条新的账单导入批次审计记录。
     */
    private ImportBatch createImportBatchRecord(
            Long storeId, String fileName, String importType,
            int totalRows, int importedRows, int newSkuCount, String alignedDateRange) {
        ImportBatch batch = new ImportBatch();
        batch.setStoreId(storeId);
        batch.setOperatorUserId(UserContext.getUserId());
        batch.setOperatorUsername(StringUtils.hasText(UserContext.getUsername()) ? UserContext.getUsername() : "system");
        batch.setFileName(truncate(StringUtils.hasText(fileName) ? fileName : "未命名账单", 255));
        batch.setImportType(importType);
        batch.setTotalRows(totalRows);
        batch.setImportedRows(importedRows);
        batch.setNewSkuCount(newSkuCount);
        batch.setAlignedDateRange(truncate(alignedDateRange, 64));
        batch.setStatus(1);
        batch.setCreatedAt(LocalDateTime.now());
        if (importBatchMapper != null) {
            importBatchMapper.insert(batch);
        }
        return batch;
    }

    /**
     * 将指定门店所有仍为有效状态的历史导入批次标记为已撤销/已清空。
     */
    private void markStoreActiveBatchesRolledBack(Long storeId) {
        if (importBatchMapper == null) {
            return;
        }
        importBatchMapper.update(
                null,
                new LambdaUpdateWrapper<ImportBatch>()
                        .eq(ImportBatch::getStoreId, storeId)
                        .eq(ImportBatch::getStatus, 1)
                        .set(ImportBatch::getStatus, 0)
                        .set(ImportBatch::getRolledBackAt, LocalDateTime.now())
        );
    }

    /**
     * 在订单批量入库参数数组的 storeId（索引 0）之后插入 batchId（索引 1）。
     */
    private Object[] prependBatchIdAfterStoreId(Object[] row, Long batchId) {
        Object[] out = new Object[row.length + 1];
        out[0] = row[0];
        out[1] = batchId;
        System.arraycopy(row, 1, out, 2, row.length - 1);
        return out;
    }
}
