-- ============================================================
-- 智店副驾 · 多租户 SaaS 数据底座【全新初始化】脚本 init.sql
-- 适用环境：MySQL 8.0（本地 / 华为云 RDS，行为一致）
-- 重要警告：本脚本包含 DROP TABLE，仅适用于全新环境建库或演示环境重置！
--           若目标数据库已有真实业务数据，请务必执行非破坏性增量迁移脚本：
--           migrate_v2_multitenant.sql / migrate_v3_admin_and_batch.sql
-- 脚本内容：建库 + 9 张表（用户/门店/7张业务与审计表）
--           + 预置演示账号 demo（密码 123456，OWNER）+ 2 家差异化业态门店
--           （平台超级管理员不内置固定密码，请通过环境变量 ADMIN_BOOTSTRAP_ENABLED=true 与独立 ADMIN_BOOTSTRAP_PASSWORD 显式初始化）
-- 数据说明：全部为脱敏模拟数据，无任何真实门店名/人名/电话
-- ============================================================

SET NAMES utf8mb4;

-- ------------------------------------------------------------
-- 建库（utf8mb4，幂等）
-- ------------------------------------------------------------
CREATE DATABASE IF NOT EXISTS smart_shop_copilot
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_general_ci;

USE smart_shop_copilot;

-- ============================================================
-- 一、用户与多门店基础表 DDL
-- ============================================================

