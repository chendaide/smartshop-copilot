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
    }
}
