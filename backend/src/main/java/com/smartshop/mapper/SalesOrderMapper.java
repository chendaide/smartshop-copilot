package com.smartshop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartshop.entity.SalesOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 门店销售订单流水表 Mapper 接口，所有聚合查询均按 store_id 严格隔离。
 */
@Mapper
public interface SalesOrderMapper extends BaseMapper<SalesOrder> {

    /**
     * 查询指定门店当前流水中最新的销售日期。
     */
    @Select("SELECT MAX(sale_date) FROM sales_order WHERE store_id = #{storeId}")
    LocalDate selectMaxSaleDate(@Param("storeId") Long storeId);

    /**
     * 查询指定门店当前流水中最早的销售日期（用于「全部周期」全量看板诊断）。
     */
    @Select("SELECT MIN(sale_date) FROM sales_order WHERE store_id = #{storeId}")
    LocalDate selectMinSaleDate(@Param("storeId") Long storeId);

    /**
     * 查询指定门店时间窗口内的核心经营 KPI。
     */
    @Select("""
            SELECT
                COUNT(*) AS orderCount,
                COALESCE(SUM(quantity), 0) AS totalQuantity,
                COALESCE(SUM(revenue), 0) AS totalRevenue,
                COALESCE(SUM(cost_amount), 0) AS totalCost,
                COALESCE(SUM(profit), 0) AS totalProfit
            FROM sales_order
            WHERE store_id = #{storeId}
              AND sale_date BETWEEN #{startDate} AND #{endDate}
            """)
    Map<String, Object> selectKpiSummary(@Param("storeId") Long storeId,
                                         @Param("startDate") LocalDate startDate,
                                         @Param("endDate") LocalDate endDate);

    /**
     * 按日汇总指定门店的营收、毛利、订单数与天气。
     */
    @Select("""
            SELECT
                DATE_FORMAT(sale_date, '%Y-%m-%d') AS saleDate,
                COUNT(*) AS orderCount,
                SUM(quantity) AS totalQuantity,
                ROUND(SUM(revenue), 2) AS revenue,
                ROUND(SUM(profit), 2) AS profit,
                MAX(weather) AS weather,
                MAX(is_weekend) AS isWeekend
            FROM sales_order
            WHERE store_id = #{storeId}
              AND sale_date BETWEEN #{startDate} AND #{endDate}
            GROUP BY sale_date
            ORDER BY sale_date ASC
            """)
    List<Map<String, Object>> selectDailyTrend(@Param("storeId") Long storeId,
                                               @Param("startDate") LocalDate startDate,
                                               @Param("endDate") LocalDate endDate);

    /**
     * 按渠道汇总指定门店的营收与订单数。
     */
    @Select("""
            SELECT
                channel,
                COUNT(*) AS orderCount,
                SUM(quantity) AS totalQuantity,
                ROUND(SUM(revenue), 2) AS revenue,
                ROUND(SUM(profit), 2) AS profit
            FROM sales_order
            WHERE store_id = #{storeId}
              AND sale_date BETWEEN #{startDate} AND #{endDate}
            GROUP BY channel
            ORDER BY revenue DESC
            """)
    List<Map<String, Object>> selectChannelStats(@Param("storeId") Long storeId,
                                                 @Param("startDate") LocalDate startDate,
                                                 @Param("endDate") LocalDate endDate);

    /**
     * 按品类汇总指定门店的营收与毛利。
     */
    @Select("""
            SELECT
                p.category AS category,
                SUM(o.quantity) AS totalQuantity,
                ROUND(SUM(o.revenue), 2) AS revenue,
                ROUND(SUM(o.profit), 2) AS profit,
                ROUND(SUM(o.profit) / NULLIF(SUM(o.revenue), 0) * 100, 2) AS grossMarginPct
            FROM sales_order o
            JOIN store_product p ON o.sku_code = p.sku_code AND p.store_id = o.store_id
            WHERE o.store_id = #{storeId}
              AND o.sale_date BETWEEN #{startDate} AND #{endDate}
            GROUP BY p.category
            ORDER BY revenue DESC
            """)
    List<Map<String, Object>> selectCategoryStats(@Param("storeId") Long storeId,
                                                  @Param("startDate") LocalDate startDate,
                                                  @Param("endDate") LocalDate endDate);

