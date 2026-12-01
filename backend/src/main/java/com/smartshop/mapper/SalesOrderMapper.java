package com.smartshop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartshop.entity.SalesOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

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
}
