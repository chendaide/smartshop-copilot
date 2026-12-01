package com.smartshop.ai;

import lombok.AllArgsConstructor;
import lombok.Data;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Text-to-SQL 只读安全校验拦截器与执行层多租户隔离重写器（安全沙箱）。
 *
 * <p>确保大模型生成的 SQL 在执行前满足六层安全防护：
 * 1. 剥离 Markdown 代码块与 SQL 注释，防止注释绕过；
 * 2. 禁止多语句分号注入；
 * 3. 仅允许 SELECT / WITH 只读查询；
 * 4. 黑名单拦截全部 DDL/DML、加锁、系统库及敏感表（sys_user/store_info 等）；
 * 5. 严格表名白名单校验（所有 FROM/JOIN 表必须全部在业务表白名单内，且禁止跨库限定）；
 * 6. 执行层物理表重写：将所有业务表强制包裹为 {@code (SELECT * FROM table WHERE store_id = ?)}，
 *    从执行层彻底杜绝 OR 1=1、子查询、JOIN 或 UNION 引起的跨门店越权读取。</p>
 */
@Component
public class SqlSafetyValidator {

    /** 禁止出现的危险 SQL 关键字与敏感系统/用户表正则（按完整词边界匹配，含 MySQL 8.0 TABLE 语句拦截）。 */
    private static final Pattern FORBIDDEN_PATTERN = Pattern.compile(
            "\\b(INSERT|UPDATE|DELETE|DROP|ALTER|TRUNCATE|CREATE|REPLACE|GRANT|REVOKE|EXEC|EXECUTE|"
                    + "CALL|LOAD_FILE|OUTFILE|DUMPFILE|INTO\\s+OUTFILE|INTO\\s+DUMPFILE|SLEEP|BENCHMARK|"
                    + "SHOW\\s+GRANTS|FOR\\s+UPDATE|LOCK\\s+IN\\s+SHARE\\s+MODE|TABLE|"
                    + "INFORMATION_SCHEMA|MYSQL\\.|PERFORMANCE_SCHEMA|SYS\\.|SYS_USER|STORE_INFO)\\b",
            Pattern.CASE_INSENSITIVE
    );

    /** 允许查询的业务表白名单（均携带 store_id 列）。 */
    private static final List<String> ALLOWED_TABLES = List.of(
            "store_product", "sales_order", "anomaly_alert", "restock_plan", "marketing_campaign", "ai_chat_log"
    );

    private static final Set<String> ALLOWED_TABLE_SET = Set.copyOf(ALLOWED_TABLES);

    /** 匹配 CTE 定义名称：WITH [RECURSIVE] cte_name AS ( 或 , cte_name AS ( */
    private static final Pattern CTE_NAME_PATTERN = Pattern.compile(
            "(?:\\bWITH\\s+(?:RECURSIVE\\s+)?|,)\\s*`?([a-zA-Z_][a-zA-Z0-9_]*)`?\\s+AS\\s*\\(",
            Pattern.CASE_INSENSITIVE
    );

    /** 匹配 FROM / JOIN / STRAIGHT_JOIN 后紧跟的表名（排除子查询左括号）。 */
    private static final Pattern TABLE_REF_PATTERN = Pattern.compile(
            "\\b(FROM|STRAIGHT_JOIN|JOIN)\\s+(?!\\()(`?[a-zA-Z_][a-zA-Z0-9_]*`?(?:\\s*\\.\\s*`?[a-zA-Z_][a-zA-Z0-9_]*`?)?)",
            Pattern.CASE_INSENSITIVE
    );

    /** 匹配 FROM / JOIN / STRAIGHT_JOIN 后紧跟左括号的场景（仅允许子查询 SELECT / WITH，禁止括号包裹物理表）。 */
    private static final Pattern PAREN_AFTER_FROM_JOIN_PATTERN = Pattern.compile(
            "\\b(?:FROM|STRAIGHT_JOIN|JOIN)\\s*\\(\\s*([a-zA-Z_]*)",
            Pattern.CASE_INSENSITIVE
    );

    /** 匹配执行层隔离重写时的表引用（FROM / STRAIGHT_JOIN / JOIN 后的白名单表）。 */
    private static final Pattern ISOLATION_REWRITE_PATTERN = Pattern.compile(
            "(?i)(\\b(?:FROM|STRAIGHT_JOIN|JOIN)\\s+)(`?)(store_product|sales_order|anomaly_alert|restock_plan|marketing_campaign|ai_chat_log)\\2\\b"
    );

    /** 匹配任意裸露白名单表名（用于 Fail-Closed 残余裸表断言，排除 table.col 限定前缀）。 */
    private static final Pattern BARE_ALLOWED_TABLE_PATTERN = Pattern.compile(
            "(?i)(?<![.\\w`])`?(store_product|sales_order|anomaly_alert|restock_plan|marketing_campaign|ai_chat_log)`?(?!\\s*\\.)\\b"
    );

