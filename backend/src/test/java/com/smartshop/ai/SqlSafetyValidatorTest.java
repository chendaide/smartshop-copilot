package com.smartshop.ai;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Text-to-SQL 只读安全校验器单元测试。
 */
class SqlSafetyValidatorTest {

    private final SqlSafetyValidator validator = new SqlSafetyValidator();

    @Test
    void shouldAllowSafeSelectAndAppendLimit() {
        SqlSafetyValidator.ValidationResult res = validator.validateAndNormalize(
                "```sql\nSELECT product_name, SUM(revenue) FROM sales_order GROUP BY product_name;\n```");
        assertTrue(res.isPassed());
        assertTrue(res.getSafeSql().toUpperCase().contains("LIMIT 100"));
    }

    @Test
    void shouldRejectDeleteAndMultiStatement() {
        assertFalse(validator.validateAndNormalize("DELETE FROM sales_order WHERE id > 0").isPassed());
        assertFalse(validator.validateAndNormalize("SELECT * FROM sales_order; DROP TABLE store_product").isPassed());
        assertFalse(validator.validateAndNormalize("SELECT * FROM mysql.user").isPassed());
        assertFalse(validator.validateAndNormalize("SELECT * FROM sales_order UNION SELECT * FROM sys_user").isPassed());
        assertFalse(validator.validateAndNormalize("SELECT * FROM store_info").isPassed());
        assertFalse(validator.validateAndNormalize("SELECT * FROM other_db.sales_order").isPassed());
        // 拦截括号包裹物理表、逗号隐式多表连接（含非白名单表）、STRAIGHT_JOIN 非白名单表以及与业务表同名的 CTE 遮蔽
        assertFalse(validator.validateAndNormalize("SELECT * FROM (sales_order) o").isPassed());
        assertFalse(validator.validateAndNormalize("SELECT * FROM sales_order o, store_product p").isPassed());
        assertFalse(validator.validateAndNormalize("SELECT * FROM sales_order o, arbitrary_secret_table x").isPassed());
        assertFalse(validator.validateAndNormalize("SELECT * FROM sales_order o STRAIGHT_JOIN arbitrary_secret_table x ON 1=1").isPassed());
        assertFalse(validator.validateAndNormalize("SELECT * FROM sales_order UNION TABLE sys_user").isPassed());
        assertFalse(validator.validateAndNormalize("WITH sales_order AS (SELECT 1) SELECT * FROM sales_order").isPassed());
    }

    @Test
    void shouldEnforceStoreIsolationAtExecutionLayer() {
        String raw = "SELECT o.product_name, p.category FROM sales_order o "
                + "JOIN store_product p ON o.sku_code = p.sku_code WHERE o.store_id = 1 OR 1=1";
        SqlSafetyValidator.ValidationResult res = validator.validateAndNormalize(raw);
        assertTrue(res.isPassed());

        String isolated = validator.enforceStoreIsolation(res.getSafeSql(), 2L);
        assertTrue(isolated.contains("FROM (SELECT * FROM sales_order WHERE store_id = 2) o"));
        assertTrue(isolated.contains("JOIN (SELECT * FROM store_product WHERE store_id = 2) p"));

        // STRAIGHT_JOIN 白名单表也必须被执行层隔离重写
        String straightJoinSql = "SELECT o.product_name FROM sales_order o STRAIGHT_JOIN store_product p ON o.sku_code = p.sku_code LIMIT 10";
        assertTrue(validator.validateAndNormalize(straightJoinSql).isPassed());
        String isolatedStraight = validator.enforceStoreIsolation(straightJoinSql, 9L);
        assertTrue(isolatedStraight.contains("STRAIGHT_JOIN (SELECT * FROM store_product WHERE store_id = 9) p"));

        String noAlias = "SELECT product_name FROM sales_order WHERE store_id = 1 OR 1=1 LIMIT 10";
        String isolatedNoAlias = validator.enforceStoreIsolation(noAlias, 5L);
        assertTrue(isolatedNoAlias.contains("FROM (SELECT * FROM sales_order WHERE store_id = 5) AS sales_order WHERE"));

        // 含 '' 单引号转义字面量时仍必须正确重写后面的物理表
        String escapedQuoteSql = "SELECT 'a''b' AS note, product_name FROM sales_order WHERE channel = '堂食' LIMIT 10";
        String isolatedEscaped = validator.enforceStoreIsolation(escapedQuoteSql, 7L);
        assertTrue(isolatedEscaped.contains("FROM (SELECT * FROM sales_order WHERE store_id = 7) AS sales_order WHERE"));
    }
}
