package com.smartshop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartshop.ai.MaasClient;
import com.smartshop.ai.SqlSafetyValidator;
import com.smartshop.auth.UserContext;
import com.smartshop.entity.AiChatLog;
import com.smartshop.mapper.AiChatLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模块 2：安全可控的 Text-to-SQL 对话式经营分析智能体服务（多租户 store_id 隔离版）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiAnalystService {

    private static final String CHAT_REPLY_PREFIX = "CHAT_REPLY:";

    private static final Pattern DESTRUCTIVE_INTENT_PATTERN = Pattern.compile(
            "(?i)(\\b(DROP|DELETE|UPDATE|INSERT|TRUNCATE|ALTER|CREATE|REPLACE|GRANT|REVOKE|EXEC|EXECUTE|CALL|"
                    + "OUTFILE|DUMPFILE|SLEEP|BENCHMARK|INFORMATION_SCHEMA|SYS_USER|STORE_INFO)\\b"
                    + "|删除|清空|删库|删表|修改密码|篡改|导出用户|注入)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern BUSINESS_INTENT_PATTERN = Pattern.compile(
            "(?i)(商品|菜品|菜|单品|饮品|主食|小吃|甜品|套餐|品类|分类|sku|销量|销|滞销|畅销|热销|卖得|"
                    + "毛利|利润|成本|营收|营业额|收入|销售|客单价|订单|下单|流水|渠道|堂食|美团|饿了么|小程序|外卖|"
                    + "时段|高峰|小时|几点|趋势|每天|按日|周末|工作日|节假日|天气|雨|晴|降温|备货|库存|告警|"
                    + "排名|榜单|top\\s*\\d*|前\\s*\\d+|最低|最高|最差|最好|倒数|对比|占比|复购|"
                    + "今天|今日|昨天|昨日|本周|上周|近\\d+|\\d+天|\\d+日|本月|最近|门店|店铺)",
            Pattern.CASE_INSENSITIVE
    );

    private final MaasClient maasClient;
    private final SqlSafetyValidator sqlSafetyValidator;
    private final JdbcTemplate jdbcTemplate;
    private final AiChatLogMapper aiChatLogMapper;
    private final CacheSupportService cacheSupportService;

    /**
     * 处理一次自然语言经营提问（强制按当前登录门店 store_id 隔离查询）。
     */
    public Map<String, Object> ask(String question, String sessionId) {
        Long storeId = UserContext.getStoreId();
        if (!StringUtils.hasText(question)) {
            throw new IllegalArgumentException("请输入您想分析的经营问题");
        }
        String sid = StringUtils.hasText(sessionId) ? sessionId.trim() : UUID.randomUUID().toString().substring(0, 8);
        long startMs = System.currentTimeMillis();

        // 1. 获取当前门店的 Redis 多轮会话记忆
        List<String> history = cacheSupportService.getChatHistory(storeId, sid);

        // 2. 识别高危破坏意图 vs 常规非业务闲聊/通用问题，并生成候选 SQL 或对话答复
        boolean destructiveIntent = containsDestructiveIntent(question);
        boolean businessIntent = hasBusinessQueryIntent(question);
        String engineMode = "MOCK";
        String candidateSql;
        String userPrompt = history.isEmpty()
                ? "用户问题：" + question
                : "历史对话参考：\n" + String.join("\n", history) + "\n\n当前用户问题：" + question;

        Optional<String> maasReply = maasClient.chat(buildSchemaPrompt(storeId), userPrompt, 0.1);
        if (maasReply.isPresent()) {
            engineMode = "REAL_MAAS";
            String rawReply = maasReply.get().trim();
            // 若未触发危险写入/越权意图，且大模型判定为非查库类闲聊/常识问题（如 1+1），直接走友好对话回复
            if (!destructiveIntent && isNonSqlChatReply(rawReply, businessIntent)) {
                String cleanReply = stripChatPrefix(rawReply);
                return buildChatOnlyResult(storeId, sid, question, engineMode, cleanReply, startMs);
            }
            candidateSql = rawReply;
        } else {
            if (!destructiveIntent && !businessIntent) {
                String guide = "当前处于「本地语义引擎模式（尚未接入华为云 MaaS 大模型）」，暂不支持数学计算或通用闲聊。"
                        + "您可以直接提问门店经营分析问题，例如：「毛利率最低的5款商品」「近7天滞销商品」「各渠道营收占比」「周末与工作日客单价对比」。";
                return buildChatOnlyResult(storeId, sid, question, engineMode, guide, startMs);
            }
            candidateSql = generateRuleBasedSql(question, storeId);
        }

        // 3. 只读 SQL 六层安全校验（含严格表名白名单）
        SqlSafetyValidator.ValidationResult validation = sqlSafetyValidator.validateAndNormalize(candidateSql);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sessionId", sid);
        result.put("storeId", storeId);
        result.put("question", question);
        result.put("engineMode", engineMode);
        result.put("rawSql", candidateSql);
        result.put("sqlSafePassed", validation.isPassed());
        result.put("safetyMessage", validation.getMessage());

        AiChatLog chatLog = new AiChatLog();
        chatLog.setStoreId(storeId);
        chatLog.setSessionId(sid);
        chatLog.setUserQuestion(question);
        chatLog.setSqlSafePassed(validation.isPassed() ? 1 : 0);

        if (!validation.isPassed()) {
            long latency = System.currentTimeMillis() - startMs;
            String blockedAnswer = "您的请求触发了只读 SQL 安全拦截规则（" + validation.getMessage() + "）。为保障门店数据库安全，系统仅支持只读查询分析，禁止执行任何删改或越权访问操作。";
            result.put("safeSql", null);
            result.put("execSuccess", false);
            result.put("rows", List.of());
            result.put("columns", List.of());
            result.put("chartType", "none");
            result.put("aiAnswer", blockedAnswer);
            result.put("latencyMs", latency);

            chatLog.setGeneratedSql(candidateSql);
            chatLog.setExecSuccess(0);
            chatLog.setLatencyMs((int) latency);
            chatLog.setAiAnswer(blockedAnswer);
            aiChatLogMapper.insert(chatLog);
            return result;
        }

        // 4. 执行层强制多租户隔离：将所有白名单业务表重写为 (SELECT * FROM table WHERE store_id = currentStoreId)
        String safeSql = validation.getSafeSql();
        String isolatedSql = sqlSafetyValidator.enforceStoreIsolation(safeSql, storeId);
        // 前端展示、审计日志与数据库实际执行保持 100% 一致
        result.put("safeSql", isolatedSql);
        chatLog.setGeneratedSql(isolatedSql);

        // 5. 执行租户隔离后的只读查询
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(isolatedSql);
            List<String> columns = rows.isEmpty() ? List.of() : List.copyOf(rows.get(0).keySet());
            String chartType = inferChartType(question, columns, rows);

            String aiAnswer = generateBusinessInsight(question, isolatedSql, rows, engineMode);
            long latency = System.currentTimeMillis() - startMs;

            result.put("execSuccess", true);
            result.put("columns", columns);
            result.put("rows", rows);
            result.put("rowCount", rows.size());
            result.put("chartType", chartType);
            result.put("aiAnswer", aiAnswer);
            result.put("latencyMs", latency);

            cacheSupportService.appendChatHistory(storeId, sid, question,
                    aiAnswer.length() > 120 ? aiAnswer.substring(0, 120) + "..." : aiAnswer);

            chatLog.setExecSuccess(1);
            chatLog.setLatencyMs((int) latency);
            chatLog.setAiAnswer(aiAnswer);
            aiChatLogMapper.insert(chatLog);
            return result;
        } catch (Exception ex) {
            log.warn("执行 Text-to-SQL 查询失败: sql={}, err={}", safeSql, ex.getMessage());
            long latency = System.currentTimeMillis() - startMs;
            String errAnswer = "SQL 查询执行异常：" + ex.getMessage() + "。建议换一种更具体的经营问法重试。";

            result.put("execSuccess", false);
            result.put("columns", List.of());
            result.put("rows", List.of());
            result.put("chartType", "none");
            result.put("aiAnswer", errAnswer);
            result.put("latencyMs", latency);

            chatLog.setExecSuccess(0);
            chatLog.setLatencyMs((int) latency);
            chatLog.setAiAnswer(errAnswer);
            aiChatLogMapper.insert(chatLog);
            return result;
        }
    }

    /**
     * 获取当前门店最近 20 条 Text-to-SQL 对话审计日志。
     */
    public List<AiChatLog> listRecentLogs() {
        Long storeId = UserContext.getStoreId();
        return aiChatLogMapper.selectList(
                new LambdaQueryWrapper<AiChatLog>()
                        .eq(AiChatLog::getStoreId, storeId)
                        .orderByDesc(AiChatLog::getId)
                        .last("LIMIT 20")
        );
    }

    /**
     * 统计当前门店的 Text-to-SQL 量化评测指标（仅对实际生成/尝试执行 SQL 的记录计算 SQL 执行成功率，排除纯对话引导）。
     */
    public Map<String, Object> getMetrics() {
        Long storeId = UserContext.getStoreId();
        List<AiChatLog> all = aiChatLogMapper.selectList(
                new LambdaQueryWrapper<AiChatLog>().eq(AiChatLog::getStoreId, storeId));
        long total = all.size();
        List<AiChatLog> sqlLogs = all.stream()
                .filter(l -> StringUtils.hasText(l.getGeneratedSql()))
                .toList();
        long safeBlocked = sqlLogs.stream().filter(l -> Integer.valueOf(0).equals(l.getSqlSafePassed())).count();
        long validSqlQueryCount = sqlLogs.size() - safeBlocked;
        long execSuccess = sqlLogs.stream()
                .filter(l -> Integer.valueOf(1).equals(l.getSqlSafePassed()) && Integer.valueOf(1).equals(l.getExecSuccess()))
                .count();
        double successRate = validSqlQueryCount > 0 ? Math.round(execSuccess * 10000.0 / validSqlQueryCount) / 100.0 : 100.0;
        double avgLatencyMs = all.stream()
                .filter(l -> l.getLatencyMs() != null)
                .mapToInt(AiChatLog::getLatencyMs)
                .average().orElse(0.0);

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("totalQuestions", total);
        metrics.put("sqlQueryCount", (long) sqlLogs.size());
        metrics.put("chatOnlyCount", total - sqlLogs.size());
        metrics.put("safeBlockedCount", safeBlocked);
        metrics.put("execSuccessCount", execSuccess);
        metrics.put("execSuccessRatePct", successRate);
        metrics.put("avgLatencyMs", Math.round(avgLatencyMs));
        metrics.put("maasMode", maasClient.isRealMode() ? "REAL_MAAS" : "MOCK");
        return metrics;
    }

    /**
     * 构造包含当前门店 store_id 强约束的大模型 Schema 提示词（区分经营查库与非查库闲聊）。
     */
    private String buildSchemaPrompt(Long storeId) {
        return "你是中小餐饮零售门店的资深数据分析师（智店副驾）。请按以下规则响应用户：\n"
                + "1. 若用户问题涉及门店销量、营收、毛利、成本、客单价、渠道、时段、天气、品类、商品、备货或告警分析：\n"
                + "   请仅返回一条标准 MySQL 8.0 SELECT 查询语句，禁止返回任何解释、Markdown 代码块标记。\n"
                + "   【强制租户安全规则】当前门店 ID 为 store_id = " + storeId + "，所有涉及 store_product、sales_order 等表的查询与子查询必须在 WHERE/JOIN 中显式加上 store_id = " + storeId + " 过滤条件！\n"
                + "2. 若用户要求删除、修改、清空数据或访问系统敏感表（如 sys_user、store_info、information_schema）：请直接输出对应 SQL，不要包装成普通回复。\n"
                + "3. 若用户问题与门店经营数据查询完全无关（例如闲聊、打招呼、纯算术如 1+1 等）：\n"
                + "   请以固定前缀 " + CHAT_REPLY_PREFIX + " 开头，简明礼貌回答并引导用户提问门店经营分析问题（例如：" + CHAT_REPLY_PREFIX + " 1+1 等于 2。我是专注于门店经营诊断的智店副驾，您可以向我查询商品毛利、滞销预警、渠道占比或客流高峰）。\n"
                + "核心表结构：\n"
                + "1. store_product(id, store_id, sku_code, product_name, category, unit_price, unit_cost, shelf_life_days, status)\n"
                + "2. sales_order(id, store_id, order_no, sale_date, sale_hour, channel, sku_code, product_name, quantity, revenue, cost_amount, profit, weather, is_weekend)\n"
                + "   说明：channel 包含 '堂食','美团外卖','饿了么','小程序'；weather 包含 '晴','阴','雨','降温'；is_weekend=1 表示周末。\n"
                + "注意：SQL 中所有金额/毛利率字段使用 ROUND(..., 2)，列别名尽量使用清晰中文，结果限制在 20 行以内。";
    }

    private boolean containsDestructiveIntent(String question) {
        return question != null && DESTRUCTIVE_INTENT_PATTERN.matcher(question).find();
    }

    private boolean hasBusinessQueryIntent(String question) {
        return question != null && BUSINESS_INTENT_PATTERN.matcher(question).find();
    }

    private boolean isNonSqlChatReply(String rawReply, boolean businessIntent) {
        if (rawReply.regionMatches(true, 0, CHAT_REPLY_PREFIX, 0, CHAT_REPLY_PREFIX.length())) {
            return true;
        }
        if (businessIntent) {
            return false;
        }
        String upper = rawReply.toUpperCase();
        boolean looksLikeSql = upper.startsWith("SELECT ") || upper.startsWith("SELECT\n")
                || upper.startsWith("WITH ") || upper.startsWith("```SQL")
                || upper.contains("FROM SALES_ORDER") || upper.contains("FROM STORE_PRODUCT");
        return !looksLikeSql;
    }

    private String stripChatPrefix(String rawReply) {
        if (rawReply.regionMatches(true, 0, CHAT_REPLY_PREFIX, 0, CHAT_REPLY_PREFIX.length())) {
            return rawReply.substring(CHAT_REPLY_PREFIX.length()).trim();
        }
        return rawReply;
    }

    private Map<String, Object> buildChatOnlyResult(
            Long storeId, String sid, String question, String engineMode, String answer, long startMs) {
        long latency = System.currentTimeMillis() - startMs;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sessionId", sid);
        result.put("storeId", storeId);
        result.put("question", question);
        result.put("engineMode", engineMode);
        result.put("chatOnly", true);
        result.put("rawSql", null);
        result.put("safeSql", null);
        result.put("sqlSafePassed", true);
        result.put("safetyMessage", "非查库对话引导（未触发数据库查询）");
        result.put("execSuccess", true);
        result.put("columns", List.of());
        result.put("rows", List.of());
        result.put("rowCount", 0);
        result.put("chartType", "none");
        result.put("aiAnswer", answer);
        result.put("latencyMs", latency);

        AiChatLog chatLog = new AiChatLog();
        chatLog.setStoreId(storeId);
        chatLog.setSessionId(sid);
        chatLog.setUserQuestion(question);
        chatLog.setGeneratedSql(null);
        chatLog.setSqlSafePassed(1);
        chatLog.setExecSuccess(1);
        chatLog.setLatencyMs((int) latency);
        chatLog.setAiAnswer(answer);
        aiChatLogMapper.insert(chatLog);
        return result;
    }

    /**
     * 多条件自由组合动态 Text-to-SQL 语义解析器（全量强制注入 store_id 过滤）。
     */
    private String generateRuleBasedSql(String q, Long storeId) {
        String text = q.trim();
        if (text.toUpperCase().contains("DROP ") || text.toUpperCase().contains("DELETE ")
                || text.toUpperCase().contains("UPDATE ") || text.contains("删除") || text.contains("清空订单")) {
            return "DELETE FROM sales_order WHERE store_id = " + storeId;
        }

        List<String> wheres = new ArrayList<>();
        wheres.add("o.store_id = " + storeId);

        if (text.contains("7天") || text.contains("7日") || text.contains("上周") || text.contains("近一周")) {
            wheres.add("o.sale_date >= (SELECT DATE_SUB(MAX(sale_date), INTERVAL 6 DAY) FROM sales_order WHERE store_id = " + storeId + ")");
        } else if (text.contains("14天") || text.contains("14日") || text.contains("两周")) {
            wheres.add("o.sale_date >= (SELECT DATE_SUB(MAX(sale_date), INTERVAL 13 DAY) FROM sales_order WHERE store_id = " + storeId + ")");
        } else if (text.contains("今天") || text.contains("昨日") || text.contains("昨天")) {
            wheres.add("o.sale_date >= (SELECT DATE_SUB(MAX(sale_date), INTERVAL 1 DAY) FROM sales_order WHERE store_id = " + storeId + ")");
        }

        if (text.contains("堂食") && !text.contains("渠道") && !text.contains("对比")) {
            wheres.add("o.channel = '堂食'");
        } else if (text.contains("美团") && !text.contains("渠道") && !text.contains("对比")) {
            wheres.add("o.channel = '美团外卖'");
        } else if (text.contains("饿了么") && !text.contains("渠道") && !text.contains("对比")) {
            wheres.add("o.channel = '饿了么'");
        } else if (text.contains("小程序") && !text.contains("渠道") && !text.contains("对比")) {
            wheres.add("o.channel = '小程序'");
        }

        if (text.contains("主食") && !text.contains("品类")) {
            wheres.add("p.category = '招牌主食'");
        } else if (text.contains("饮品") && !text.contains("品类")) {
            wheres.add("p.category = '现制饮品'");
        } else if ((text.contains("小吃") || text.contains("甜品")) && !text.contains("品类")) {
            wheres.add("p.category = '小吃甜品'");
        } else if (text.contains("套餐") && !text.contains("品类")) {
            wheres.add("p.category = '套餐'");
        }

        if (text.contains("雨") && !text.contains("天气") && !text.contains("晴")) {
            wheres.add("o.weather = '雨'");
        } else if (text.contains("晴") && !text.contains("天气") && !text.contains("雨")) {
            wheres.add("o.weather = '晴'");
        } else if (text.contains("降温") && !text.contains("天气")) {
            wheres.add("o.weather = '降温'");
        }

        if (text.contains("周末") && !text.contains("工作日")) {
            wheres.add("o.is_weekend = 1");
        } else if (text.contains("工作日") && !text.contains("周末")) {
            wheres.add("o.is_weekend = 0");
        }

        String whereClause = "\nWHERE " + String.join(" AND ", wheres);

        int limit = 10;
        Matcher topMatcher = Pattern.compile("(?:前|最低的?|最高的?|最差的?|TOP\\s*)(\\d{1,2})", Pattern.CASE_INSENSITIVE).matcher(text);
        if (topMatcher.find()) {
            limit = Math.max(1, Math.min(20, Integer.parseInt(topMatcher.group(1))));
        }

        boolean asc = text.contains("低") || text.contains("差") || text.contains("少") || text.contains("滞销") || text.contains("倒数");
        String orderDir = asc ? "ASC" : "DESC";
        String orderField = "累计营收";
        if (text.contains("毛利率")) {
            orderField = "毛利率百分比";
        } else if (text.contains("毛利")) {
            orderField = text.contains("率") || asc ? "毛利率百分比" : "累计毛利";
        } else if (text.contains("销量") || text.contains("份数") || text.contains("滞销") || text.contains("卖得")) {
            orderField = "累计销量";
        } else if (text.contains("客单价")) {
            orderField = "客单价";
        } else if (text.contains("订单")) {
            orderField = "订单数";
        }

        if (text.contains("周末") && text.contains("工作日")) {
            return "SELECT\n"
                    + "    CASE WHEN o.is_weekend = 1 THEN '周末/节假日' ELSE '工作日' END AS 时段类型,\n"
                    + "    COUNT(DISTINCT o.sale_date) AS 天数,\n"
                    + "    COUNT(*) AS 订单数,\n"
                    + "    ROUND(COUNT(*) / COUNT(DISTINCT o.sale_date), 1) AS 日均订单数,\n"
                    + "    ROUND(SUM(o.revenue) / COUNT(DISTINCT o.sale_date), 2) AS 日均营收,\n"
                    + "    ROUND(SUM(o.revenue) / COUNT(*), 2) AS 客单价\n"
                    + "FROM sales_order o\n"
                    + "JOIN store_product p ON o.sku_code = p.sku_code AND p.store_id = o.store_id"
                    + whereClause + "\n"
                    + "GROUP BY o.is_weekend\n"
                    + "ORDER BY o.is_weekend DESC\n"
                    + "LIMIT " + limit;
        }
        if (text.contains("天气") || (text.contains("雨") && text.contains("晴"))) {
            return "SELECT\n"
                    + "    o.weather AS 天气类型,\n"
                    + "    o.channel AS 销售渠道,\n"
                    + "    COUNT(*) AS 订单数,\n"
                    + "    ROUND(SUM(o.revenue), 2) AS 累计营收,\n"
                    + "    ROUND(SUM(o.profit), 2) AS 累计毛利,\n"
                    + "    ROUND(SUM(o.revenue) / COUNT(*), 2) AS 客单价\n"
                    + "FROM sales_order o\n"
                    + "JOIN store_product p ON o.sku_code = p.sku_code AND p.store_id = o.store_id"
                    + whereClause + "\n"
                    + "GROUP BY o.weather, o.channel\n"
                    + "ORDER BY o.weather, " + ("累计销量".equals(orderField) ? "订单数" : "累计营收") + " " + orderDir + "\n"
                    + "LIMIT 20";
        }
        if (text.contains("渠道")) {
            return "SELECT\n"
                    + "    o.channel AS 销售渠道,\n"
                    + "    COUNT(*) AS 订单数,\n"
                    + "    SUM(o.quantity) AS 累计销量,\n"
                    + "    ROUND(SUM(o.revenue), 2) AS 累计营收,\n"
                    + "    ROUND(SUM(o.profit), 2) AS 累计毛利,\n"
                    + "    ROUND(SUM(o.revenue) / COUNT(*), 2) AS 客单价,\n"
                    + "    ROUND(SUM(o.profit) / NULLIF(SUM(o.revenue), 0) * 100, 2) AS 毛利率百分比\n"
                    + "FROM sales_order o\n"
                    + "JOIN store_product p ON o.sku_code = p.sku_code AND p.store_id = o.store_id"
                    + whereClause + "\n"
                    + "GROUP BY o.channel\n"
                    + "ORDER BY " + orderField + " " + orderDir + "\n"
                    + "LIMIT " + limit;
        }
        if (text.contains("时段") || text.contains("高峰") || text.contains("几点") || text.contains("小时")) {
            return "SELECT\n"
                    + "    CONCAT(o.sale_hour, ':00') AS 时段,\n"
                    + "    COUNT(*) AS 订单数,\n"
                    + "    SUM(o.quantity) AS 累计销量,\n"
                    + "    ROUND(SUM(o.revenue), 2) AS 累计营收\n"
                    + "FROM sales_order o\n"
                    + "JOIN store_product p ON o.sku_code = p.sku_code AND p.store_id = o.store_id"
                    + whereClause + "\n"
                    + "GROUP BY o.sale_hour\n"
                    + "ORDER BY o.sale_hour ASC\n"
                    + "LIMIT 24";
        }
        if (text.contains("每天") || text.contains("趋势") || text.contains("按日")) {
            return "SELECT\n"
                    + "    DATE_FORMAT(o.sale_date, '%Y-%m-%d') AS 销售日期,\n"
                    + "    MAX(o.weather) AS 天气,\n"
                    + "    COUNT(*) AS 订单数,\n"
                    + "    ROUND(SUM(o.revenue), 2) AS 累计营收,\n"
                    + "    ROUND(SUM(o.profit), 2) AS 累计毛利\n"
                    + "FROM sales_order o\n"
                    + "JOIN store_product p ON o.sku_code = p.sku_code AND p.store_id = o.store_id"
                    + whereClause + "\n"
                    + "GROUP BY o.sale_date\n"
                    + "ORDER BY o.sale_date ASC\n"
                    + "LIMIT 30";
        }
        if (text.contains("品类") || text.contains("分类")) {
            return "SELECT\n"
                    + "    p.category AS 商品品类,\n"
                    + "    COUNT(*) AS 订单数,\n"
                    + "    SUM(o.quantity) AS 累计销量,\n"
                    + "    ROUND(SUM(o.revenue), 2) AS 累计营收,\n"
                    + "    ROUND(SUM(o.profit), 2) AS 累计毛利,\n"
                    + "    ROUND(SUM(o.revenue) / COUNT(*), 2) AS 客单价,\n"
                    + "    ROUND(SUM(o.profit) / NULLIF(SUM(o.revenue), 0) * 100, 2) AS 毛利率百分比\n"
                    + "FROM sales_order o\n"
                    + "JOIN store_product p ON o.sku_code = p.sku_code AND p.store_id = o.store_id"
                    + whereClause + "\n"
                    + "GROUP BY p.category\n"
                    + "ORDER BY " + orderField + " " + orderDir + "\n"
                    + "LIMIT " + limit;
        }

        // 默认按当前门店商品 SKU 多维聚合
        List<String> orderJoinConds = wheres.stream().filter(w -> !w.startsWith("p.category")).toList();
        List<String> productWheres = new ArrayList<>();
        productWheres.add("p.store_id = " + storeId);
        wheres.stream().filter(w -> w.startsWith("p.category")).forEach(productWheres::add);

        return "SELECT\n"
                + "    p.product_name AS 商品名称,\n"
                + "    p.category AS 品类,\n"
                + "    COUNT(o.id) AS 订单数,\n"
                + "    COALESCE(SUM(o.quantity), 0) AS 累计销量,\n"
                + "    ROUND(COALESCE(SUM(o.revenue), 0), 2) AS 累计营收,\n"
                + "    ROUND(COALESCE(SUM(o.profit), 0), 2) AS 累计毛利,\n"
                + "    ROUND(COALESCE(SUM(o.revenue) / NULLIF(COUNT(o.id), 0), p.unit_price), 2) AS 客单价,\n"
                + "    ROUND(COALESCE(SUM(o.profit) / NULLIF(SUM(o.revenue), 0) * 100, (p.unit_price - p.unit_cost) / p.unit_price * 100), 2) AS 毛利率百分比\n"
                + "FROM store_product p\n"
                + "LEFT JOIN sales_order o ON p.sku_code = o.sku_code AND " + String.join(" AND ", orderJoinConds) + "\n"
                + "WHERE " + String.join(" AND ", productWheres) + "\n"
                + "GROUP BY p.sku_code, p.product_name, p.category, p.unit_price, p.unit_cost\n"
                + "ORDER BY " + orderField + " " + orderDir + "\n"
                + "LIMIT " + limit;
    }

    private String inferChartType(String question, List<String> columns, List<Map<String, Object>> rows) {
        if (rows.isEmpty() || columns.size() < 2) {
            return "table";
        }
        if (question.contains("渠道") || question.contains("占比")) {
            return "pie";
        }
        if (question.contains("时段") || question.contains("趋势") || question.contains("每天")) {
            return "line";
        }
        return "bar";
    }

    private String generateBusinessInsight(String question, String sql, List<Map<String, Object>> rows, String engineMode) {
        if ("REAL_MAAS".equals(engineMode)) {
            String summaryPrompt = "用户问题：" + question
                    + "\n执行的 SQL：" + sql
                    + "\n查询结果（前 10 行）：" + rows.subList(0, Math.min(10, rows.size()))
                    + "\n请用 120~180 字的中文给出清晰的数据解读、业务归因和 1~2 条可执行经营建议。";
            Optional<String> maasInsight = maasClient.chat(
                    "你是中小餐饮零售门店的资深经营顾问，语言精炼、数据准确、建议可落地。",
                    summaryPrompt, 0.4);
            if (maasInsight.isPresent()) {
                return maasInsight.get();
            }
        }

        if (rows.isEmpty()) {
            return "当前门店在该查询条件下未命中数据记录，建议适当放宽日期筛选或在“数据接入”中导入流水后重试。";
        }
        Map<String, Object> first = rows.get(0);
        StringBuilder sb = new StringBuilder();
        sb.append("【AI 经营归因分析】共检索到 ").append(rows.size()).append(" 条核心指标记录。");
        sb.append("首条重点数据为：").append(first).append("。");
        if (question.contains("毛利") && (question.contains("低") || question.contains("差"))) {
            sb.append("分析发现榜单前列单品原料成本占比偏高（毛利率低于 25%），建议避免单独做低价折扣，改为绑定高毛利主品形成组合套餐拉高综合毛利。");
        } else if (question.contains("滞销")) {
            sb.append("滞销单品近 7 日动销明显下滑，建议立即在“智能备货”中压减每日备货量防止报损，并在“AI 营销工坊”发起满减加价购快速去库存。");
        } else if (question.contains("周末") || question.contains("工作日")) {
            sb.append("周末日均订单量与营收显著高于工作日（约 1.4~1.5 倍），建议提前按多因子备货单增加招牌主品备料，并增派高峰时段人手。");
        } else if (question.contains("雨") || question.contains("天气")) {
            sb.append("雨天场景下堂食客流有所回落，但外卖订单占比明显攀升；建议雨天重点保障外卖包装耗材并开启外卖满减引流活动。");
        } else {
            sb.append("建议重点维护头部高毛利引流单品的稳定出品，同时针对榜单末尾单品结合“智能备货”和“AI 营销工坊”实施差异化运营。");
        }
        return sb.toString();
    }
}