    /** 表名后面出现这些关键字说明该表没有显式别名。 */
    private static final Set<String> SQL_CLAUSE_KEYWORDS = Set.of(
            "WHERE", "GROUP", "ORDER", "LIMIT", "HAVING", "JOIN", "LEFT", "RIGHT",
            "INNER", "OUTER", "CROSS", "STRAIGHT_JOIN", "NATURAL", "ON", "USING",
            "UNION", "WINDOW", "OFFSET", "FETCH"
    );

    /** 校验是否有 LIMIT 子句。 */
    private static final Pattern LIMIT_PATTERN = Pattern.compile("\\bLIMIT\\s+\\d+", Pattern.CASE_INSENSITIVE);

    /** 校验必须以 SELECT 或 WITH 开头且后接任意空白（兼容空格、换行与制表符）。 */
    private static final Pattern READONLY_PREFIX_PATTERN = Pattern.compile("^(?:SELECT|WITH)\\s+", Pattern.CASE_INSENSITIVE);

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

        // 将单引号字符串字面量等长脱敏为空格（正确处理 '' 与 \' 转义），供后续语法与表名校验使用
        String masked = maskStringLiterals(cleaned);

        // 3. 禁止多语句注入（剩余文本中不能再出现分号）
        if (masked.contains(";")) {
            return ValidationResult.rejected("安全拦截：检测到多语句分号注入风险");
        }

        // 4. 必须以 SELECT 或 WITH 开头（兼容 SELECT 后直接换行的多行格式化 SQL）
        if (!READONLY_PREFIX_PATTERN.matcher(masked).find()) {
            return ValidationResult.rejected("安全拦截：仅允许执行只读 SELECT 查询语句");
        }

        // 5. 危险关键字与敏感表黑名单拦截
        if (FORBIDDEN_PATTERN.matcher(masked).find()) {
            return ValidationResult.rejected("安全拦截：检测到受限写操作或系统敏感表访问关键字");
        }

        // 5.5 禁止 FROM/JOIN 后使用括号包裹物理表（仅允许子查询 (SELECT / WITH ...)）
        Matcher parenMatcher = PAREN_AFTER_FROM_JOIN_PATTERN.matcher(masked);
        while (parenMatcher.find()) {
            String firstWord = parenMatcher.group(1).toUpperCase(Locale.ROOT);
            if (!"SELECT".equals(firstWord) && !"WITH".equals(firstWord)) {
                return ValidationResult.rejected("安全拦截：禁止使用括号包裹物理表引用，请使用标准 SELECT/JOIN 语法");
            }
        }

        // 5.6 禁止任何 FROM 子句中的逗号隐式多表连接（无论是否白名单表），统一要求显式 JOIN
        if (containsCommaJoinInFromClause(masked)) {
            return ValidationResult.rejected("安全拦截：禁止使用逗号隐式多表连接，请使用显式 JOIN 语法");
        }

        // 6. 严格表名白名单校验：收集 CTE 别名，确保所有物理表引用均在白名单中且无跨库访问
        Set<String> cteNames = new HashSet<>();
        Matcher cteMatcher = CTE_NAME_PATTERN.matcher(masked);
        while (cteMatcher.find()) {
            String cteName = cteMatcher.group(1).toLowerCase(Locale.ROOT);
            if (ALLOWED_TABLE_SET.contains(cteName)) {
                return ValidationResult.rejected("安全拦截：禁止使用与业务表同名的 CTE 别名 " + cteName);
            }
            cteNames.add(cteName);
        }

        int allowedTableRefCount = 0;
        Matcher tableMatcher = TABLE_REF_PATTERN.matcher(masked);
        while (tableMatcher.find()) {
            String rawRef = tableMatcher.group(2).replace("`", "").trim();
            if (rawRef.contains(".")) {
                return ValidationResult.rejected("安全拦截：禁止跨数据库限定访问表 " + rawRef);
            }
            String lowerTable = rawRef.toLowerCase(Locale.ROOT);
            if (ALLOWED_TABLE_SET.contains(lowerTable)) {
                allowedTableRefCount++;
            } else if (!cteNames.contains(lowerTable)) {
                return ValidationResult.rejected("安全拦截：禁止访问非白名单数据表 " + rawRef);
            }
        }
        if (allowedTableRefCount == 0) {
            return ValidationResult.rejected("安全拦截：未引用白名单内的门店业务数据表");
        }

        // 7. 自动补齐 LIMIT 100，防止大表全量拉取导致 OOM 或慢查询
        String safeSql = cleaned;
        if (!LIMIT_PATTERN.matcher(masked).find()) {
            safeSql = safeSql + " LIMIT 100";
        }