    /**
     * 按 SKU 汇总指定门店的销量、营收、毛利及毛利率（用于四象限矩阵与榜单）。
     */
    @Select("""
            SELECT
                p.sku_code AS skuCode,
                p.product_name AS productName,
                p.category AS category,
                p.unit_price AS unitPrice,
                p.unit_cost AS unitCost,
                p.shelf_life_days AS shelfLifeDays,
                COALESCE(SUM(o.quantity), 0) AS totalQuantity,
                COUNT(DISTINCT o.order_no) AS orderCount,
                ROUND(COALESCE(SUM(o.revenue), 0), 2) AS revenue,
                ROUND(COALESCE(SUM(o.profit), 0), 2) AS profit,
                ROUND(COALESCE(SUM(o.profit) / NULLIF(SUM(o.revenue), 0) * 100,
                      (p.unit_price - p.unit_cost) / NULLIF(p.unit_price, 0) * 100), 2) AS grossMarginPct
            FROM store_product p
            LEFT JOIN sales_order o
                ON p.sku_code = o.sku_code
               AND o.store_id = p.store_id
               AND o.sale_date BETWEEN #{startDate} AND #{endDate}
            WHERE p.store_id = #{storeId}
              AND p.status = 1
            GROUP BY p.sku_code, p.product_name, p.category, p.unit_price, p.unit_cost, p.shelf_life_days
            ORDER BY totalQuantity DESC
            """)
    List<Map<String, Object>> selectSkuMatrix(@Param("storeId") Long storeId,
                                              @Param("startDate") LocalDate startDate,
                                              @Param("endDate") LocalDate endDate);

    /**
     * 按小时汇总指定门店的订单客流分布。
     */
    @Select("""
            SELECT
                sale_hour AS saleHour,
                COUNT(*) AS orderCount,
                SUM(quantity) AS totalQuantity,
                ROUND(SUM(revenue), 2) AS revenue
            FROM sales_order
            WHERE store_id = #{storeId}
              AND sale_date BETWEEN #{startDate} AND #{endDate}
            GROUP BY sale_hour
            ORDER BY sale_hour ASC
            """)
    List<Map<String, Object>> selectHourlyStats(@Param("storeId") Long storeId,
                                                @Param("startDate") LocalDate startDate,
                                                @Param("endDate") LocalDate endDate);

    /**
     * 按「渠道 × 销售小时」真实二维交叉聚合（同时提供去重交易笔数、明细行数与销售份数口径）。
     */
    @Select("""
            SELECT
                channel,
                sale_hour AS saleHour,
                COUNT(DISTINCT order_no) AS orderCount,
                COUNT(*) AS lineCount,
                COALESCE(SUM(quantity), 0) AS totalQuantity,
                ROUND(COALESCE(SUM(revenue), 0), 2) AS revenue
            FROM sales_order
            WHERE store_id = #{storeId}
              AND sale_date BETWEEN #{startDate} AND #{endDate}
            GROUP BY channel, sale_hour
            ORDER BY channel ASC, sale_hour ASC
            """)
    List<Map<String, Object>> selectChannelHourlyStats(@Param("storeId") Long storeId,
                                                       @Param("startDate") LocalDate startDate,
                                                       @Param("endDate") LocalDate endDate);

    /**
     * 查询指定门店时间窗口内的真实营业日元数据（用于定义零销量营业日口径与多起点滚动回测）。
     */
    @Select("""
            SELECT
                sale_date AS saleDate,
                MAX(is_weekend) AS isWeekend,
                MAX(weather) AS weather
            FROM sales_order
            WHERE store_id = #{storeId}
              AND sale_date BETWEEN #{startDate} AND #{endDate}
            GROUP BY sale_date
            ORDER BY sale_date ASC
            """)
    List<Map<String, Object>> selectBusinessDayMeta(@Param("storeId") Long storeId,
                                                    @Param("startDate") LocalDate startDate,
                                                    @Param("endDate") LocalDate endDate);

    /**
     * 按「销售日期 × SKU」聚合指定门店每日真实销量（支撑无泄漏多起点滚动回测与零销量营业日口径计算）。
     */
    @Select("""
            SELECT
                sale_date AS saleDate,
                sku_code AS skuCode,
                SUM(quantity) AS totalQty
            FROM sales_order
            WHERE store_id = #{storeId}
              AND sale_date BETWEEN #{startDate} AND #{endDate}
            GROUP BY sale_date, sku_code
            ORDER BY sale_date ASC, sku_code ASC
            """)
    List<Map<String, Object>> selectDailySkuSales(@Param("storeId") Long storeId,
                                                  @Param("startDate") LocalDate startDate,
                                                  @Param("endDate") LocalDate endDate);

    /**
     * 查询指定门店流水覆盖的最小与最大销售日期（用于 Text-to-SQL 动态上下文注入）。
     */
    @Select("""
            SELECT
                MIN(sale_date) AS minDate,
                MAX(sale_date) AS maxDate,
                COUNT(*) AS totalRows
            FROM sales_order
            WHERE store_id = #{storeId}
            """)
    Map<String, Object> selectDateRangeSummary(@Param("storeId") Long storeId);

    /**
     * 查询指定门店真实存在的销售渠道枚举值（按流水行数降序，最多 12 个）。
     */
    @Select("""
            SELECT channel
            FROM sales_order
            WHERE store_id = #{storeId}
              AND channel IS NOT NULL
              AND channel <> ''
            GROUP BY channel
            ORDER BY COUNT(*) DESC
            LIMIT 12
            """)
    List<String> selectDistinctChannels(@Param("storeId") Long storeId);

