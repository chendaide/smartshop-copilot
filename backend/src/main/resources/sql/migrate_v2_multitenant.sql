-- ============================================================
-- 智店副驾 · 已有数据库非破坏性增量迁移脚本 (v1 单门店 -> v2 多租户)
-- 适用环境：MySQL 8.0（本地 / 华为云 RDS）
-- 脚本特性：
--   1. 严禁 DROP TABLE / TRUNCATE，完整保留已有门店订单、商品与审计数据；
--   2. 幂等可重复执行：缺失表自动创建，缺失 store_id 列与多租户索引自动补齐；
--   3. 若已有旧库单门店数据，存量记录默认归属 store_id = 1，不覆盖现有记录。
-- ============================================================

SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS smart_shop_copilot
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_general_ci;

USE smart_shop_copilot;

-- ------------------------------------------------------------
-- 1. 幂等创建用户表与门店表
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sys_user (
    id            BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    username      VARCHAR(50)   NOT NULL                COMMENT '登录用户名（唯一）',
    password_hash VARCHAR(128)  NOT NULL                COMMENT 'BCrypt 加密密码哈希',
    nickname      VARCHAR(50)   NOT NULL                COMMENT '展示昵称',
    phone         VARCHAR(20)   DEFAULT NULL            COMMENT '联系电话',
    email         VARCHAR(100)  DEFAULT NULL            COMMENT '电子邮箱',
    role          VARCHAR(32)   DEFAULT '门店老板'       COMMENT '职位角色',
    avatar_key    VARCHAR(64)   DEFAULT 'default'       COMMENT '头像标识',
    bio           VARCHAR(255)  DEFAULT NULL            COMMENT '个人简介',
    status        TINYINT       DEFAULT 1               COMMENT '状态（1正常 0禁用）',
    created_at    DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at    DATETIME      DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='系统用户表';

CREATE TABLE IF NOT EXISTS store_info (
    id               BIGINT        NOT NULL AUTO_INCREMENT COMMENT '门店主键 ID（store_id）',
    owner_user_id    BIGINT        NOT NULL                COMMENT '归属用户 ID',
    store_name       VARCHAR(100)  NOT NULL                COMMENT '门店名称',
    industry_type    VARCHAR(50)   NOT NULL DEFAULT '轻食餐吧' COMMENT '业态',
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

-- ------------------------------------------------------------
-- 2. 幂等确保 6 张核心业务表存在（绝不 DROP）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS store_product (
    id              BIGINT          NOT NULL AUTO_INCREMENT COMMENT '主键',
    store_id        BIGINT          NOT NULL DEFAULT 1      COMMENT '所属门店 ID',
    sku_code        VARCHAR(32)     NOT NULL                COMMENT '商品编码',
    product_name    VARCHAR(100)    NOT NULL                COMMENT '商品名称',
    category        VARCHAR(50)     NOT NULL                COMMENT '品类',
    unit_price      DECIMAL(10,2)   NOT NULL                COMMENT '零售单价（元）',
    unit_cost       DECIMAL(10,2)   NOT NULL                COMMENT '单位成本（元）',
    shelf_life_days INT             DEFAULT 3               COMMENT '保质期（天）',
    status          TINYINT         DEFAULT 1               COMMENT '状态（1在售 0下架）',
    created_at      DATETIME        DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_store_sku (store_id, sku_code),
    KEY idx_store_status (store_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='商品/菜品基础信息表';

CREATE TABLE IF NOT EXISTS sales_order (
    id           BIGINT          NOT NULL AUTO_INCREMENT COMMENT '主键',
    store_id     BIGINT          NOT NULL DEFAULT 1      COMMENT '所属门店 ID',
    order_no     VARCHAR(64)     NOT NULL                COMMENT '订单编号',
    sale_date    DATE            NOT NULL                COMMENT '销售日期',
    sale_hour    TINYINT         NOT NULL                COMMENT '销售小时（0-23）',
    channel      VARCHAR(32)     NOT NULL                COMMENT '销售渠道',
    sku_code     VARCHAR(32)     NOT NULL                COMMENT '商品编码',
    product_name VARCHAR(100)    NOT NULL                COMMENT '商品名称',
    quantity     INT             NOT NULL                COMMENT '销售数量',
    revenue      DECIMAL(10,2)   NOT NULL                COMMENT '实收金额（元）',
    cost_amount  DECIMAL(10,2)   NOT NULL                COMMENT '成本金额（元）',
    profit       DECIMAL(10,2)   NOT NULL                COMMENT '毛利额（元）',
    weather      VARCHAR(20)     DEFAULT '晴'            COMMENT '当日天气',
    is_weekend   TINYINT         DEFAULT 0               COMMENT '是否周末/节假日',
    created_at   DATETIME        DEFAULT CURRENT_TIMESTAMP COMMENT '入库时间',
    PRIMARY KEY (id),
    KEY idx_store_date (store_id, sale_date),
    KEY idx_store_sku_date (store_id, sku_code, sale_date),
    KEY idx_sale_date (sale_date),
    KEY idx_channel (channel)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='门店销售订单流水表';

CREATE TABLE IF NOT EXISTS anomaly_alert (
    id            BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    store_id      BIGINT        NOT NULL DEFAULT 1      COMMENT '所属门店 ID',
    alert_date    DATE          NOT NULL                COMMENT '告警日期',
    alert_type    VARCHAR(50)   NOT NULL                COMMENT '告警类型',
    severity      VARCHAR(16)   NOT NULL                COMMENT '严重等级',
    target_name   VARCHAR(100)  DEFAULT NULL            COMMENT '涉及商品或渠道',
    description   VARCHAR(500)  NOT NULL                COMMENT '异常描述',
    ai_suggestion TEXT          DEFAULT NULL            COMMENT 'AI 归因与整改建议',
    status        TINYINT       DEFAULT 0               COMMENT '处理状态（0未处理 1已处理）',
    created_at    DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_store_alert_date (store_id, alert_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='经营异常告警记录表';

CREATE TABLE IF NOT EXISTS restock_plan (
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

CREATE TABLE IF NOT EXISTS marketing_campaign (
    id                BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    store_id          BIGINT        NOT NULL DEFAULT 1      COMMENT '所属门店 ID',
    target_sku        VARCHAR(100)  NOT NULL                COMMENT '目标推广商品',
    campaign_goal     VARCHAR(100)  NOT NULL                COMMENT '营销目标',
    channel           VARCHAR(50)   NOT NULL                COMMENT '投放渠道',
    discount_strategy VARCHAR(500)  DEFAULT NULL            COMMENT '满减/组合定价策略',
    copywriting       TEXT          NOT NULL                COMMENT 'AI 生成的营销文案',
    created_at        DATETIME      DEFAULT CURRENT_TIMESTAMP COMMENT '生成时间',
    PRIMARY KEY (id),
    KEY idx_store_created (store_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='AI 营销方案记录表';

CREATE TABLE IF NOT EXISTS ai_chat_log (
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

-- ------------------------------------------------------------
-- 3. 幂等补齐已有旧表的 store_id 字段与多租户索引
-- ------------------------------------------------------------
DROP PROCEDURE IF EXISTS sp_smartshop_migrate_v2;
DELIMITER //
CREATE PROCEDURE sp_smartshop_migrate_v2()
BEGIN
    DECLARE v_db VARCHAR(64);
    SET v_db = DATABASE();

    -- 3.1 为 6 张旧业务表补齐 store_id 列（存量数据默认归属门店 1）
    IF NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'store_product' AND COLUMN_NAME = 'store_id') THEN
        ALTER TABLE store_product ADD COLUMN store_id BIGINT NOT NULL DEFAULT 1 COMMENT '所属门店 ID' AFTER id;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'sales_order' AND COLUMN_NAME = 'store_id') THEN
        ALTER TABLE sales_order ADD COLUMN store_id BIGINT NOT NULL DEFAULT 1 COMMENT '所属门店 ID' AFTER id;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'anomaly_alert' AND COLUMN_NAME = 'store_id') THEN
        ALTER TABLE anomaly_alert ADD COLUMN store_id BIGINT NOT NULL DEFAULT 1 COMMENT '所属门店 ID' AFTER id;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'restock_plan' AND COLUMN_NAME = 'store_id') THEN
        ALTER TABLE restock_plan ADD COLUMN store_id BIGINT NOT NULL DEFAULT 1 COMMENT '所属门店 ID' AFTER id;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'marketing_campaign' AND COLUMN_NAME = 'store_id') THEN
        ALTER TABLE marketing_campaign ADD COLUMN store_id BIGINT NOT NULL DEFAULT 1 COMMENT '所属门店 ID' AFTER id;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'ai_chat_log' AND COLUMN_NAME = 'store_id') THEN
        ALTER TABLE ai_chat_log ADD COLUMN store_id BIGINT NOT NULL DEFAULT 1 COMMENT '所属门店 ID' AFTER id;
    END IF;

    -- 3.2 升级 store_product 唯一索引为 (store_id, sku_code)，允许不同门店共用 SKU 编码
    IF EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'store_product' AND INDEX_NAME = 'uk_sku_code') THEN
        ALTER TABLE store_product DROP INDEX uk_sku_code;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'store_product' AND INDEX_NAME = 'uk_store_sku') THEN
        ALTER TABLE store_product ADD UNIQUE KEY uk_store_sku (store_id, sku_code);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'store_product' AND INDEX_NAME = 'idx_store_status') THEN
        ALTER TABLE store_product ADD KEY idx_store_status (store_id, status);
    END IF;

    -- 3.3 补齐多租户高频查询索引
    IF NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'sales_order' AND INDEX_NAME = 'idx_store_date') THEN
        ALTER TABLE sales_order ADD KEY idx_store_date (store_id, sale_date);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'sales_order' AND INDEX_NAME = 'idx_store_sku_date') THEN
        ALTER TABLE sales_order ADD KEY idx_store_sku_date (store_id, sku_code, sale_date);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'anomaly_alert' AND INDEX_NAME = 'idx_store_alert_date') THEN
        ALTER TABLE anomaly_alert ADD KEY idx_store_alert_date (store_id, alert_date);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'restock_plan' AND INDEX_NAME = 'idx_store_plan_date') THEN
        ALTER TABLE restock_plan ADD KEY idx_store_plan_date (store_id, plan_date);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'marketing_campaign' AND INDEX_NAME = 'idx_store_created') THEN
        ALTER TABLE marketing_campaign ADD KEY idx_store_created (store_id, created_at);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'ai_chat_log' AND INDEX_NAME = 'idx_store_chat') THEN
        ALTER TABLE ai_chat_log ADD KEY idx_store_chat (store_id, created_at);
    END IF;