        return ValidationResult.passed(safeSql);
    }

    /**
     * 在执行层将 SQL 中引用的所有白名单业务表强制替换为当前门店租户隔离内联视图：
     * {@code (SELECT * FROM <table> WHERE store_id = <storeId>)}，并在重写后执行 Fail-Closed 残余裸表断言。
     */
    public String enforceStoreIsolation(String safeSql, Long storeId) {
        if (!StringUtils.hasText(safeSql) || storeId == null || storeId <= 0) {
            throw new IllegalStateException("缺少有效门店上下文，拒绝执行 AI SQL 查询");
        }

        String masked = maskStringLiterals(safeSql);
        Matcher matcher = ISOLATION_REWRITE_PATTERN.matcher(masked);
        StringBuilder sb = new StringBuilder();
        int lastEnd = 0;
        int rewrittenCount = 0;
        while (matcher.find()) {
            String prefix = safeSql.substring(matcher.start(1), matcher.end(1));
            String tableName = matcher.group(3).toLowerCase(Locale.ROOT);

            sb.append(safeSql, lastEnd, matcher.start());
            sb.append(prefix)
                    .append("(SELECT * FROM ")
                    .append(tableName)
                    .append(" WHERE store_id = ")
                    .append(storeId)
                    .append(")");

            // 若表名后未提供显式别名，自动补齐 AS <tableName>，保证 table.col 引用合法
            if (!hasExplicitAliasAfter(masked, matcher.end())) {
                sb.append(" AS ").append(tableName);
            }
            lastEnd = matcher.end();
            rewrittenCount++;
        }
        sb.append(safeSql, lastEnd, safeSql.length());
        String isolatedSql = sb.toString();

        // Fail-Closed 二次断言：确保至少重写了 1 张业务表，且剩余 SQL 中不存在任何未隔离的裸露业务表名
        if (rewrittenCount == 0) {
            throw new IllegalStateException("安全拦截：未能对查询注入门店隔离条件，已拒绝执行");
        }
        String residual = maskStringLiterals(isolatedSql)
                .replaceAll("(?i)\\(SELECT \\* FROM (?:store_product|sales_order|anomaly_alert|restock_plan|marketing_campaign|ai_chat_log) WHERE store_id = " + storeId + "\\)(?:\\s+AS\\s+(?:store_product|sales_order|anomaly_alert|restock_plan|marketing_campaign|ai_chat_log))?", " ");
        if (BARE_ALLOWED_TABLE_PATTERN.matcher(residual).find()) {
            throw new IllegalStateException("安全拦截：检测到未完成租户隔离的裸露表引用，已拒绝执行");
        }
        return isolatedSql;
    }

    /**
     * 将 SQL 中单引号字符串字面量内部字符等长替换为空格（正确处理 '' 与 \' 两种 MySQL 转义），
     * 保证返回字符串与原 SQL 长度和索引完全一致。
     */
    private String maskStringLiterals(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        boolean inQuote = false;
        int len = sql.length();
        for (int i = 0; i < len; i++) {
            char c = sql.charAt(i);
            if (!inQuote) {
                if (c == '\'') {
                    inQuote = true;
                }
                out.append(c);
            } else {
                if (c == '\\' && i + 1 < len) {
                    out.append("  ");
                    i++;
                } else if (c == '\'') {
                    if (i + 1 < len && sql.charAt(i + 1) == '\'') {
                        out.append("  ");
                        i++;
                    } else {
                        inQuote = false;
                        out.append('\'');
                    }
                } else {
                    out.append(' ');
                }
            }
        }
        return out.toString();
    }

    private boolean hasExplicitAliasAfter(String sql, int index) {
        int i = index;
        int len = sql.length();
        while (i < len && Character.isWhitespace(sql.charAt(i))) {
            i++;
        }
        if (i >= len) {
            return false;
        }
        char ch = sql.charAt(i);
        if (ch == ')' || ch == ',' || ch == ';') {
            return false;
        }
        int start = i;
        if (ch == '`') {
            return true;
        }
        while (i < len && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_')) {
            i++;
        }
        if (i == start) {
            return false;
        }
        String nextWord = sql.substring(start, i).toUpperCase(Locale.ROOT);
        if ("AS".equals(nextWord)) {
            return true;
        }
        return !SQL_CLAUSE_KEYWORDS.contains(nextWord);
    }

    /**
     * 扫描所有 FROM 子句在顶层括号深度（depth=0）是否包含逗号隐式连接（如 FROM sales_order a, other_table b）。
     */
    private boolean containsCommaJoinInFromClause(String maskedSql) {
        Pattern fromPattern = Pattern.compile("\\bFROM\\b", Pattern.CASE_INSENSITIVE);
        Matcher m = fromPattern.matcher(maskedSql);
        int len = maskedSql.length();
        while (m.find()) {
            int i = m.end();
            int depth = 0;
            while (i < len) {
                char c = maskedSql.charAt(i);
                if (c == '(') {
                    depth++;
                    i++;
                } else if (c == ')') {
                    if (depth == 0) {
                        break;
                    }
                    depth--;
                    i++;
                } else if (depth == 0 && c == ',') {
                    return true;
                } else if (depth == 0 && Character.isLetter(c)) {
                    int start = i;
                    while (i < len && (Character.isLetterOrDigit(maskedSql.charAt(i)) || maskedSql.charAt(i) == '_')) {
                        i++;
                    }
                    String word = maskedSql.substring(start, i).toUpperCase(Locale.ROOT);
                    if ("WHERE".equals(word) || "GROUP".equals(word) || "ORDER".equals(word)
                            || "LIMIT".equals(word) || "HAVING".equals(word) || "UNION".equals(word)
                            || "WINDOW".equals(word)) {
                        break;
                    }
                } else {
                    i++;
                }
            }
        }
        return false;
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
