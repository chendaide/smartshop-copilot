package com.smartshop.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartshop.ai.MaasClient;
import com.smartshop.auth.UserContext;
import com.smartshop.config.SmartShopProperties;
import com.smartshop.entity.ImportBatch;
import com.smartshop.entity.SalesOrder;
import com.smartshop.mapper.AnomalyAlertMapper;
import com.smartshop.mapper.ImportBatchMapper;
import com.smartshop.mapper.SalesOrderMapper;
import com.smartshop.mapper.StoreProductMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AI Smart ETL 异构账单表头识别、单位成本换算、幂等防重与覆盖保护单元测试。
 */
class SmartEtlMappingTest {

    private DataImportService createServiceForInfer() {
        SmartShopProperties props = new SmartShopProperties();
        ObjectMapper mapper = new ObjectMapper();
        MaasClient maasClient = new MaasClient(props, mapper);
        return new DataImportService(null, null, null, null, null, null, null, null, null, maasClient, mapper);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldAccuratelyInferCoffeeShopSalesHeaders() {
        DataImportService service = createServiceForInfer();
        List<String> headers = List.of(
                "transaction_id", "transaction_date", "transaction_time", "transaction_qty",
                "store_id", "store_location", "product_id", "unit_price",
                "product_category", "product_type", "product_detail"
        );
        List<List<String>> samples = List.of(
                List.of("1", "2023-01-01", "07:06:11", "2", "5", "Lower Manhattan", "32", "3.00", "Coffee", "Gourmet brewed coffee", "Ethiopia Rg"),
                List.of("2", "2023-01-01", "07:08:56", "2", "5", "Lower Manhattan", "57", "3.10", "Tea", "Brewed Chai tea", "Spicy Eye Opener Chai Lg")
        );

        Map<String, Object> result = service.inferMapping(Map.of(
                "fileName", "Coffee Shop Sales.xlsx",
                "headers", headers,
                "sampleRows", samples
        ));

        assertEquals("RULE_ENGINE", result.get("engineMode"));
        Map<String, String> mapping = (Map<String, String>) result.get("mapping");
        assertEquals("transaction_id", mapping.get("orderNo"));
        assertEquals("transaction_date", mapping.get("saleDate"));
        assertEquals("transaction_time", mapping.get("saleHour"));
        assertEquals("transaction_qty", mapping.get("quantity"));
        assertEquals("store_location", mapping.get("channel"));
        assertEquals("product_id", mapping.get("skuCode"));
        assertEquals("unit_price", mapping.get("unitPrice"));
        assertEquals("product_category", mapping.get("category"));
        assertEquals("product_detail", mapping.get("productName"));
        assertFalse(((List<String>) result.get("autoFillNotes")).isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldAccuratelyInferChinesePosHeaders() {
        DataImportService service = createServiceForInfer();
        List<String> headers = List.of("订单号", "营业日期", "下单时间", "渠道", "菜品名称", "菜品分类", "份数", "实收金额", "原料成本");
        List<List<String>> samples = List.of(
                List.of("MT20260101001", "2026-01-01", "12:15:00", "美团外卖", "招牌红烧牛肉面", "招牌主食", "2", "44.00", "18.00")
        );

        Map<String, Object> result = service.inferMapping(Map.of(
                "fileName", "美团外卖账单.xlsx",
                "headers", headers,
                "sampleRows", samples
        ));

        Map<String, String> mapping = (Map<String, String>) result.get("mapping");
        assertEquals("订单号", mapping.get("orderNo"));
        assertEquals("营业日期", mapping.get("saleDate"));
        assertEquals("下单时间", mapping.get("saleHour"));
        assertEquals("渠道", mapping.get("channel"));
        assertEquals("菜品名称", mapping.get("productName"));
        assertEquals("菜品分类", mapping.get("category"));
        assertEquals("份数", mapping.get("quantity"));
        assertEquals("实收金额", mapping.get("revenue"));
        assertEquals("原料成本", mapping.get("costAmount"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldMultiplyUnitCostByQuantityAndSkipDuplicateRetry() {
        SalesOrderMapper orderMapper = mock(SalesOrderMapper.class);
        StoreProductMapper productMapper = mock(StoreProductMapper.class);
        AnomalyAlertMapper alertMapper = mock(AnomalyAlertMapper.class);
        ImportBatchMapper batchMapper = mock(ImportBatchMapper.class);
        CacheSupportService cacheService = mock(CacheSupportService.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        ObjectMapper mapper = new ObjectMapper();
        MaasClient maasClient = new MaasClient(new SmartShopProperties(), mapper);

        DataImportService service = new DataImportService(
                orderMapper, productMapper, alertMapper, null, null, null, batchMapper, cacheService, jdbcTemplate, maasClient, mapper);

        when(productMapper.selectList(any())).thenReturn(List.of());
        when(orderMapper.selectList(any())).thenReturn(List.of());
        when(batchMapper.insert(any(ImportBatch.class))).thenAnswer(inv -> {
            ImportBatch b = inv.getArgument(0);
            b.setId(88L);
            return 1;
        });
        when(jdbcTemplate.batchUpdate(anyString(), anyList())).thenReturn(new int[]{1});
        when(orderMapper.selectCount(any())).thenReturn(1L);

        Map<String, String> mapping = Map.of(
                "orderNo", "order_no",
                "saleDate", "sale_date",
                "productName", "product_name",
                "quantity", "qty",
                "revenue", "revenue",
                "costAmount", "unit_cost"
        );
        Map<String, Object> req = Map.of(
                "fileName", "unit_cost_bill.xlsx",
                "mapping", mapping,
                "options", Map.of("alignDatesToRecent", false, "clearExisting", false),
                "rows", List.of(Map.of(
                        "order_no", "ORD-1001",
                        "sale_date", "2026-05-01",
                        "product_name", "生椰拿铁",
                        "qty", "3",
                        "revenue", "57.00",
                        "unit_cost", "6.00"
                ))
        );

        UserContext.set(1L, "owner", 10L);
        try {
            Map<String, Object> report = service.importMappedData(req);
            assertEquals(1, report.get("importedRows"));
            assertEquals(88L, report.get("batchId"));

            ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
            ArgumentCaptor<List<Object[]>> batchCaptor = ArgumentCaptor.forClass(List.class);
            verify(jdbcTemplate, org.mockito.Mockito.atLeast(2)).batchUpdate(sqlCaptor.capture(), batchCaptor.capture());

            int orderCallIdx = -1;
            for (int i = 0; i < sqlCaptor.getAllValues().size(); i++) {
                if (sqlCaptor.getAllValues().get(i).contains("INTO sales_order")) {
                    orderCallIdx = i;
                    break;
                }
            }
            assertTrue(orderCallIdx >= 0);
            String orderInsertSql = sqlCaptor.getAllValues().get(orderCallIdx);
            assertTrue(orderInsertSql.contains("INSERT INTO sales_order"));
            assertTrue(orderInsertSql.contains("ON DUPLICATE KEY UPDATE id = id"));
            // sales_order 参数顺序：0=store_id, 1=batch_id, 6=sku_code, 10=cost_amount, 11=profit, 14=row_fingerprint
            List<Object[]> orderRows = batchCaptor.getAllValues().get(orderCallIdx);
            assertEquals(88L, orderRows.get(0)[1]);
            assertEquals(new BigDecimal("18.00"), orderRows.get(0)[10]);
            assertEquals(new BigDecimal("39.00"), orderRows.get(0)[11]);
            String firstFingerprint = String.valueOf(orderRows.get(0)[14]);
            assertEquals(64, firstFingerprint.length());

            // 模拟跨天重试：数据库中已有记录日期为昨天（平移后日期不同），但携带相同原始业务日期计算的 row_fingerprint，仍应自动幂等去重跳过
            SalesOrder existing = new SalesOrder();
            existing.setOrderNo("ORD-1001");
            existing.setSkuCode(String.valueOf(orderRows.get(0)[6]));
            existing.setSaleDate(LocalDate.of(2026, 4, 30));
            existing.setSaleHour(12);
            existing.setChannel("堂食");
            existing.setQuantity(3);
            existing.setRevenue(new BigDecimal("57.00"));
            existing.setRowFingerprint(firstFingerprint);
            when(orderMapper.selectList(any())).thenReturn(List.of(existing));

            Map<String, Object> retryReport = service.importMappedData(req);
            assertEquals(0, retryReport.get("importedRows"));
            assertEquals(1, retryReport.get("duplicateSkippedRows"));
        } finally {
            UserContext.clear();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldNotSkipDifferentDateOrdersWithSameReceiptNo() {
        SalesOrderMapper orderMapper = mock(SalesOrderMapper.class);
        StoreProductMapper productMapper = mock(StoreProductMapper.class);
        AnomalyAlertMapper alertMapper = mock(AnomalyAlertMapper.class);
        ImportBatchMapper batchMapper = mock(ImportBatchMapper.class);
        CacheSupportService cacheService = mock(CacheSupportService.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        ObjectMapper mapper = new ObjectMapper();
        MaasClient maasClient = new MaasClient(new SmartShopProperties(), mapper);

        DataImportService service = new DataImportService(
                orderMapper, productMapper, alertMapper, null, null, null, batchMapper, cacheService, jdbcTemplate, maasClient, mapper);

        when(productMapper.selectList(any())).thenReturn(List.of());
        when(orderMapper.selectList(any())).thenReturn(List.of());
        when(batchMapper.insert(any(ImportBatch.class))).thenAnswer(inv -> {
            ImportBatch b = inv.getArgument(0);
            b.setId(91L);
            return 1;
        });
        when(jdbcTemplate.batchUpdate(anyString(), anyList())).thenReturn(new int[]{1});
        when(orderMapper.selectCount(any())).thenReturn(1L);

        Map<String, String> mapping = Map.of(
                "orderNo", "order_no",
                "saleDate", "sale_date",
                "productName", "product_name",
                "quantity", "qty",
                "revenue", "revenue"
        );
        Map<String, Object> day1Req = Map.of(
                "fileName", "day1.csv",
                "mapping", mapping,
                "options", Map.of("alignDatesToRecent", false, "clearExisting", false),
                "rows", List.of(Map.of(
                        "order_no", "001",
                        "sale_date", "2026-05-01",
                        "product_name", "招牌牛肉面",
                        "qty", "1",
                        "revenue", "22.00"
                ))
        );
        Map<String, Object> day2Req = Map.of(
                "fileName", "day2.csv",
                "mapping", mapping,
                "options", Map.of("alignDatesToRecent", false, "clearExisting", false),
                "rows", List.of(Map.of(
                        "order_no", "001",
                        "sale_date", "2026-05-02",
                        "product_name", "招牌牛肉面",
                        "qty", "1",
                        "revenue", "22.00"
                ))
        );

        UserContext.set(1L, "owner", 10L);
        try {
            Map<String, Object> r1 = service.importMappedData(day1Req);
            assertEquals(1, r1.get("importedRows"));

            ArgumentCaptor<List<Object[]>> orderArgsCaptor = ArgumentCaptor.forClass(List.class);
            verify(jdbcTemplate).batchUpdate(contains("INTO sales_order"), orderArgsCaptor.capture());
            String fpDay1 = String.valueOf(orderArgsCaptor.getValue().get(0)[14]);
            assertNotNull(fpDay1);

            // 模拟库中已存在第 1 天的 001 号小票
            SalesOrder day1Existing = new SalesOrder();
            day1Existing.setOrderNo("001");
            day1Existing.setSaleDate(LocalDate.of(2026, 5, 1));
            day1Existing.setSkuCode(String.valueOf(orderArgsCaptor.getValue().get(0)[6]));
            day1Existing.setSaleHour(12);
            day1Existing.setChannel("堂食");
            day1Existing.setQuantity(1);
            day1Existing.setRevenue(new BigDecimal("22.00"));
            day1Existing.setRowFingerprint(fpDay1);
            when(orderMapper.selectList(any())).thenReturn(List.of(day1Existing));

            // 第 2 天复用小票号 001，应生成不同指纹并成功入库 1 笔，绝不漏单
            Map<String, Object> r2 = service.importMappedData(day2Req);
            assertEquals(1, r2.get("importedRows"));
            assertEquals(0, r2.get("duplicateSkippedRows"));

            ArgumentCaptor<List<Object[]>> allOrderArgs = ArgumentCaptor.forClass(List.class);
            verify(jdbcTemplate, org.mockito.Mockito.times(2)).batchUpdate(contains("INTO sales_order"), allOrderArgs.capture());
            String fpDay2 = String.valueOf(allOrderArgs.getAllValues().get(1).get(0)[14]);
            assertNotEquals(fpDay1, fpDay2);
        } finally {
            UserContext.clear();
        }
    }

    @Test
    void shouldDiscardEmptyBatchAndSkipNewSkuWhenDbAtomicallyDeduplicates() {
        SalesOrderMapper orderMapper = mock(SalesOrderMapper.class);
        StoreProductMapper productMapper = mock(StoreProductMapper.class);
        AnomalyAlertMapper alertMapper = mock(AnomalyAlertMapper.class);
        ImportBatchMapper batchMapper = mock(ImportBatchMapper.class);
        CacheSupportService cacheService = mock(CacheSupportService.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        ObjectMapper mapper = new ObjectMapper();
        MaasClient maasClient = new MaasClient(new SmartShopProperties(), mapper);

        DataImportService service = new DataImportService(
                orderMapper, productMapper, alertMapper, null, null, null, batchMapper, cacheService, jdbcTemplate, maasClient, mapper);

        when(productMapper.selectList(any())).thenReturn(List.of());
        when(orderMapper.selectList(any())).thenReturn(List.of());
        when(batchMapper.insert(any(ImportBatch.class))).thenAnswer(inv -> {
            ImportBatch b = inv.getArgument(0);
            b.setId(99L);
            return 1;
        });
        // 模拟并发竞争下 Connector/J 将 ON DUPLICATE KEY UPDATE 无变化匹配计为 1，
        // 但按当前 batch_id 回查库内实际落库订单数为 0，仍必须删除空批次且跳过新 SKU 建档
        when(jdbcTemplate.batchUpdate(contains("INTO sales_order"), anyList())).thenReturn(new int[]{1});
        when(orderMapper.selectCount(any())).thenReturn(0L);

        Map<String, Object> req = Map.of(
                "fileName", "concurrent_retry.csv",
                "mapping", Map.of(
                        "orderNo", "order_no",
                        "saleDate", "sale_date",
                        "productName", "product_name",
                        "quantity", "qty",
                        "revenue", "revenue"
                ),
                "options", Map.of("alignDatesToRecent", false, "clearExisting", false),
                "rows", List.of(Map.of(
                        "order_no", "CONC-001",
                        "sale_date", "2026-05-03",
                        "product_name", "并发测试拿铁",
                        "qty", "1",
                        "revenue", "19.00"
                ))
        );

        UserContext.set(1L, "owner", 10L);
        try {
            Map<String, Object> report = service.importMappedData(req);
            assertEquals(0, report.get("importedRows"));
            assertEquals(1, report.get("duplicateSkippedRows"));
            assertNull(report.get("batchId"));
            verify(batchMapper).deleteById(99L);
            verify(jdbcTemplate, never()).batchUpdate(contains("INTO store_product"), anyList());
        } finally {
            UserContext.clear();
        }
    }

    @Test
    void shouldAbortOverwriteWhenPartialRowsFailValidation() {
        SalesOrderMapper orderMapper = mock(SalesOrderMapper.class);
        StoreProductMapper productMapper = mock(StoreProductMapper.class);
        AnomalyAlertMapper alertMapper = mock(AnomalyAlertMapper.class);
        CacheSupportService cacheService = mock(CacheSupportService.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        ObjectMapper mapper = new ObjectMapper();
        MaasClient maasClient = new MaasClient(new SmartShopProperties(), mapper);

        DataImportService service = new DataImportService(
                orderMapper, productMapper, alertMapper, null, null, null, null, cacheService, jdbcTemplate, maasClient, mapper);

        Map<String, Object> req = Map.of(
                "fileName", "partial_bad.xlsx",
                "mapping", Map.of(
                        "saleDate", "sale_date",
                        "productName", "product_name",
                        "quantity", "qty",
                        "revenue", "revenue"
                ),
                "options", Map.of("alignDatesToRecent", false, "clearExisting", true),
                "rows", List.of(
                        Map.of("sale_date", "2026-05-01", "product_name", "拿铁", "qty", "2", "revenue", "36.00"),
                        Map.of("sale_date", "INVALID-DATE", "product_name", "坏行", "qty", "1", "revenue", "10.00")
                )
        );

        UserContext.set(1L, "owner", 10L);
        try {
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.importMappedData(req));
            assertTrue(ex.getMessage().contains("已中止覆盖导入"));
            verify(orderMapper, never()).delete(any());
            verify(productMapper, never()).delete(any());
        } finally {
            UserContext.clear();
        }
    }

    @Test
    void shouldRejectOutOfRangeMoneyBeforeInsertOrOverwrite() {
        SalesOrderMapper orderMapper = mock(SalesOrderMapper.class);
        StoreProductMapper productMapper = mock(StoreProductMapper.class);
        AnomalyAlertMapper alertMapper = mock(AnomalyAlertMapper.class);
        CacheSupportService cacheService = mock(CacheSupportService.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        ObjectMapper mapper = new ObjectMapper();
        MaasClient maasClient = new MaasClient(new SmartShopProperties(), mapper);

        DataImportService service = new DataImportService(
                orderMapper, productMapper, alertMapper, null, null, null, null, cacheService, jdbcTemplate, maasClient, mapper);

        Map<String, Object> overflowOverwriteReq = Map.of(
                "fileName", "overflow_money.xlsx",
                "mapping", Map.of(
                        "saleDate", "sale_date",
                        "productName", "product_name",
                        "quantity", "qty",
                        "revenue", "revenue"
                ),
                "options", Map.of("alignDatesToRecent", false, "clearExisting", true),
                "rows", List.of(
                        Map.of("sale_date", "2026-05-01", "product_name", "正常拿铁", "qty", "1", "revenue", "25.00"),
                        Map.of("sale_date", "2026-05-01", "product_name", "越界脏单", "qty", "1", "revenue", "100000000.00")
                )
        );

        UserContext.set(1L, "owner", 10L);
        try {
            IllegalArgumentException ex = assertThrows(
                    IllegalArgumentException.class,
                    () -> service.importMappedData(overflowOverwriteReq)
            );
            assertTrue(ex.getMessage().contains("已中止覆盖导入"));
            verify(orderMapper, never()).delete(any());
            verify(jdbcTemplate, never()).batchUpdate(anyString(), anyList());
        } finally {
            UserContext.clear();
        }
    }

    @Test
    void shouldExcludeChatOnlyLogsFromSqlExecSuccessRate() {
        com.smartshop.mapper.AiChatLogMapper chatLogMapper = mock(com.smartshop.mapper.AiChatLogMapper.class);
        MaasClient maasClient = new MaasClient(new SmartShopProperties(), new ObjectMapper());
        AiAnalystService analystService = new AiAnalystService(maasClient, null, null, chatLogMapper, null);

        com.smartshop.entity.AiChatLog okSql = new com.smartshop.entity.AiChatLog();
        okSql.setGeneratedSql("SELECT product_name FROM store_product LIMIT 5");
        okSql.setSqlSafePassed(1);
        okSql.setExecSuccess(1);
        okSql.setLatencyMs(20);

        com.smartshop.entity.AiChatLog failedSql = new com.smartshop.entity.AiChatLog();
        failedSql.setGeneratedSql("SELECT bad_col FROM store_product LIMIT 5");
        failedSql.setSqlSafePassed(1);
        failedSql.setExecSuccess(0);
        failedSql.setLatencyMs(30);

        com.smartshop.entity.AiChatLog chatOnly1 = new com.smartshop.entity.AiChatLog();
        chatOnly1.setGeneratedSql(null);
        chatOnly1.setSqlSafePassed(1);
        chatOnly1.setExecSuccess(1);
        chatOnly1.setLatencyMs(5);

        com.smartshop.entity.AiChatLog chatOnly2 = new com.smartshop.entity.AiChatLog();
        chatOnly2.setGeneratedSql("");
        chatOnly2.setSqlSafePassed(1);
        chatOnly2.setExecSuccess(1);
        chatOnly2.setLatencyMs(5);

        when(chatLogMapper.selectList(any())).thenReturn(List.of(okSql, failedSql, chatOnly1, chatOnly2));

        UserContext.set(1L, "owner", 10L);
        try {
            Map<String, Object> metrics = analystService.getMetrics();
            assertEquals(4L, metrics.get("totalQuestions"));
            assertEquals(2L, metrics.get("sqlQueryCount"));
            assertEquals(2L, metrics.get("chatOnlyCount"));
            assertEquals(1L, metrics.get("execSuccessCount"));
            // 仅按 2 条真实 SQL 记录统计（1 成功 / 2 尝试 = 50.0%），不被 2 条闲聊拉高为 75%
            assertEquals(50.0, metrics.get("execSuccessRatePct"));
        } finally {
            UserContext.clear();
        }
    }

    @Test
    void shouldGenerateCategoryAwareAndMaasEnrichedAlertSuggestions() {
        SalesOrderMapper orderMapper = mock(SalesOrderMapper.class);
        StoreProductMapper productMapper = mock(StoreProductMapper.class);
        AnomalyAlertMapper alertMapper = mock(AnomalyAlertMapper.class);
        CacheSupportService cacheService = mock(CacheSupportService.class);
        MaasClient maasClient = mock(MaasClient.class);
        ObjectMapper objectMapper = new ObjectMapper();

        DashboardService dashboardService = new DashboardService(
                orderMapper, productMapper, alertMapper, cacheService, maasClient, objectMapper);

        LocalDate today = LocalDate.of(2026, 12, 1);
        when(orderMapper.selectMaxSaleDate(10L)).thenReturn(today);
        when(alertMapper.selectCount(any())).thenReturn(0L);
        when(orderMapper.selectSkuMatrix(any(), any(), any())).thenReturn(List.of(
                Map.of("productName", "百威啤酒罐装", "category", "招牌单品", "grossMarginPct", new BigDecimal("55.00"), "totalQuantity", 5L),
                Map.of("productName", "露露无糖杏仁露", "category", "招牌单品", "grossMarginPct", new BigDecimal("52.00"), "totalQuantity", 8L),
                Map.of("productName", "招牌小龙虾", "category", "海鲜", "grossMarginPct", new BigDecimal("58.00"), "totalQuantity", 400L)
        ));
        when(orderMapper.selectKpiSummary(any(), any(), any())).thenReturn(Map.of("totalRevenue", new BigDecimal("10000.00")));
        when(orderMapper.selectChannelStats(any(), any(), any())).thenReturn(List.of(
                Map.of("channel", "堂食", "revenue", new BigDecimal("10000.00"))
        ));

        // 1. 本地降级模式：百威啤酒与露露杏仁露应分别命中酒水/软饮专属建议，且均不出现“下午茶/原料临期损耗”
        when(maasClient.isRealMode()).thenReturn(false);
        List<com.smartshop.entity.AnomalyAlert> savedLocal = new java.util.ArrayList<>();
        when(alertMapper.insert(any(com.smartshop.entity.AnomalyAlert.class))).thenAnswer(inv -> {
            savedLocal.add(inv.getArgument(0));
            return 1;
        });
        when(alertMapper.selectList(any())).thenAnswer(inv -> savedLocal);

        UserContext.set(1L, "owner", 10L);
        try {
            dashboardService.scanAndListAlerts(25.0, false);
            com.smartshop.entity.AnomalyAlert beerAlert = savedLocal.stream()
                    .filter(a -> "百威啤酒罐装".equals(a.getTargetName()))
                    .findFirst()
                    .orElseThrow();
            assertFalse(beerAlert.getAiSuggestion().contains("下午茶"));
            assertFalse(beerAlert.getDescription().contains("原料临期损耗"));
            assertTrue(beerAlert.getAiSuggestion().contains("酒水"));

            com.smartshop.entity.AnomalyAlert luluAlert = savedLocal.stream()
                    .filter(a -> "露露无糖杏仁露".equals(a.getTargetName()))
                    .findFirst()
                    .orElseThrow();
            assertFalse(luluAlert.getAiSuggestion().contains("下午茶"));
            assertFalse(luluAlert.getDescription().contains("原料临期损耗"));
            assertTrue(luluAlert.getAiSuggestion().contains("软饮"));
            assertNotEquals(beerAlert.getAiSuggestion(), luluAlert.getAiSuggestion());

            com.smartshop.entity.AnomalyAlert chAlert = savedLocal.stream()
                    .filter(a -> "渠道结构洞察".equals(a.getAlertType()))
                    .findFirst()
                    .orElseThrow();
            assertTrue(chAlert.getDescription().contains("堂食"));
            assertFalse(chAlert.getDescription().contains("12%"));

            // 2. 存量旧版模板告警在普通刷新（forceRescan=false）时应自动无感升级并保留已处理状态
            com.smartshop.entity.AnomalyAlert legacyAlert = new com.smartshop.entity.AnomalyAlert();
            legacyAlert.setStoreId(10L);
            legacyAlert.setAlertDate(today);
            legacyAlert.setAlertType("滞销预警");
            legacyAlert.setTargetName("百威啤酒罐装");
            legacyAlert.setDescription("近 7 日「百威啤酒罐装」累计仅售出 5 份，且易触发原料临期损耗。");
            legacyAlert.setAiSuggestion("建议在“智能备货”中立即下调明日备货基线，并通过“一键营销”发起下午茶加价购或社群满减清库存活动。");
            legacyAlert.setStatus(1);
            savedLocal.clear();
            savedLocal.add(legacyAlert);
            when(alertMapper.delete(any())).thenAnswer(inv -> {
                savedLocal.clear();
                return 1;
            });
            when(alertMapper.selectCount(any())).thenReturn(1L);

            dashboardService.scanAndListAlerts(25.0, false);
            com.smartshop.entity.AnomalyAlert upgradedBeer = savedLocal.stream()
                    .filter(a -> "百威啤酒罐装".equals(a.getTargetName()))
                    .findFirst()
                    .orElseThrow();
            assertEquals(1, upgradedBeer.getStatus());
            assertFalse(upgradedBeer.getAiSuggestion().contains("下午茶"));

            // 3. 真实 MaaS 模式：仅发起 1 次批量调用即可为告警写入定制建议
            savedLocal.clear();
            when(maasClient.isRealMode()).thenReturn(true);
            when(maasClient.chat(anyString(), anyString(), org.mockito.ArgumentMatchers.anyDouble()))
                    .thenReturn(java.util.Optional.of("[{\"idx\":0,\"suggestion\":\"建议将百威啤酒罐装与招牌小龙虾组成晚市冰爽搭档套餐，加 9 元换购一罐提升桌均连带率。\"}]"));

            dashboardService.scanAndListAlerts(25.0, true);
            verify(maasClient, org.mockito.Mockito.times(1)).chat(anyString(), anyString(), org.mockito.ArgumentMatchers.anyDouble());
            com.smartshop.entity.AnomalyAlert maasBeerAlert = savedLocal.stream()
                    .filter(a -> "百威啤酒罐装".equals(a.getTargetName()))
                    .findFirst()
                    .orElseThrow();
            assertTrue(maasBeerAlert.getAiSuggestion().contains("招牌小龙虾"));
        } finally {
            UserContext.clear();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldInferPizzaSupermarketChineseRestaurantAndDeliveryHeaders() {
        DataImportService service = createServiceForInfer();

        // 1. 超市零售 POS（含真实成本列 cogs）
        Map<String, Object> superRes = service.inferMapping(Map.of(
                "fileName", "supermarket_sales.csv",
                "headers", List.of("Invoice ID", "Branch", "City", "Customer type", "Gender", "Product line",
                        "Unit price", "Quantity", "Tax 5%", "Total", "Date", "Time", "Payment", "cogs",
                        "gross margin percentage", "gross income", "Rating"),
                "sampleRows", List.of(List.of("750-67-8428", "A", "Yangon", "Member", "Female", "Health and beauty",
                        "74.69", "7", "26.1415", "548.9715", "1/5/2019", "13:08", "Ewallet", "522.83",
                        "4.761904762", "26.1415", "9.1"))
        ));
        Map<String, String> superMap = (Map<String, String>) superRes.get("mapping");
        assertEquals("Invoice ID", superMap.get("orderNo"));
        assertEquals("Date", superMap.get("saleDate"));
        assertEquals("Time", superMap.get("saleHour"));
        assertEquals("Branch", superMap.get("channel"));
        assertEquals("Product line", superMap.get("productName"));
        assertEquals("Quantity", superMap.get("quantity"));
        assertEquals("Unit price", superMap.get("unitPrice"));
        assertEquals("Total", superMap.get("revenue"));
        assertEquals("cogs", superMap.get("costAmount"));

        // 2. 披萨餐厅 POS（应将 pizza_name_id 映射为 skuCode，避免误用行号 pizza_id）
        Map<String, Object> pizzaRes = service.inferMapping(Map.of(
                "fileName", "pizza_sales.csv",
                "headers", List.of("pizza_id", "order_id", "pizza_name_id", "quantity", "order_date",
                        "order_time", "unit_price", "total_price", "pizza_size", "pizza_category",
                        "pizza_ingredients", "pizza_name"),
                "sampleRows", List.of(List.of("1", "1", "hawaiian_m", "1", "2015-01-01",
                        "11:38:36", "13.25", "13.25", "M", "Classic", "Ham", "The Hawaiian Pizza"))
        ));
        Map<String, String> pizzaMap = (Map<String, String>) pizzaRes.get("mapping");
        assertEquals("order_id", pizzaMap.get("orderNo"));
        assertEquals("pizza_name_id", pizzaMap.get("skuCode"));
        assertEquals("pizza_name", pizzaMap.get("productName"));
        assertEquals("pizza_category", pizzaMap.get("category"));
        assertEquals("total_price", pizzaMap.get("revenue"));
        assertEquals("unit_price", pizzaMap.get("unitPrice"));

        // 3. 中式餐饮 POS（日期时间合并列 place_order_time）
        Map<String, Object> cnRes = service.inferMapping(Map.of(
                "fileName", "餐饮销售数据源1.xlsx",
                "headers", List.of("detail_id", "order_id", "dishes_id", "dishes_name", "itemis_add",
                        "counts", "amounts", "place_order_time", "add_inprice", "picture_file"),
                "sampleRows", List.of(List.of("2956", "417", "610062", "蒜蓉生蚝", "0",
                        "1", "49", "2025-08-01 11:05:00", "0", "caipu/104001.jpg"))
        ));
        Map<String, String> cnMap = (Map<String, String>) cnRes.get("mapping");
        assertEquals("order_id", cnMap.get("orderNo"));
        assertEquals("dishes_id", cnMap.get("skuCode"));
        assertEquals("dishes_name", cnMap.get("productName"));
        assertEquals("counts", cnMap.get("quantity"));
        assertEquals("amounts", cnMap.get("revenue"));
        assertEquals("place_order_time", cnMap.get("saleDate"));

        // 4. 国内多门店外卖订单表（orders.csv）
        Map<String, Object> deliveryRes = service.inferMapping(Map.of(
                "fileName", "orders.csv",
                "headers", List.of("addTime", "下单日期", "下单日期时间", "下单时间", "品牌名称", "城市", "平台",
                        "用户id", "订单id", "订单状态", "门店名称", "菜品个数", "订单金额", "用户实付", "商家实收"),
                "sampleRows", List.of(List.of("2020/8/1 9:22", "2020-07-28", "2020-07-28 11:01:00", "11:01:28",
                        "拌客（武宁路店）", "上海", "eleme", "35344964", "5004510000000000000", "settled",
                        "拌客干拌麻辣烫(武宁路店)", "11", "43.8", "6.8", "0"))
        ));
        Map<String, String> deliveryMap = (Map<String, String>) deliveryRes.get("mapping");
        assertEquals("订单id", deliveryMap.get("orderNo"));
        assertEquals("下单日期", deliveryMap.get("saleDate"));
        assertEquals("下单时间", deliveryMap.get("saleHour"));
        assertEquals("平台", deliveryMap.get("channel"));
        assertEquals("菜品个数", deliveryMap.get("quantity"));
        assertEquals("订单金额", deliveryMap.get("revenue"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldEstimateCategoryAwareVariedMarginsUseRealCogsAndExtractHour() {
        SalesOrderMapper orderMapper = mock(SalesOrderMapper.class);
        StoreProductMapper productMapper = mock(StoreProductMapper.class);
        AnomalyAlertMapper alertMapper = mock(AnomalyAlertMapper.class);
        ImportBatchMapper batchMapper = mock(ImportBatchMapper.class);
        CacheSupportService cacheService = mock(CacheSupportService.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        ObjectMapper mapper = new ObjectMapper();
        MaasClient maasClient = new MaasClient(new SmartShopProperties(), mapper);

        DataImportService service = new DataImportService(
                orderMapper, productMapper, alertMapper, null, null, null, batchMapper, cacheService, jdbcTemplate, maasClient, mapper);

        when(productMapper.selectList(any())).thenReturn(List.of());
        when(orderMapper.selectList(any())).thenReturn(List.of());
        when(batchMapper.insert(any(ImportBatch.class))).thenAnswer(inv -> {
            ImportBatch b = inv.getArgument(0);
            b.setId(200L);
            return 1;
        });
        when(jdbcTemplate.batchUpdate(anyString(), anyList())).thenReturn(new int[]{1, 1, 1, 1});
        when(orderMapper.selectCount(any())).thenReturn(4L);

        // 1. 无成本列中餐账单：应按品类拉开真实成本率，并从 place_order_time 提取真实下单小时（19 点）
        Map<String, Object> cnReq = Map.of(
                "fileName", "餐饮销售数据源1.xlsx",
                "mapping", Map.of(
                        "orderNo", "order_id",
                        "saleDate", "place_order_time",
                        "skuCode", "dishes_id",
                        "productName", "dishes_name",
                        "quantity", "counts",
                        "revenue", "amounts"
                ),
                "options", Map.of("alignDatesToRecent", false, "clearExisting", false, "defaultCostRatePct", 42),
                "rows", List.of(
                        Map.of("order_id", "1", "place_order_time", "2025-08-01 19:20:00", "dishes_id", "101", "dishes_name", "蒜蓉生蚝", "counts", "1", "amounts", "100.00"),
                        Map.of("order_id", "2", "place_order_time", "2025-08-01 19:25:00", "dishes_id", "102", "dishes_name", "大蒜苋菜", "counts", "1", "amounts", "100.00"),
                        Map.of("order_id", "3", "place_order_time", "2025-08-01 20:10:00", "dishes_id", "103", "dishes_name", "百威啤酒罐装", "counts", "1", "amounts", "100.00"),
                        Map.of("order_id", "4", "place_order_time", "2025-08-01 12:05:00", "dishes_id", "104", "dishes_name", "白饭/小碗", "counts", "1", "amounts", "100.00")
                )
        );

        UserContext.set(1L, "owner", 10L);
        try {
            service.importMappedData(cnReq);

            ArgumentCaptor<List<Object[]>> orderArgsCaptor = ArgumentCaptor.forClass(List.class);
            verify(jdbcTemplate).batchUpdate(contains("INTO sales_order"), orderArgsCaptor.capture());
            List<Object[]> rows = orderArgsCaptor.getValue();
            // 参数顺序：4=sale_hour, 7=product_name, 10=cost_amount, 11=profit
            assertEquals(19, rows.get(0)[4]); // 从 place_order_time 提取到 19 点，而非默认 12 点
            assertEquals(20, rows.get(2)[4]);

            BigDecimal oysterCost = (BigDecimal) rows.get(0)[10];
            BigDecimal vegCost = (BigDecimal) rows.get(1)[10];
            BigDecimal beerCost = (BigDecimal) rows.get(2)[10];
            BigDecimal riceCost = (BigDecimal) rows.get(3)[10];

            // 海鲜硬菜成本率应落在 [56, 78]，素菜 [22, 35]，啤酒 [48, 66]，白饭 [20, 33]，绝不全是 42.00（58% 毛利）
            assertTrue(oysterCost.compareTo(new BigDecimal("56.00")) >= 0 && oysterCost.compareTo(new BigDecimal("78.00")) <= 0);
            assertTrue(vegCost.compareTo(new BigDecimal("22.00")) >= 0 && vegCost.compareTo(new BigDecimal("35.00")) <= 0);
            assertTrue(beerCost.compareTo(new BigDecimal("48.00")) >= 0 && beerCost.compareTo(new BigDecimal("66.00")) <= 0);
            assertTrue(riceCost.compareTo(new BigDecimal("20.00")) >= 0 && riceCost.compareTo(new BigDecimal("33.00")) <= 0);
            assertTrue(oysterCost.compareTo(vegCost) > 0);

            // 2. 带真实 cogs 成本列的超市数据：必须直接采用真实 cogs 成本（522.83），绝不回退估算
            when(orderMapper.selectCount(any())).thenReturn(1L);
            Map<String, Object> superReq = Map.of(
                    "fileName", "supermarket_sales.csv",
                    "mapping", Map.of(
                            "orderNo", "Invoice ID",
                            "saleDate", "Date",
                            "saleHour", "Time",
                            "channel", "Branch",
                            "productName", "Product line",
                            "quantity", "Quantity",
                            "unitPrice", "Unit price",
                            "revenue", "Total",
                            "costAmount", "cogs"
                    ),
                    "options", Map.of("alignDatesToRecent", false, "clearExisting", false, "costMode", "auto"),
                    "rows", List.of(Map.of(
                            "Invoice ID", "750-67-8428",
                            "Date", "1/5/2019",
                            "Time", "13:08",
                            "Branch", "A",
                            "Product line", "Health and beauty",
                            "Quantity", "7",
                            "Unit price", "74.69",
                            "Total", "548.97",
                            "cogs", "522.83"
                    ))
            );
            Map<String, Object> superReport = service.importMappedData(superReq);
            assertEquals(0, superReport.get("estimatedCostRows"));

            ArgumentCaptor<List<Object[]>> allOrderCalls = ArgumentCaptor.forClass(List.class);
            verify(jdbcTemplate, org.mockito.Mockito.times(2)).batchUpdate(contains("INTO sales_order"), allOrderCalls.capture());
            Object[] superRow = allOrderCalls.getAllValues().get(1).get(0);
            assertEquals(new BigDecimal("522.83"), superRow[10]);
            assertEquals(new BigDecimal("26.14"), superRow[11]);
        } finally {
            UserContext.clear();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldAppendMultipleChunksIntoSingleBatchWithUnifiedDateShift() {
        SalesOrderMapper orderMapper = mock(SalesOrderMapper.class);
        StoreProductMapper productMapper = mock(StoreProductMapper.class);
        AnomalyAlertMapper alertMapper = mock(AnomalyAlertMapper.class);
        ImportBatchMapper batchMapper = mock(ImportBatchMapper.class);
        CacheSupportService cacheService = mock(CacheSupportService.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        ObjectMapper mapper = new ObjectMapper();
        MaasClient maasClient = new MaasClient(new SmartShopProperties(), mapper);

        DataImportService service = new DataImportService(
                orderMapper, productMapper, alertMapper, null, null, null, batchMapper, cacheService, jdbcTemplate, maasClient, mapper);

        ImportBatch storedBatch = new ImportBatch();
        when(productMapper.selectList(any())).thenReturn(List.of());
        when(orderMapper.selectList(any())).thenReturn(List.of());
        when(batchMapper.insert(any(ImportBatch.class))).thenAnswer(inv -> {
            ImportBatch b = inv.getArgument(0);
            b.setId(301L);
            storedBatch.setId(301L);
            storedBatch.setStoreId(b.getStoreId());
            storedBatch.setStatus(1);
            storedBatch.setTotalRows(b.getTotalRows());
            storedBatch.setImportedRows(b.getImportedRows());
            storedBatch.setNewSkuCount(b.getNewSkuCount());
            storedBatch.setAlignedDateRange(b.getAlignedDateRange());
            return 1;
        });
        when(batchMapper.selectById(301L)).thenReturn(storedBatch);
        when(batchMapper.updateById(any(ImportBatch.class))).thenAnswer(inv -> {
            ImportBatch b = inv.getArgument(0);
            storedBatch.setTotalRows(b.getTotalRows());
            storedBatch.setImportedRows(b.getImportedRows());
            storedBatch.setNewSkuCount(b.getNewSkuCount());
            storedBatch.setAlignedDateRange(b.getAlignedDateRange());
            return 1;
        });
        when(jdbcTemplate.batchUpdate(anyString(), anyList())).thenReturn(new int[]{1});
        // 优先走 jdbcTemplate 直查实时批次行数（绕过同事务 MyBatis 一级缓存）：第 1 片写后=1；第 2 片写前=1、写后=2
        when(jdbcTemplate.queryForObject(contains("COUNT(*) FROM sales_order"), org.mockito.ArgumentMatchers.eq(Integer.class), any(), any()))
                .thenReturn(1, 1, 2);

        Map<String, String> mapping = Map.of(
                "orderNo", "order_no",
                "saleDate", "sale_date",
                "productName", "product_name",
                "quantity", "qty",
                "revenue", "revenue"
        );

        UserContext.set(1L, "owner", 10L);
        try {
            // 第 1 片（原始日期 2023-01-10，全文件基准最新日期 referenceMaxDate=2023-06-30，isFinalChunk=false）
            Map<String, Object> chunk1 = Map.of(
                    "fileName", "large_pos_100k.csv",
                    "mapping", mapping,
                    "options", Map.of(
                            "alignDatesToRecent", true,
                            "clearExisting", false,
                            "isFinalChunk", false,
                            "referenceMaxDate", "2023-06-30"
                    ),
                    "rows", List.of(Map.of(
                            "order_no", "BIG-001", "sale_date", "2023-01-10", "product_name", "生椰拿铁", "qty", "1", "revenue", "19.00"
                    ))
            );
            Map<String, Object> r1 = service.importMappedData(chunk1);
            assertEquals(301L, r1.get("batchId"));
            assertEquals(1, r1.get("importedRows"));
            // 非最后一片不反复清缓存
            verify(cacheService, never()).clearDashboardCache(10L);

            // 第 2 片（原始日期 2023-06-30，追加到同一 batchId=301，isFinalChunk=true）
            Map<String, Object> chunk2 = Map.of(
                    "fileName", "large_pos_100k.csv",
                    "mapping", mapping,
                    "options", Map.of(
                            "alignDatesToRecent", true,
                            "clearExisting", true, // 即便传 true，追加分片也必须强制禁止清库
                            "appendBatchId", 301L,
                            "isFinalChunk", true,
                            "referenceMaxDate", "2023-06-30"
                    ),
                    "rows", List.of(Map.of(
                            "order_no", "BIG-002", "sale_date", "2023-06-30", "product_name", "招牌牛肉面", "qty", "1", "revenue", "24.00"
                    ))
            );
            Map<String, Object> r2 = service.importMappedData(chunk2);
            assertEquals(301L, r2.get("batchId"));
            assertEquals(1, r2.get("importedRows"));
            assertEquals(2, storedBatch.getTotalRows());
            assertEquals(2, storedBatch.getImportedRows());
            // 追加分片绝不清空门店旧数据，且最后一片正常刷新看板缓存
            verify(orderMapper, never()).delete(any());
            verify(cacheService, org.mockito.Mockito.times(1)).clearDashboardCache(10L);

            // 两片使用统一的 referenceMaxDate 平移，第 2 片最终日期为今天，第 1 片正好早 171 天
            ArgumentCaptor<List<Object[]>> orderArgs = ArgumentCaptor.forClass(List.class);
            verify(jdbcTemplate, org.mockito.Mockito.times(2)).batchUpdate(contains("INTO sales_order"), orderArgs.capture());
            LocalDate chunk1FinalDate = (LocalDate) orderArgs.getAllValues().get(0).get(0)[3];
            LocalDate chunk2FinalDate = (LocalDate) orderArgs.getAllValues().get(1).get(0)[3];
            assertEquals(LocalDate.now(), chunk2FinalDate);
            assertEquals(LocalDate.now().minusDays(171), chunk1FinalDate);
        } finally {
            UserContext.clear();
        }
    }
}
