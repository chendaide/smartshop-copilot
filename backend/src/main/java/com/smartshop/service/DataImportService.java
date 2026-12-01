package com.smartshop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartshop.auth.UserContext;
import com.smartshop.entity.AnomalyAlert;
import com.smartshop.entity.MarketingCampaign;
import com.smartshop.entity.RestockPlan;
import com.smartshop.entity.SalesOrder;
import com.smartshop.entity.StoreInfo;
import com.smartshop.entity.StoreProduct;
import com.smartshop.mapper.AnomalyAlertMapper;
import com.smartshop.mapper.MarketingCampaignMapper;
import com.smartshop.mapper.RestockPlanMapper;
import com.smartshop.mapper.SalesOrderMapper;
import com.smartshop.mapper.StoreInfoMapper;
import com.smartshop.mapper.StoreProductMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 模块 1：数据接入、CSV 清洗入库与按门店隔离的 30 天脱敏示例数据重置服务。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DataImportService {

    private final SalesOrderMapper salesOrderMapper;
    private final StoreProductMapper storeProductMapper;
    private final AnomalyAlertMapper anomalyAlertMapper;
    private final RestockPlanMapper restockPlanMapper;
    private final MarketingCampaignMapper marketingCampaignMapper;
    private final StoreInfoMapper storeInfoMapper;
    private final CacheSupportService cacheSupportService;
    private final JdbcTemplate jdbcTemplate;

    /**
     * 解析并清洗上传的 POS/外卖订单 CSV 文件，仅写入当前门店（store_id）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> importCsv(MultipartFile file) {
        Long storeId = UserContext.getStoreId();
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请先选择要上传的 CSV 文件");
        }

        // 加载当前门店商品主数据用于自动补全成本/品名
        Map<String, StoreProduct> productMap = new HashMap<>();
        for (StoreProduct p : storeProductMapper.selectList(
                new LambdaQueryWrapper<StoreProduct>().eq(StoreProduct::getStoreId, storeId))) {
            productMap.put(p.getSkuCode(), p);
        }

        int totalRows = 0;
        int importedRows = 0;
        int skippedRows = 0;
        int repairedRows = 0;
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

                    if (qty <= 0 || !StringUtils.hasText(skuCode)) {
                        skippedRows++;
                        if (errorSamples.size() < 5) {
                            errorSamples.add("第 " + totalRows + " 行销量非法或 SKU 为空，已过滤");
                        }
                        continue;
                    }

                    StoreProduct matchedProduct = productMap.get(skuCode);
                    if (!StringUtils.hasText(productName) && matchedProduct != null) {
                        productName = matchedProduct.getProductName();
                        repairedRows++;
                    }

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

                    // 若空白门店导入全新 SKU，自动在当前门店建档商品主数据，保证四象限矩阵与营销可用
                    if (matchedProduct == null) {
                        StoreProduct autoProduct = new StoreProduct();
                        autoProduct.setStoreId(storeId);
                        autoProduct.setSkuCode(skuCode);
                        autoProduct.setProductName(StringUtils.hasText(productName) ? productName : skuCode);
                        autoProduct.setCategory("招牌单品");
                        autoProduct.setUnitPrice(revenue.divide(BigDecimal.valueOf(qty), 2, RoundingMode.HALF_UP));
                        autoProduct.setUnitCost(costAmount.divide(BigDecimal.valueOf(qty), 2, RoundingMode.HALF_UP));
                        autoProduct.setShelfLifeDays(2);
                        autoProduct.setStatus(1);
                        storeProductMapper.insert(autoProduct);
                        productMap.put(skuCode, autoProduct);
                    }

                    String weather = (cols.length > 9 && StringUtils.hasText(cols[9])) ? cols[9].trim() : "晴";
                    DayOfWeek dow = saleDate.getDayOfWeek();
                    int isWeekend = (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) ? 1 : 0;

                    SalesOrder order = new SalesOrder();
                    order.setStoreId(storeId);
                    order.setOrderNo(StringUtils.hasText(orderNo) ? orderNo : ("CSV" + System.currentTimeMillis() + totalRows));
                    order.setSaleDate(saleDate);
                    order.setSaleHour(saleHour);
                    order.setChannel(channel);
                    order.setSkuCode(skuCode);
                    order.setProductName(StringUtils.hasText(productName) ? productName : skuCode);
                    order.setQuantity(qty);
                    order.setRevenue(revenue);
                    order.setCostAmount(costAmount);
                    order.setProfit(revenue.subtract(costAmount).setScale(2, RoundingMode.HALF_UP));
                    order.setWeather(weather);
                    order.setIsWeekend(isWeekend);

                    salesOrderMapper.insert(order);
                    importedRows++;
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

        // 仅清空当前门店的看板缓存与告警
        cacheSupportService.clearDashboardCache(storeId);
        anomalyAlertMapper.delete(new LambdaQueryWrapper<AnomalyAlert>().eq(AnomalyAlert::getStoreId, storeId));

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("fileName", file.getOriginalFilename());
        report.put("totalRows", totalRows);
        report.put("importedRows", importedRows);
        report.put("repairedRows", repairedRows);
        report.put("skippedRows", skippedRows);
        report.put("errorSamples", errorSamples);
        return report;
    }

    /**
     * 仅重置当前门店的 30 天脱敏示例数据（保护其他用户与门店数据不被破坏）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> initDemoData() {
        Long storeId = UserContext.getStoreId();
        StoreInfo store = storeInfoMapper.selectById(storeId);
        String industryType = (store != null && StringUtils.hasText(store.getIndustryType()))
                ? store.getIndustryType()
                : "轻食餐吧";
        return seedStoreDemoData(storeId, industryType);
    }

    /**
     * 为指定门店清空并灌入 30 天贴合业态的脱敏示例数据（含低毛利与滞销埋点）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> seedStoreDemoData(Long storeId, String industryType) {
        long startMs = System.currentTimeMillis();

        // 1. 仅清理当前门店业务表数据，不影响其他门店
        salesOrderMapper.delete(new LambdaQueryWrapper<SalesOrder>().eq(SalesOrder::getStoreId, storeId));
        storeProductMapper.delete(new LambdaQueryWrapper<StoreProduct>().eq(StoreProduct::getStoreId, storeId));
        anomalyAlertMapper.delete(new LambdaQueryWrapper<AnomalyAlert>().eq(AnomalyAlert::getStoreId, storeId));
        restockPlanMapper.delete(new LambdaQueryWrapper<RestockPlan>().eq(RestockPlan::getStoreId, storeId));
        marketingCampaignMapper.delete(new LambdaQueryWrapper<MarketingCampaign>().eq(MarketingCampaign::getStoreId, storeId));

        // 2. 按业态选择对应的商品矩阵与订单密度
        boolean isTeaCafe = industryType != null && (industryType.contains("茶") || industryType.contains("咖"));
        List<StoreProduct> products = isTeaCafe ? buildTeaCafeProducts(storeId) : buildRestaurantProducts(storeId);
        for (StoreProduct p : products) {
            storeProductMapper.insert(p);
        }

        // 3. 批量生成 30 天差异化订单流水
        List<Object[]> batchArgs = generate30DaysOrderBatch(storeId, products, isTeaCafe);
        jdbcTemplate.batchUpdate(
                "INSERT INTO sales_order (store_id, order_no, sale_date, sale_hour, channel, sku_code, product_name, "
                        + "quantity, revenue, cost_amount, profit, weather, is_weekend) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                batchArgs
        );

        cacheSupportService.clearDashboardCache(storeId);

        long costMs = System.currentTimeMillis() - startMs;
        Map<String, Object> result = new LinkedHashMap<>();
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
}