END //
DELIMITER ;

CALL sp_smartshop_migrate_v2();
DROP PROCEDURE IF EXISTS sp_smartshop_migrate_v2;

-- ------------------------------------------------------------
-- 4. 为旧库存量门店（store_id = 1）创建隔离的待认领归属账号（绝不归属公开 demo 账号）
--    说明：不写死 user.id = 1，动态获取 legacy_owner 的实际 ID，避免 id=1 已被 demo 占用时误归给 demo；
--          若目标库曾由旧版迁移误将含真实流水的 store_id=1 归给 demo，本脚本也会自动收回至 legacy_owner。
--          运维迁移完成后，请由真实门店老板注册新账号，并执行：
--          UPDATE store_info SET owner_user_id = <真实用户ID>, store_name = '<真实门店名>' WHERE id = 1;
-- ------------------------------------------------------------
INSERT IGNORE INTO sys_user (username, password_hash, nickname, phone, email, role, avatar_key, bio, status) VALUES
('legacy_owner', '!LOCKED_MIGRATION_ACCOUNT_RESET_REQUIRED!', '存量数据待认领管理员', NULL, NULL, '系统迁移归属', 'store-default', '旧库迁移自动生成的隔离归属账号（已锁定），请由管理员将存量门店转交真实门店账号。', 0);