-- 1.1 系统用户表
DROP TABLE IF EXISTS sys_user;
CREATE TABLE sys_user (
    id            BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    username      VARCHAR(50)   NOT NULL                COMMENT '登录用户名（唯一）',
    password_hash VARCHAR(128)  NOT NULL                COMMENT 'BCrypt 加密密码哈希',
    nickname      VARCHAR(50)   NOT NULL                COMMENT '展示昵称',
    phone         VARCHAR(20)   DEFAULT NULL            COMMENT '联系电话（脱敏示例）',
    email         VARCHAR(100)  DEFAULT NULL            COMMENT '电子邮箱',
    role          VARCHAR(32)   DEFAULT '门店老板'       COMMENT '职位角色（展示头衔）',
    role_code     VARCHAR(20)   NOT NULL DEFAULT 'OWNER' COMMENT '权限角色编码（ADMIN平台管理员 / OWNER门店主理人）',
    avatar_key    VARCHAR(64)   DEFAULT 'default'       COMMENT '头像标识',
    bio           VARCHAR(255)  DEFAULT NULL            COMMENT '个人简介',
    status        TINYINT       DEFAULT 1               COMMENT '状态（1正常 0禁用）',
    token_version INT           NOT NULL DEFAULT 1      COMMENT '会话令牌版本号（重置/修改密码时自增，使既有 JWT 立即失效）',
    created_at    DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at    DATETIME      DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='系统用户表';

-- 1.2 门店信息表（多租户核心维度）
DROP TABLE IF EXISTS store_info;
CREATE TABLE store_info (
    id               BIGINT        NOT NULL AUTO_INCREMENT COMMENT '门店主键 ID（store_id）',
    owner_user_id    BIGINT        NOT NULL                COMMENT '归属用户 ID',
    store_name       VARCHAR(100)  NOT NULL                COMMENT '门店名称',
    industry_type    VARCHAR(50)   NOT NULL DEFAULT '轻食餐吧' COMMENT '业态（轻食餐吧/中式面馆/现制茶饮/社区零售）',
    city             VARCHAR(50)   DEFAULT '上海市'         COMMENT '所在城市',
    address          VARCHAR(200)  DEFAULT NULL            COMMENT '详细地址',
    contact_phone    VARCHAR(30)   DEFAULT NULL            COMMENT '门店联系电话',
    business_hours   VARCHAR(64)   DEFAULT '09:00-22:00'   COMMENT '营业时间',
    margin_threshold DECIMAL(5,2)  DEFAULT 25.00           COMMENT '默认低毛利警戒红线（%）',
    status           TINYINT       DEFAULT 1               COMMENT '状态（1在营 0归档）',
    created_at       DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at       DATETIME      DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idx_owner_user (owner_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='门店信息表';

-- ============================================================
-- 二、业务数据表 DDL（全量携带 store_id 实现多租户隔离）
-- ============================================================

-- 2.1 商品/菜品基础信息表
DROP TABLE IF EXISTS store_product;
CREATE TABLE store_product (
    id              BIGINT          NOT NULL AUTO_INCREMENT COMMENT '主键',
    store_id        BIGINT          NOT NULL DEFAULT 1      COMMENT '所属门店 ID',
    sku_code        VARCHAR(32)     NOT NULL                COMMENT '商品编码（如 SKU001）',
    product_name    VARCHAR(100)    NOT NULL                COMMENT '商品名称',
    category        VARCHAR(50)     NOT NULL                COMMENT '品类',
    unit_price      DECIMAL(10,2)   NOT NULL                COMMENT '零售单价（元）',
    unit_cost       DECIMAL(10,2)   NOT NULL                COMMENT '单位成本（元）',
    shelf_life_days INT             DEFAULT 3               COMMENT '保质期（天，用于损耗评估）',
    status          TINYINT         DEFAULT 1               COMMENT '状态（1在售 0下架）',
    created_at      DATETIME        DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_store_sku (store_id, sku_code),
    KEY idx_store_status (store_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='商品/菜品基础信息表';

-- 2.2 门店销售订单流水表
DROP TABLE IF EXISTS sales_order;
CREATE TABLE sales_order (
    id           BIGINT          NOT NULL AUTO_INCREMENT COMMENT '主键',
    store_id     BIGINT          NOT NULL DEFAULT 1      COMMENT '所属门店 ID',
    batch_id     BIGINT          DEFAULT NULL            COMMENT '所属导入批次 ID',
    order_no     VARCHAR(64)     NOT NULL                COMMENT '订单编号',
    sale_date    DATE            NOT NULL                COMMENT '销售日期',
    sale_hour    TINYINT         NOT NULL                COMMENT '销售小时（0-23）',
    channel      VARCHAR(32)     NOT NULL                COMMENT '渠道（堂食、美团外卖、饿了么、小程序）',
    sku_code     VARCHAR(32)     NOT NULL                COMMENT '商品编码',
    product_name VARCHAR(100)    NOT NULL                COMMENT '商品名称',
    quantity     INT             NOT NULL                COMMENT '销售数量',
    revenue      DECIMAL(10,2)   NOT NULL                COMMENT '实收金额（元）',
    cost_amount  DECIMAL(10,2)   NOT NULL                COMMENT '成本金额（元）',
    profit       DECIMAL(10,2)   NOT NULL                COMMENT '毛利额（元）',
    weather      VARCHAR(20)     DEFAULT '晴'            COMMENT '当日天气',
    is_weekend      TINYINT         DEFAULT 0               COMMENT '是否周末/节假日（1是 0否）',
    row_fingerprint VARCHAR(64)     DEFAULT NULL            COMMENT '账单行稳定幂等指纹（含原始业务日期与行内序号，用于库层原子去重）',
    created_at      DATETIME        DEFAULT CURRENT_TIMESTAMP COMMENT '入库时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_store_row_fp (store_id, row_fingerprint),
    KEY idx_store_date (store_id, sale_date),
    KEY idx_store_sku_date (store_id, sku_code, sale_date),
    KEY idx_store_order_no (store_id, order_no),
    KEY idx_store_batch (store_id, batch_id),
    KEY idx_sale_date (sale_date),
    KEY idx_channel (channel)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='门店销售订单流水表';

-- 2.3 经营异常告警记录表
DROP TABLE IF EXISTS anomaly_alert;
CREATE TABLE anomaly_alert (
    id            BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    store_id      BIGINT        NOT NULL DEFAULT 1      COMMENT '所属门店 ID',
    alert_date    DATE          NOT NULL                COMMENT '告警日期',
    alert_type    VARCHAR(50)   NOT NULL                COMMENT '告警类型（营收下滑/低毛利/滞销预警/渠道异常）',
    severity      VARCHAR(16)   NOT NULL                COMMENT '严重等级（HIGH/MEDIUM/LOW）',
    target_name   VARCHAR(100)  DEFAULT NULL            COMMENT '涉及商品或渠道',
    description   VARCHAR(500)  NOT NULL                COMMENT '异常描述',
    ai_suggestion TEXT          DEFAULT NULL            COMMENT 'AI 归因与整改建议',
    status        TINYINT       DEFAULT 0               COMMENT '处理状态（0未处理 1已处理）',
    created_at    DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_store_alert_date (store_id, alert_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='经营异常告警记录表';

-- 2.4 智能备货建议记录表
DROP TABLE IF EXISTS restock_plan;
CREATE TABLE restock_plan (
    id              BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    store_id        BIGINT        NOT NULL DEFAULT 1      COMMENT '所属门店 ID',
    plan_date       DATE          NOT NULL                COMMENT '目标备货日期',
    weather_factor  VARCHAR(32)   DEFAULT NULL            COMMENT '预期天气因子',
    is_holiday      TINYINT       DEFAULT 0               COMMENT '是否周末/节假日',
    sku_code        VARCHAR(32)   NOT NULL                COMMENT '商品编码',
    product_name    VARCHAR(100)  NOT NULL                COMMENT '商品名称',
    baseline_qty    INT           NOT NULL                COMMENT '传统固定经验备货量',
    recommended_qty INT           NOT NULL                COMMENT 'AI 多因子建议备货量',
    reason          VARCHAR(500)  DEFAULT NULL            COMMENT '预测依据说明',
    created_at      DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '生成时间',
    PRIMARY KEY (id),
    KEY idx_store_plan_date (store_id, plan_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='智能备货建议记录表';

-- 2.5 AI 营销方案记录表
DROP TABLE IF EXISTS marketing_campaign;
CREATE TABLE marketing_campaign (
    id                BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    store_id          BIGINT        NOT NULL DEFAULT 1      COMMENT '所属门店 ID',
    target_sku        VARCHAR(100)  NOT NULL                COMMENT '目标推广商品',
    campaign_goal     VARCHAR(100)  NOT NULL                COMMENT '营销目标（清滞销/提复购/拉新客）',
    channel           VARCHAR(50)   NOT NULL                COMMENT '投放渠道（美团团购/抖音短视频/微信社群）',
    discount_strategy VARCHAR(500)  DEFAULT NULL            COMMENT '满减/组合定价策略',
    copywriting       TEXT          NOT NULL                COMMENT 'AI 生成的营销文案',
    created_at        DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '生成时间',
    PRIMARY KEY (id),
    KEY idx_store_created (store_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='AI 营销方案记录表';

-- 2.6 Text-to-SQL 对话审计日志表
DROP TABLE IF EXISTS ai_chat_log;
CREATE TABLE ai_chat_log (
    id              BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    store_id        BIGINT        NOT NULL DEFAULT 1      COMMENT '所属门店 ID',
    session_id      VARCHAR(64)   NOT NULL                COMMENT '会话 ID',
    user_question   VARCHAR(500)  NOT NULL                COMMENT '用户自然语言提问',
    generated_sql   TEXT          DEFAULT NULL            COMMENT '生成的 SQL',
    sql_safe_passed TINYINT       DEFAULT 1               COMMENT '是否通过只读安全校验',
    exec_success    TINYINT       DEFAULT 1               COMMENT 'SQL 是否执行成功',
    latency_ms      INT           DEFAULT NULL            COMMENT '响应耗时（毫秒）',
    ai_answer       TEXT          DEFAULT NULL            COMMENT 'AI 归因分析结论',
    created_at      DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_store_chat (store_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='Text-to-SQL 对话审计日志表';

-- 2.7 账单导入批次审计表（支持单批次精准撤销与全平台流水审计）
DROP TABLE IF EXISTS import_batch;
CREATE TABLE import_batch (
    id                 BIGINT        NOT NULL AUTO_INCREMENT COMMENT '批次主键 ID',
    store_id           BIGINT        NOT NULL                COMMENT '所属门店 ID',
    operator_user_id   BIGINT        DEFAULT NULL            COMMENT '操作用户 ID',
    operator_username  VARCHAR(50)   DEFAULT NULL            COMMENT '操作用户名',
    file_name          VARCHAR(255)  NOT NULL                COMMENT '导入文件名或来源说明',
    import_type        VARCHAR(20)   NOT NULL DEFAULT 'SMART_ETL' COMMENT '导入方式（SMART_ETL / CSV / DEMO）',
    total_rows         INT           NOT NULL DEFAULT 0      COMMENT '扫描总行数',
    imported_rows      INT           NOT NULL DEFAULT 0      COMMENT '实际入库行数',
    new_sku_count      INT           NOT NULL DEFAULT 0      COMMENT '本次自动新建 SKU 数',
    aligned_date_range VARCHAR(64)   DEFAULT NULL            COMMENT '对齐后覆盖日期范围',
    status             TINYINT       NOT NULL DEFAULT 1      COMMENT '状态（1有效 0已撤销）',
    created_at         DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '导入时间',
    rolled_back_at     DATETIME      DEFAULT NULL            COMMENT '撤销回滚时间',
    PRIMARY KEY (id),
    KEY idx_store_created (store_id, created_at),
    KEY idx_status_created (status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='账单导入批次审计表';

-- ============================================================
-- 三、预置演示用户与两家差异化演示门店
-- ============================================================

-- 演示账号：username=demo，明文密码=123456（BCrypt 加密），角色编码 OWNER
INSERT INTO sys_user (id, username, password_hash, nickname, phone, email, role, role_code, avatar_key, bio, status) VALUES
(1, 'demo', '$2a$10$zzQstqsUZNGa2Hw7.o2nqOi/R5w./lIim.KafdeaRlOwaj4CsLOvS', '陈店长', '138****8801', 'demo@smartshop.ai', '连锁门店主理人', 'OWNER', 'store-default', '专注社区轻食与精品茶咖数字化经营，用 AI 副驾提升单店毛利与周转。', 1);

-- 预置 2 家不同业态门店（支持评委现场切换门店，看板与图表彻底变化）
INSERT INTO store_info (id, owner_user_id, store_name, industry_type, city, address, contact_phone, business_hours, margin_threshold, status) VALUES
(1, 1, '星辰轻食旗舰店', '轻食餐吧', '上海市', '静安区南京西路 1288 号一层', '021-5288****', '09:00-22:00', 25.00, 1),
(2, 1, '云端茶咖体验店', '现制茶饮', '深圳市', '南山区科苑路 66 号云谷广场 B1', '0755-8655****', '08:30-22:30', 28.00, 1);

-- ============================================================
-- 四、门店 1（星辰轻食旗舰店）：13 个 SKU + 30 天 1500+ 条订单流水
-- 异常埋点：
--   SKU007 鲜榨橙汁 成本 11.50 / 售价 15.00 → 毛利率 23.3%（低毛利）
--   SKU010 脆皮鸡翅 成本 6.50 / 售价 8.00  → 毛利率 18.8%（低毛利）
--   SKU011 提拉米苏 近 7 日窗口权重衰减（滞销）
-- ============================================================
INSERT INTO store_product (store_id, sku_code, product_name, category, unit_price, unit_cost, shelf_life_days, status) VALUES
(1, 'SKU001', '招牌红烧牛肉面',   '招牌主食', 22.00, 9.00,  1, 1),
(1, 'SKU002', '老坛酸菜肉丝面',   '招牌主食', 18.00, 7.20,  1, 1),
(1, 'SKU003', '台式卤肉饭',       '招牌主食', 16.00, 6.40,  1, 1),
(1, 'SKU004', '黄金蛋炒饭',       '招牌主食', 15.00, 5.50,  1, 1),
(1, 'SKU005', '手作柠檬茶',       '现制饮品', 12.00, 3.60,  1, 1),
(1, 'SKU006', '珍珠奶茶',         '现制饮品', 13.00, 4.20,  1, 1),
(1, 'SKU007', '鲜榨橙汁',         '现制饮品', 15.00, 11.50, 1, 1),
(1, 'SKU008', '燕麦拿铁',         '现制饮品', 18.00, 6.80,  1, 1),
(1, 'SKU009', '现炸鸡米花',       '小吃甜品', 9.00,  3.00,  1, 1),
(1, 'SKU010', '脆皮鸡翅',         '小吃甜品', 8.00,  6.50,  1, 1),
(1, 'SKU011', '提拉米苏',         '小吃甜品', 12.00, 4.50,  2, 1),
(1, 'SKU012', '牛肉面欢享套餐',   '套餐',     28.00, 11.00, 1, 1),
(1, 'SKU013', '双人欢聚套餐',     '套餐',     58.00, 24.50, 1, 1);

INSERT INTO sales_order
    (store_id, order_no, sale_date, sale_hour, channel, sku_code, product_name, quantity, revenue, cost_amount, profit, weather, is_weekend)
WITH RECURSIVE
dim_day AS (
    SELECT 0 AS off
    UNION ALL
    SELECT off + 1 FROM dim_day WHERE off < 29
),
seq AS (
    SELECT 1 AS n
    UNION ALL
    SELECT n + 1 FROM seq WHERE n < 100
),
date_dim AS (
    SELECT
        off,
        DATE_SUB(CURDATE(), INTERVAL off DAY) AS sale_date,
        CASE WHEN DAYOFWEEK(DATE_SUB(CURDATE(), INTERVAL off DAY)) IN (1,7) THEN 1 ELSE 0 END AS is_weekend,
        CASE
            WHEN off IN (4,9,15,21,27) THEN '雨'
            WHEN MOD(off,10) IN (7,8)  THEN '阴'
            WHEN MOD(off,10) = 9       THEN '降温'
            ELSE '晴'
        END AS weather,
        ROUND(
            (CASE WHEN DAYOFWEEK(DATE_SUB(CURDATE(), INTERVAL off DAY)) IN (1,7) THEN 75 ELSE 50 END)
            * (0.8 + 0.4 * (MOD(off * 37 + 13, 21) / 20.0))
            * (CASE WHEN off IN (4,9,15,21,27) THEN 0.95 ELSE 1 END)
        ) AS daily_cnt
    FROM dim_day
)
SELECT
    1 AS store_id,
    CONCAT('S1-', DATE_FORMAT(x.sale_date, '%Y%m%d'), LPAD(x.n, 3, '0')) AS order_no,
    x.sale_date,
    x.hour_val AS sale_hour,
    x.channel_val AS channel,
    x.sku_code,
    p.product_name,
    x.qty_val AS quantity,
    (x.qty_val * p.unit_price) AS revenue,
    (x.qty_val * p.unit_cost) AS cost_amount,
    (x.qty_val * p.unit_price - x.qty_val * p.unit_cost) AS profit,
    x.weather,
    x.is_weekend
FROM (
    SELECT
        a.sale_date,
        a.is_weekend,
        a.weather,
        a.n,
        CASE
            WHEN a.r_hour < 0.1133 THEN 11
            WHEN a.r_hour < 0.2267 THEN 12
            WHEN a.r_hour < 0.3400 THEN 13
            WHEN a.r_hour < 0.4367 THEN 17
            WHEN a.r_hour < 0.5333 THEN 18
            WHEN a.r_hour < 0.6300 THEN 19
            WHEN a.r_hour < 0.6800 THEN 10
            WHEN a.r_hour < 0.7300 THEN 14
            WHEN a.r_hour < 0.7800 THEN 15
            WHEN a.r_hour < 0.8300 THEN 16
            WHEN a.r_hour < 0.8800 THEN 20
            WHEN a.r_hour < 0.9300 THEN 21
            WHEN a.r_hour < 0.9533 THEN 8
            WHEN a.r_hour < 0.9767 THEN 9
            ELSE 22
        END AS hour_val,
        CASE
            WHEN a.weather = '雨' THEN
                CASE WHEN a.r_channel < 0.40 THEN '堂食'
                     WHEN a.r_channel < 0.70 THEN '美团外卖'
                     WHEN a.r_channel < 0.92 THEN '饿了么'
                     ELSE '小程序' END
            ELSE
                CASE WHEN a.r_channel < 0.55 THEN '堂食'
                     WHEN a.r_channel < 0.80 THEN '美团外卖'
                     WHEN a.r_channel < 0.95 THEN '饿了么'
                     ELSE '小程序' END
        END AS channel_val,
        CASE
            WHEN a.r_sku < 0.1444 THEN 'SKU001'
            WHEN a.r_sku < 0.2667 THEN 'SKU002'
            WHEN a.r_sku < 0.3778 THEN 'SKU003'
            WHEN a.r_sku < 0.4778 THEN 'SKU004'
            WHEN a.r_sku < 0.5778 THEN 'SKU005'
            WHEN a.r_sku < 0.6889 THEN 'SKU006'
            WHEN a.r_sku < 0.7056 THEN 'SKU007'
            WHEN a.r_sku < 0.7611 THEN 'SKU008'
            WHEN a.r_sku < 0.8389 THEN 'SKU009'
            WHEN a.r_sku < 0.8611 THEN 'SKU010'
            WHEN a.r_sku < 0.8633 THEN 'SKU011'
            WHEN a.r_sku < 0.8722 THEN (CASE WHEN a.recent = 1 THEN 'SKU012' ELSE 'SKU011' END)
            WHEN a.r_sku < 0.9611 THEN 'SKU012'
            ELSE 'SKU013'
        END AS sku_code,
        CASE
            WHEN (CASE WHEN a.weather = '雨'
                       THEN (a.r_channel >= 0.40 AND a.r_channel < 0.92)
                       ELSE (a.r_channel >= 0.55 AND a.r_channel < 0.95) END)
                THEN CASE WHEN a.r_qty < 0.70 THEN 1 ELSE 2 END
            ELSE CASE WHEN a.r_qty < 0.60 THEN 1 WHEN a.r_qty < 0.90 THEN 2 ELSE 3 END
        END AS qty_val
    FROM (
        SELECT
            d.off,
            d.sale_date,
            d.is_weekend,
            d.weather,
            s.n,
            (d.off <= 6) AS recent,
            RAND() AS r_channel,
            RAND() AS r_sku,
            RAND() AS r_hour,
            RAND() AS r_qty
        FROM date_dim d
        JOIN seq s ON s.n <= d.daily_cnt
        LIMIT 1000000
    ) a
) x
JOIN store_product p ON p.store_id = 1 AND p.sku_code = x.sku_code;

-- ============================================================
-- 五、门店 2（云端茶咖体验店）：8 个茶咖甜品 SKU + 30 天约 800 条差异化流水
-- 异常埋点：
--   TEA004 鲜果满杯杨枝甘露 成本 16.80 / 售价 22.00 → 毛利率 23.6%（低毛利）
--   TEA008 抹茶千层蛋糕 近 7 日大幅滞销衰减
-- ============================================================
INSERT INTO store_product (store_id, sku_code, product_name, category, unit_price, unit_cost, shelf_life_days, status) VALUES
(2, 'TEA001', '生椰冰拿铁',       '精品咖啡', 19.00, 5.80,  1, 1),
(2, 'TEA002', '桂花乌龙轻乳茶',   '现制茶饮', 16.00, 4.50,  1, 1),
(2, 'TEA003', '冷萃美式咖啡',     '精品咖啡', 15.00, 3.60,  1, 1),
(2, 'TEA004', '鲜果满杯杨枝甘露', '现制茶饮', 22.00, 16.80, 1, 1),
(2, 'TEA005', '海盐芝士厚乳拿铁', '精品咖啡', 21.00, 6.90,  1, 1),
(2, 'TEA006', '巴斯克焦香芝士',   '烘焙甜点', 24.00, 8.80,  2, 1),
(2, 'TEA007', '现烤黄油牛角包',   '烘焙甜点', 14.00, 6.20,  1, 1),
(2, 'TEA008', '抹茶千层蛋糕',     '烘焙甜点', 26.00, 10.50, 2, 1);

INSERT INTO sales_order
    (store_id, order_no, sale_date, sale_hour, channel, sku_code, product_name, quantity, revenue, cost_amount, profit, weather, is_weekend)
WITH RECURSIVE
dim_day AS (
    SELECT 0 AS off
    UNION ALL
    SELECT off + 1 FROM dim_day WHERE off < 29
),
seq AS (
    SELECT 1 AS n
    UNION ALL
    SELECT n + 1 FROM seq WHERE n < 60
),
date_dim AS (
    SELECT
        off,
        DATE_SUB(CURDATE(), INTERVAL off DAY) AS sale_date,
        CASE WHEN DAYOFWEEK(DATE_SUB(CURDATE(), INTERVAL off DAY)) IN (1,7) THEN 1 ELSE 0 END AS is_weekend,
        CASE
            WHEN off IN (3,10,16,22) THEN '雨'
            WHEN MOD(off,9) IN (6,7) THEN '阴'
            WHEN MOD(off,9) = 8      THEN '降温'
            ELSE '晴'
        END AS weather,
        ROUND(
            (CASE WHEN DAYOFWEEK(DATE_SUB(CURDATE(), INTERVAL off DAY)) IN (1,7) THEN 36 ELSE 24 END)
            * (0.85 + 0.30 * (MOD(off * 29 + 7, 17) / 16.0))
        ) AS daily_cnt
    FROM dim_day
)
SELECT
    2 AS store_id,
    CONCAT('S2-', DATE_FORMAT(x.sale_date, '%Y%m%d'), LPAD(x.n, 3, '0')) AS order_no,
    x.sale_date,
    x.hour_val AS sale_hour,
    x.channel_val AS channel,
    x.sku_code,
    p.product_name,
    x.qty_val AS quantity,
    (x.qty_val * p.unit_price) AS revenue,
    (x.qty_val * p.unit_cost) AS cost_amount,
    (x.qty_val * p.unit_price - x.qty_val * p.unit_cost) AS profit,
    x.weather,
    x.is_weekend
FROM (
    SELECT
        a.sale_date,
        a.is_weekend,
        a.weather,
        a.n,
        CASE
            WHEN a.r_hour < 0.16 THEN 9
            WHEN a.r_hour < 0.30 THEN 10
            WHEN a.r_hour < 0.44 THEN 14
            WHEN a.r_hour < 0.62 THEN 15
            WHEN a.r_hour < 0.76 THEN 16
            WHEN a.r_hour < 0.88 THEN 17
            WHEN a.r_hour < 0.94 THEN 19
            ELSE 20
        END AS hour_val,
        CASE
            WHEN a.r_channel < 0.36 THEN '小程序'
            WHEN a.r_channel < 0.64 THEN '堂食'
            WHEN a.r_channel < 0.85 THEN '美团外卖'
            ELSE '饿了么'
        END AS channel_val,
        CASE
            WHEN a.r_sku < 0.24 THEN 'TEA001'
            WHEN a.r_sku < 0.44 THEN 'TEA002'
            WHEN a.r_sku < 0.58 THEN 'TEA003'
            WHEN a.r_sku < 0.67 THEN 'TEA004'
            WHEN a.r_sku < 0.80 THEN 'TEA005'
            WHEN a.r_sku < 0.90 THEN 'TEA006'
            WHEN a.r_sku < 0.97 THEN 'TEA007'
            ELSE (CASE WHEN a.recent = 1 THEN 'TEA001' ELSE 'TEA008' END)
        END AS sku_code,
        CASE WHEN a.r_qty < 0.68 THEN 1 WHEN a.r_qty < 0.92 THEN 2 ELSE 3 END AS qty_val
    FROM (
        SELECT
            d.off,
            d.sale_date,
            d.is_weekend,
            d.weather,
            s.n,
            (d.off <= 6) AS recent,
            RAND() AS r_channel,
            RAND() AS r_sku,
            RAND() AS r_hour,
            RAND() AS r_qty
        FROM date_dim d
        JOIN seq s ON s.n <= d.daily_cnt
        LIMIT 1000000
    ) a
) x
JOIN store_product p ON p.store_id = 2 AND p.sku_code = x.sku_code;