    /**
     * 查询指定门店真实存在的天气枚举值（按流水行数降序，最多 8 个）。
     */
    @Select("""
            SELECT weather
            FROM sales_order
            WHERE store_id = #{storeId}
              AND weather IS NOT NULL
              AND weather <> ''
            GROUP BY weather
            ORDER BY COUNT(*) DESC
            LIMIT 8
            """)
    List<String> selectDistinctWeathers(@Param("storeId") Long storeId);

    /**
     * 按 SKU 统计指定门店近 N 天在工作日/周末及不同天气下的日均销量，支撑多因子备货算法。
     */
    @Select("""
            SELECT
                sku_code AS skuCode,
                is_weekend AS isWeekend,
                weather,
                COUNT(DISTINCT sale_date) AS activeDays,
                SUM(quantity) AS totalQty
            FROM sales_order
            WHERE store_id = #{storeId}
              AND sale_date BETWEEN #{startDate} AND #{endDate}
            GROUP BY sku_code, is_weekend, weather
            """)
    List<Map<String, Object>> selectSkuFactorStats(@Param("storeId") Long storeId,
                                                   @Param("startDate") LocalDate startDate,
                                                   @Param("endDate") LocalDate endDate);

    /**
     * 统计指定门店时间窗口内的去重订单总数（用于计算购物篮关联提升度 Lift，排除万金油高频菜霸榜）。
     */
    @Select("""
            SELECT COUNT(DISTINCT order_no)
            FROM sales_order
            WHERE store_id = #{storeId}
              AND sale_date BETWEEN #{startDate} AND #{endDate}
            """)
    Long selectDistinctOrderCount(@Param("storeId") Long storeId,
                                  @Param("startDate") LocalDate startDate,
                                  @Param("endDate") LocalDate endDate);

    /**
     * 查询与目标商品在同一订单（order_no）中真实共同购买频次最高的其他 SKU（购物篮同单共现关联，用于智能组合搭售）。
     */
    @Select("""
            SELECT
                b.sku_code AS skuCode,
                COUNT(DISTINCT b.order_no) AS coOrderCount
            FROM sales_order b
            JOIN (
                SELECT DISTINCT order_no
                FROM sales_order
                WHERE store_id = #{storeId}
                  AND sku_code = #{targetSkuCode}
                  AND sale_date BETWEEN #{startDate} AND #{endDate}
                LIMIT 1500
            ) a ON b.order_no = a.order_no
            WHERE b.store_id = #{storeId}
              AND b.sale_date BETWEEN #{startDate} AND #{endDate}
              AND b.sku_code <> #{targetSkuCode}
            GROUP BY b.sku_code
            ORDER BY coOrderCount DESC
            LIMIT 30
            """)
    List<Map<String, Object>> selectCoPurchasedSkus(@Param("storeId") Long storeId,
                                                    @Param("targetSkuCode") String targetSkuCode,
                                                    @Param("startDate") LocalDate startDate,
                                                    @Param("endDate") LocalDate endDate);

    /**
     * 当用户在「商品成本」中调整某 SKU 的单位成本时，同步重算当前门店该 SKU 历史订单成本与毛利，
     * 使经营大屏四象限毛利率矩阵与低毛利告警立即反映真实调价/调成本结果。
     */
    @Update("""
            UPDATE sales_order
            SET cost_amount = ROUND(quantity * #{unitCost}, 2),
                profit = ROUND(revenue - ROUND(quantity * #{unitCost}, 2), 2)
            WHERE store_id = #{storeId}
              AND sku_code = #{skuCode}
            """)
    int recalculateSkuOrderCosts(@Param("storeId") Long storeId,
                                 @Param("skuCode") String skuCode,
                                 @Param("unitCost") BigDecimal unitCost);

    /**
     * 当用户在「商品成本 / 调价测算」中调整某 SKU 的零售价时，同步按新售价与成本重算当前门店该 SKU 订单营收、成本与毛利，
     * 使经营大屏营收 KPI、四象限毛利率矩阵与低毛利告警实时反映调价测算结果。
     */
    @Update("""
            UPDATE sales_order
            SET revenue = ROUND(quantity * #{unitPrice}, 2),
                cost_amount = ROUND(quantity * #{unitCost}, 2),
                profit = ROUND(ROUND(quantity * #{unitPrice}, 2) - ROUND(quantity * #{unitCost}, 2), 2)
            WHERE store_id = #{storeId}
              AND sku_code = #{skuCode}
            """)
    int recalculateSkuOrderRevenueAndProfit(@Param("storeId") Long storeId,
                                            @Param("skuCode") String skuCode,
                                            @Param("unitPrice") BigDecimal unitPrice,
                                            @Param("unitCost") BigDecimal unitCost);
}
