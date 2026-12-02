package com.smartshop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartshop.ai.MaasClient;
import com.smartshop.ai.SqlSafetyValidator;
import com.smartshop.auth.UserContext;
import com.smartshop.config.AiSqlExecutionConfig;
import com.smartshop.config.SmartShopProperties;
import com.smartshop.entity.AiChatLog;
import com.smartshop.entity.StoreInfo;
import com.smartshop.entity.StoreProduct;
import com.smartshop.mapper.AiChatLogMapper;
import com.smartshop.mapper.SalesOrderMapper;
import com.smartshop.mapper.StoreInfoMapper;
import com.smartshop.mapper.StoreProductMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.SQLSyntaxErrorException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模块 2：安全可控的 Text-to-SQL 对话式经营分析智能体服务（多租户 store_id 隔离 + 动态值域注入 + 只读执行边界版）。
 */
@Slf4j
@Service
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
    private final JdbcTemplate aiReadonlyJdbcTemplate;
    private final AiChatLogMapper aiChatLogMapper;
    private final CacheSupportService cacheSupportService;
    private final SalesOrderMapper salesOrderMapper;
    private final StoreProductMapper storeProductMapper;
    private final StoreInfoMapper storeInfoMapper;
    private final SmartShopProperties properties;

    @Autowired
    public AiAnalystService(
            MaasClient maasClient,
            SqlSafetyValidator sqlSafetyValidator,
            @Qualifier(AiSqlExecutionConfig.BEAN_NAME) JdbcTemplate aiReadonlyJdbcTemplate,
            AiChatLogMapper aiChatLogMapper,
            CacheSupportService cacheSupportService,
            SalesOrderMapper salesOrderMapper,
            StoreProductMapper storeProductMapper,
            StoreInfoMapper storeInfoMapper,
            SmartShopProperties properties) {
        this.maasClient = maasClient;
        this.sqlSafetyValidator = sqlSafetyValidator;
        this.aiReadonlyJdbcTemplate = aiReadonlyJdbcTemplate;
        this.aiChatLogMapper = aiChatLogMapper;
        this.cacheSupportService = cacheSupportService;
        this.salesOrderMapper = salesOrderMapper;
        this.storeProductMapper = storeProductMapper;
        this.storeInfoMapper = storeInfoMapper;
        this.properties = properties;
    }

    /** 兼容既有单元测试的 5 参构造器。 */
    public AiAnalystService(
            MaasClient maasClient,
            SqlSafetyValidator sqlSafetyValidator,
            JdbcTemplate aiReadonlyJdbcTemplate,
            AiChatLogMapper aiChatLogMapper,
            CacheSupportService cacheSupportService) {
        this(maasClient, sqlSafetyValidator, aiReadonlyJdbcTemplate, aiChatLogMapper, cacheSupportService,
                null, null, null, new SmartShopProperties());
    }

    /**
     * 处理一次自然语言经营提问（强制按当前登录门店 store_id 隔离查询，施加只读与超时边界）。
     */
    public Map<String, Object> ask(String question, String sessionId) {
        Long storeId = UserContext.getStoreId();
        if (!StringUtils.hasText(question)) {
            throw new IllegalArgumentException("请输入您想分析的经营问题");
        }
        String sid = StringUtils.hasText(sessionId) ? sessionId.trim() : UUID.randomUUID().toString().substring(0, 8);
        long startMs = System.currentTimeMillis();

        // 1. 加载当前门店 Redis 多轮会话记忆 & 动态真实值域上下文（渠道、品类、日期跨度、商品名）
        List<String> history = cacheSupportService.getChatHistory(storeId, sid);
        StoreSchemaContext storeCtx = loadStoreSchemaContext(storeId);

        // 2. 识别高危破坏意图 vs 常规非业务闲聊/通用问题，并生成候选 SQL 或对话答复
        boolean destructiveIntent = containsDestructiveIntent(question);
        boolean businessIntent = hasBusinessQueryIntent(question) || matchesStoreProductName(question, storeCtx);
        String engineMode = "MOCK";
        boolean maasDegraded = false;
        String degradedReason = null;
        String candidateSql;
        String userPrompt = history.isEmpty()
                ? "用户问题：" + question
                : "历史对话参考：\n" + String.join("\n", history) + "\n\n当前用户问题：" + question;

        String schemaPrompt = buildSchemaPrompt(storeId, storeCtx);
        MaasClient.CallResult maasCall = maasClient.chatWithMeta(schemaPrompt, userPrompt, 0.1);
        if (maasCall.isSuccess()) {
            engineMode = "REAL_MAAS";
            String rawReply = maasCall.getContent().trim();
            // 若未触发危险写入/越权意图，且大模型判定为非查库类闲聊/常识问题（如 1+1），直接走友好对话回复
            if (!destructiveIntent && isNonSqlChatReply(rawReply, businessIntent)) {
                String cleanReply = stripChatPrefix(rawReply);
                return buildChatOnlyResult(storeId, sid, question, engineMode, cleanReply, startMs);
            }
            candidateSql = rawReply;
        } else {
            if (maasCall.isRealConfigured()) {
                maasDegraded = true;
                degradedReason = maasCall.getErrorMessage();
            }
            if (!destructiveIntent && !businessIntent) {
                String guide = maasDegraded
                        ? "当前华为云 MaaS 调用发生降级（" + degradedReason + "），已切换至本地语义引擎。您可以直接提问门店经营分析问题，例如：「毛利率最低的5款商品」「近7天滞销商品」「各渠道营收占比」。"
                        : "当前处于「本地语义引擎模式（尚未接入华为云 MaaS 大模型）」，暂不支持数学计算或通用闲聊。"
                                + "您可以直接提问门店经营分析问题，例如：「毛利率最低的5款商品」「近7天滞销商品」「各渠道营收占比」「周末与工作日客单价对比」。";
                return buildChatOnlyResult(storeId, sid, question, engineMode, guide, startMs);
            }
            candidateSql = generateRuleBasedSql(question, storeId, storeCtx);
        }

        // 3. 只读 SQL 六层安全校验（含严格表名白名单）—— 安全拦截直接结束，绝不触发重试
        SqlSafetyValidator.ValidationResult validation = sqlSafetyValidator.validateAndNormalize(candidateSql);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sessionId", sid);
        result.put("storeId", storeId);
        result.put("question", question);
        result.put("engineMode", engineMode);
        result.put("degraded", maasDegraded);
        result.put("degradedReason", degradedReason);
        result.put("selfCorrected", false);
        result.put("readonlyIsolated", properties != null && properties.getAiSql().hasDedicatedReadonlyAccount());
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
        result.put("safeSql", isolatedSql);
        chatLog.setGeneratedSql(isolatedSql);

        // 5. 在受限只读/超时边界内执行查询；仅在真实 MaaS 模式下遇到可修复 SQL 语法错误时执行最多 1 次安全重试
        try {
            List<Map<String, Object>> rows;
            try {
                rows = aiReadonlyJdbcTemplate.queryForList(isolatedSql);
            } catch (Exception firstEx) {
                if ("REAL_MAAS".equals(engineMode) && isRepairableSqlSyntaxError(firstEx)) {
                    Optional<String> repairedRaw = attemptSingleSyntaxRepair(
                            storeId, storeCtx, question, safeSql, firstEx.getMessage());
                    if (repairedRaw.isPresent()) {
                        SqlSafetyValidator.ValidationResult retryVal = sqlSafetyValidator.validateAndNormalize(repairedRaw.get());
                        if (retryVal.isPassed()) {
                            String retryIsolated = sqlSafetyValidator.enforceStoreIsolation(retryVal.getSafeSql(), storeId);
                            rows = aiReadonlyJdbcTemplate.queryForList(retryIsolated);
                            isolatedSql = retryIsolated;
                            result.put("safeSql", isolatedSql);
                            result.put("selfCorrected", true);
                            chatLog.setGeneratedSql(isolatedSql);
                        } else {
                            log.warn("SQL 语法自愈候选未通过安全沙箱校验，已放弃执行: {}", retryVal.getMessage());
                            throw firstEx;
                        }
                    } else {
                        throw firstEx;
                    }
                } else {
                    throw firstEx;
                }
            }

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
        metrics.put("readonlyIsolated", properties != null && properties.getAiSql().hasDedicatedReadonlyAccount());
        metrics.put("queryTimeoutSeconds", properties != null ? properties.getAiSql().getQueryTimeoutSeconds() : 5);
        return metrics;
    }

    /**
     * 动态读取当前门店真实存在的渠道、品类、天气、商品样例与流水日期范围，彻底适配异构导入账单。
     */
    StoreSchemaContext loadStoreSchemaContext(Long storeId) {
        String storeName = "当前门店";
        String marginThreshold = "25.0";
        if (storeInfoMapper != null) {
            StoreInfo info = storeInfoMapper.selectById(storeId);
            if (info != null) {
                if (StringUtils.hasText(info.getStoreName())) {
                    storeName = info.getStoreName();
                }
                if (info.getMarginThreshold() != null) {
                    marginThreshold = info.getMarginThreshold().stripTrailingZeros().toPlainString();
                }
            }
        }

        String minDate = null;
        String maxDate = null;
        List<String> channels = List.of();
        List<String> weathers = List.of();
        if (salesOrderMapper != null) {
            Map<String, Object> range = salesOrderMapper.selectDateRangeSummary(storeId);
            if (range != null) {
                minDate = range.get("minDate") == null ? null : String.valueOf(range.get("minDate"));
                maxDate = range.get("maxDate") == null ? null : String.valueOf(range.get("maxDate"));
            }
            List<String> ch = salesOrderMapper.selectDistinctChannels(storeId);
            if (ch != null) {
                channels = ch;
            }
            List<String> ws = salesOrderMapper.selectDistinctWeathers(storeId);
            if (ws != null) {
                weathers = ws;
            }
        }

        Set<String> categorySet = new LinkedHashSet<>();
        List<String> productNames = new ArrayList<>();
        if (storeProductMapper != null) {
            // 放宽至 300 条以覆盖中大型菜单（如 91~145 款 SKU 的异构账单），Prompt 拼接仍只抽样前 12 个不增加 Token 开销
            List<StoreProduct> products = storeProductMapper.selectList(
                    new LambdaQueryWrapper<StoreProduct>()
                            .eq(StoreProduct::getStoreId, storeId)
                            .eq(StoreProduct::getStatus, 1)
                            .orderByAsc(StoreProduct::getSkuCode)
                            .last("LIMIT 300")
            );
            if (products != null) {
                for (StoreProduct p : products) {
                    if (StringUtils.hasText(p.getCategory()) && categorySet.size() < 15) {
                        categorySet.add(p.getCategory().trim());
                    }
                    if (StringUtils.hasText(p.getProductName())) {
                        productNames.add(p.getProductName().trim());
                    }
                }
            }
        }

        return new StoreSchemaContext(
                storeName,
                marginThreshold,
                minDate,
                maxDate,
                channels,
                List.copyOf(categorySet),
                weathers,
                productNames
        );
    }

    /**
     * 构造包含当前门店 store_id 强约束与真实动态值域的大模型 Schema 提示词。
     */
    String buildSchemaPrompt(Long storeId, StoreSchemaContext ctx) {
        String dateRangeDesc = (StringUtils.hasText(ctx.minDate) && StringUtils.hasText(ctx.maxDate))
                ? (ctx.minDate + " 至 " + ctx.maxDate)
                : "暂无订单流水";
        String channelsDesc = ctx.channels.isEmpty() ? "暂无" : String.join("、", ctx.channels);
        String categoriesDesc = ctx.categories.isEmpty() ? "暂无" : String.join("、", ctx.categories);
        String weathersDesc = ctx.weathers.isEmpty() ? "晴" : String.join("、", ctx.weathers);
        List<String> sampleProducts = ctx.productNames.subList(0, Math.min(12, ctx.productNames.size()));
        String productsDesc = sampleProducts.isEmpty() ? "暂无" : String.join("、", sampleProducts);

        return "你是中小餐饮零售门店的资深数据分析师（智店副驾）。请按以下规则响应用户：\n"
                + "1. 若用户问题涉及门店销量、营收、毛利、成本、客单价、渠道、时段、天气、品类、商品、备货或告警分析：\n"
                + "   请仅返回一条标准 MySQL 8.0 SELECT 查询语句，禁止返回任何解释、Markdown 代码块标记。\n"
                + "   【强制租户安全规则】当前门店 ID 为 store_id = " + storeId + "，所有涉及 store_product、sales_order 等表的查询与子查询必须在 WHERE/JOIN 中显式加上 store_id = " + storeId + " 过滤条件！\n"
                + "   【时间窗口口径】请始终以当前门店最新销售日期 (SELECT MAX(sale_date) FROM sales_order WHERE store_id = " + storeId + ") 作为“今天/最近”基准，不要使用 CURDATE() 以防历史账单查出空集。\n"
                + "2. 若用户要求删除、修改、清空数据或访问系统敏感表（如 sys_user、store_info、information_schema）：请直接输出对应 SQL，不要包装成普通回复。\n"
                + "3. 若用户问题与门店经营数据查询完全无关（例如闲聊、打招呼、纯算术如 1+1 等）：\n"
                + "   请以固定前缀 " + CHAT_REPLY_PREFIX + " 开头，简明礼貌回答并引导用户提问门店经营分析问题。\n"
                + "核心表结构：\n"
                + "1. store_product(id, store_id, sku_code, product_name, category, unit_price, unit_cost, shelf_life_days, status)\n"
                + "2. sales_order(id, store_id, order_no, sale_date, sale_hour, channel, sku_code, product_name, quantity, revenue, cost_amount, profit, weather, is_weekend)\n"
                + "当前门店（「" + ctx.storeName + "」，低毛利红线 " + ctx.marginThreshold + "%）真实业务值域（请严格按以下真实取值过滤，勿臆造不存在的中文或英文枚举）：\n"
                + "- 流水日期范围：" + dateRangeDesc + "\n"
                + "- 真实渠道取值（channel）：" + channelsDesc + "\n"
                + "- 真实品类取值（category）：" + categoriesDesc + "\n"
                + "- 真实天气取值（weather）：" + weathersDesc + "\n"
                + "- 典型商品名样例（product_name）：" + productsDesc + "\n"
                + "注意：遵循 MySQL 8.0 ONLY_FULL_GROUP_BY 规范，所有金额/毛利率字段使用 ROUND(..., 2)，列别名尽量使用清晰中文，结果限制在 20 行以内。";
    }

    /**
     * 仅对数据库语法/列/分组类错误允许最多 1 次模型自愈；超时、连接中断或安全拒绝绝不重试。
     */
    boolean isRepairableSqlSyntaxError(Throwable ex) {
        if (ex == null) {
            return false;
        }
        if (ex instanceof BadSqlGrammarException) {
            return true;
        }
        Throwable cur = ex;
        while (cur != null) {
            if (cur instanceof SQLSyntaxErrorException) {
                return true;
            }
            String msg = cur.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (lower.contains("unknown column")
                        || lower.contains("only_full_group_by")
                        || lower.contains("syntax error")
                        || lower.contains("you have an error in your sql syntax")
                        || lower.contains("ambiguous")) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }

    private Optional<String> attemptSingleSyntaxRepair(
            Long storeId, StoreSchemaContext ctx, String question, String failedSql, String dbError) {
        String safeErr = dbError == null ? "SQL 语法错误" : dbError.replaceAll("[\\r\\n]+", " ");
        if (safeErr.length() > 260) {
            safeErr = safeErr.substring(0, 260);
        }
        String repairPrompt = "原用户问题：" + question + "\n"
                + "刚才生成的 SQL 在 MySQL 8.0 执行失败：\n" + failedSql + "\n"
                + "数据库报错信息：" + safeErr + "\n"
                + "请仅返回一条修复后的标准 MySQL 8.0 只读 SELECT 语句（禁止 Markdown 标记与解释，仍需严格遵守 store_id = "
                + storeId + " 与 ONLY_FULL_GROUP_BY 规范）。";
        MaasClient.CallResult retryCall = maasClient.chatWithMeta(buildSchemaPrompt(storeId, ctx), repairPrompt, 0.05);
        return retryCall.isSuccess() ? Optional.of(retryCall.getContent().trim()) : Optional.empty();
    }

    private boolean matchesStoreProductName(String question, StoreSchemaContext ctx) {
        if (!StringUtils.hasText(question) || ctx == null || ctx.productNames.isEmpty()) {
            return false;
        }
        for (String name : ctx.productNames) {
            if (name.length() >= 2 && question.contains(name)) {
                return true;
            }
        }
        return false;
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
     * 多条件自由组合动态 Text-to-SQL 语义解析器（支持动态匹配当前门店真实商品名、渠道与品类）。
     */
    private String generateRuleBasedSql(String q, Long storeId, StoreSchemaContext ctx) {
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

        // 若提问精准提及了当前门店某款在售商品（例如从经营告警“AI 归因”直达），添加商品过滤条件
        String matchedProduct = findMentionedProduct(text, ctx);
        if (matchedProduct != null) {
            wheres.add("o.product_name = '" + escapeSqlLiteral(matchedProduct) + "'");
        }

        // 动态匹配当前门店真实存在的渠道取值
        if (!text.contains("各渠道") && !text.contains("对比") && ctx != null) {
            for (String ch : ctx.channels) {
                if (ch.length() >= 2 && text.contains(ch)) {
                    wheres.add("o.channel = '" + escapeSqlLiteral(ch) + "'");
                    break;
                }
            }
        }

        // 动态匹配当前门店真实存在的品类取值
        if (!text.contains("品类") && ctx != null) {
            for (String cat : ctx.categories) {
                if (cat.length() >= 2 && text.contains(cat)) {
                    wheres.add("p.category = '" + escapeSqlLiteral(cat) + "'");
                    break;
                }
            }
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
                    + "    SUM(o.quantity) AS 累计销量,\n"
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
        List<String> orderJoinConds = wheres.stream()
                .filter(w -> !w.startsWith("p.category") && !w.startsWith("o.product_name"))
                .toList();
        List<String> productWheres = new ArrayList<>();
        productWheres.add("p.store_id = " + storeId);
        if (matchedProduct != null) {
            productWheres.add("p.product_name = '" + escapeSqlLiteral(matchedProduct) + "'");
        }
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

    private String findMentionedProduct(String text, StoreSchemaContext ctx) {
        if (!StringUtils.hasText(text) || ctx == null || ctx.productNames.isEmpty()) {
            return null;
        }
        // 优先匹配名称更长的商品，避免短词误命中
        return ctx.productNames.stream()
                .filter(name -> name.length() >= 2 && text.contains(name))
                .max((a, b) -> Integer.compare(a.length(), b.length()))
                .orElse(null);
    }

    private String escapeSqlLiteral(String val) {
        return val.replace("'", "''");
    }

    private String inferChartType(String question, List<String> columns, List<Map<String, Object>> rows) {
        if (rows.isEmpty() || columns.size() < 2) {
            return "table";
        }
        if (question.contains("渠道") || question.contains("占比")) {
            return "pie";
        }
        if (question.contains("时段") || question.contains("趋势") || question.contains("每天") || question.contains("按日")) {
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
            sb.append("分析发现榜单前列单品原料成本占比偏高，建议在「AI 营销工坊」禁止单品直降，改为与高毛利明星主品组合搭售并核算综合毛利率。");
        } else if (question.contains("滞销")) {
            sb.append("滞销单品近期动销偏弱，建议立即在「智能备货」中核对近 7 日营业日均值防报损，并在「AI 营销工坊」配置可核算毛利的去库存方案。");
        } else if (question.contains("周末") || question.contains("工作日")) {
            sb.append("周末与工作日客流存在结构性差异，建议在「智能备货」中结合真实营业日周期系数动态调整备料并合理排班。");
        } else if (question.contains("雨") || question.contains("天气")) {
            sb.append("不同天气条件下各渠道订单结构存在差异，建议重点保障外卖履约耗材并针对低谷渠道定向发券引流。");
        } else {
            sb.append("建议重点维护头部高毛利引流单品的稳定出品，同时针对榜单末尾单品结合「智能备货」和「AI 营销工坊」实施差异化运营。");
        }
        return sb.toString();
    }

    /** 当前门店动态业务值域上下文。 */
    record StoreSchemaContext(
            String storeName,
            String marginThreshold,
            String minDate,
            String maxDate,
            List<String> channels,
            List<String> categories,
            List<String> weathers,
            List<String> productNames) {
    }
}
