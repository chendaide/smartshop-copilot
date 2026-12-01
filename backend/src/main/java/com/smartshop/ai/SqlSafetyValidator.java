package com.smartshop.ai;

import lombok.AllArgsConstructor;
import lombok.Data;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Text-to-SQL 只读安全校验拦截器（安全沙箱）。
 *
 * <p>确保大模型生成的 SQL 在执行前满足五层安全防护：
 * 1. 剥离 Markdown 代码块与 SQL 注释，防止注释绕过；
 * 2. 禁止多语句分号注入；
 * 3. 仅允许 SELECT / WITH 只读查询；
 * 4. 黑名单拦截全部 DDL/DML 及系统函数（DROP/DELETE/UPDATE/INSERT/ALTER/TRUNCATE/INTO OUTFILE/SLEEP 等）；
 * 5. 表名白名单校验 + 自动补齐 LIMIT 100 防止慢查询拖垮数据库。</p>
 */
@Component
public class SqlSafetyValidator {

    /** 禁止出现的危险 SQL 关键字正则（按完整词边界匹配）。 */
    private static final Pattern FORBIDDEN_PATTERN = Pattern.compile(
            "\\b(INSERT|UPDATE|DELETE|DROP|ALTER|TRUNCATE|CREATE|REPLACE|GRANT|REVOKE|EXEC|EXECUTE|"
                    + "CALL|LOAD_FILE|OUTFILE|DUMPFILE|INTO\\s+OUTFILE|SLEEP|BENCHMARK|SHOW\\s+GRANTS|"
                    + "INFORMATION_SCHEMA|MYSQL\\.|PERFORMANCE_SCHEMA)\\b",
            Pattern.CASE_INSENSITIVE
    );

    /** 允许查询的业务表白名单。 */
    private static final List<String> ALLOWED_TABLES = List.of(
            "store_product", "sales_order", "anomaly_alert", "restock_plan", "marketing_campaign", "ai_chat_log"
    );

    /** 校验是否有 LIMIT 子句。 */
    private static final Pattern LIMIT_PATTERN = Pattern.compile("\\bLIMIT\\s+\\d+", Pattern.CASE_INSENSITIVE);

    /**
     * 校验并规范化大模型生成的 SQL。
     *
     * @param rawSql 原始 SQL（可能包含 Markdown ```sql 包裹）
     * @return 校验结果（包含是否通过、安全 SQL 或拦截原因）
     */
    public ValidationResult validateAndNormalize(String rawSql) {
        if (!StringUtils.hasText(rawSql)) {
            return ValidationResult.rejected("生成的 SQL 为空");
        }

        // 1. 去除 Markdown 代码块包裹与首尾空白
        String cleaned = rawSql.trim()
                .replaceAll("(?s)^```sql\\s*", "")
                .replaceAll("(?s)^```\\s*", "")
                .replaceAll("(?s)\\s*```$", "")
                .trim();

        // 2. 去除单行注释与块注释，防止通过注释隐藏恶意语句
        cleaned = cleaned.replaceAll("/\\*[\\s\\S]*?\\*/", " ");
        cleaned = cleaned.replaceAll("(?m)--[^\\r\\n]*$", " ").trim();

        // 允许末尾存在一个分号并去除
        if (cleaned.endsWith(";")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }

        // 3. 禁止多语句注入（剩余文本中不能再出现分号）
        if (cleaned.contains(";")) {
            return ValidationResult.rejected("安全拦截：检测到多语句分号注入风险");
        }

        // 4. 必须以 SELECT 或 WITH 开头
        String upper = cleaned.toUpperCase(Locale.ROOT);
        if (!upper.startsWith("SELECT ") && !upper.startsWith("WITH ")) {
            return ValidationResult.rejected("安全拦截：仅允许执行只读 SELECT 查询语句");
        }

        // 5. 危险关键字黑名单拦截
        if (FORBIDDEN_PATTERN.matcher(cleaned).find()) {
            return ValidationResult.rejected("安全拦截：检测到受限写操作或系统敏感访问关键字");
        }

        // 6. 业务表白名单校验（至少引用了一张合法业务表）
        String lower = cleaned.toLowerCase(Locale.ROOT);
        boolean referencesAllowedTable = ALLOWED_TABLES.stream().anyMatch(lower::contains);
        if (!referencesAllowedTable) {
            return ValidationResult.rejected("安全拦截：未引用白名单内的门店业务数据表");
        }

        // 7. 自动补齐 LIMIT 100，防止大表全量拉取导致 OOM 或慢查询
        String safeSql = cleaned;
        if (!LIMIT_PATTERN.matcher(safeSql).find()) {
            safeSql = safeSql + " LIMIT 100";
        }

        return ValidationResult.passed(safeSql);
    }

    /**
     * SQL 安全校验结果对象。
     */
    @Data
    @AllArgsConstructor
    public static class ValidationResult {
        /** 是否通过校验。 */
        private boolean passed;
        /** 规范化后的安全 SQL（仅通过时有效）。 */
        private String safeSql;
        /** 校验说明或拦截原因。 */
        private String message;

        public static ValidationResult passed(String safeSql) {
            return new ValidationResult(true, safeSql, "只读安全校验通过（已启用白名单与 LIMIT 防护）");
        }

        public static ValidationResult rejected(String reason) {
            return new ValidationResult(false, null, reason);
        }
    }
}