SET @legacy_owner_id := (SELECT id FROM sys_user WHERE username = 'legacy_owner' LIMIT 1);

INSERT IGNORE INTO store_info (id, owner_user_id, store_name, industry_type, city, address, contact_phone, business_hours, margin_threshold, status) VALUES
(1, @legacy_owner_id, '存量迁移门店（待认领）', '轻食餐吧', '上海市', NULL, NULL, '09:00-22:00', 25.00, 1);

-- 若旧版迁移曾把存量 store_id=1（含非演示订单、自定义商品、或无演示订单的空旧门店）误归给 demo，强制回收至隔离账号 legacy_owner
UPDATE store_info si
JOIN sys_user u ON si.owner_user_id = u.id
SET si.owner_user_id = @legacy_owner_id
WHERE si.id = 1
  AND u.username = 'demo'
  AND (
      EXISTS (SELECT 1 FROM sales_order so WHERE so.store_id = 1 AND so.order_no NOT LIKE 'S1-%' LIMIT 1)
      OR EXISTS (
          SELECT 1 FROM store_product sp
          WHERE sp.store_id = 1
            AND sp.sku_code NOT IN ('SKU001','SKU002','SKU003','SKU004','SKU005','SKU006','SKU007','SKU008','SKU009','SKU010','SKU011','SKU012','SKU013')
          LIMIT 1
      )
      OR NOT EXISTS (SELECT 1 FROM sales_order so WHERE so.store_id = 1 AND so.order_no LIKE 'S1-%' LIMIT 1)
  );
