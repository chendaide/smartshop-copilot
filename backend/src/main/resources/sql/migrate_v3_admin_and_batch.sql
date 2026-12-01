-- ============================================================
-- 智店副驾 · 已有数据库非破坏性增量迁移脚本 (v2 -> v3 账单批次审计 + 原子去重 + 平台 RBAC 与会话撤销)
-- 适用环境：MySQL 8.0（本地 / 华为云 RDS）
-- 脚本特性：
--   1. 严禁 DROP TABLE / TRUNCATE，完整保留所有已有用户、门店、商品与订单数据；
--   2. 幂等可重复执行：缺失表自动创建，缺失列与索引自动补齐；
--   3. 安全原则：绝不对存量同名普通账号自动提权！如需初始化平台超级管理员，
--      请通过环境变量 ADMIN_BOOTSTRAP_ENABLED=true、ADMIN_BOOTSTRAP_USERNAME 与独立强口令 ADMIN_BOOTSTRAP_PASSWORD 显式引导。
-- ============================================================

SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS smart_shop_copilot
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_general_ci;

USE smart_shop_copilot;

-- ------------------------------------------------------------
-- 1. 幂等创建账单导入批次审计表 import_batch
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS import_batch (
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

-- ------------------------------------------------------------
-- 2. 幂等补齐 sys_user（role_code / token_version）与 sales_order（batch_id / row_fingerprint 及索引）
-- ------------------------------------------------------------
DROP PROCEDURE IF EXISTS sp_smartshop_migrate_v3;
DELIMITER //
CREATE PROCEDURE sp_smartshop_migrate_v3()
BEGIN
    DECLARE v_db VARCHAR(64);
    SET v_db = DATABASE();

    -- 2.1 在 sys_user 表补齐 RBAC 角色编码列 role_code（默认 OWNER）
    IF NOT EXISTS (
        SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS
        WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'sys_user' AND COLUMN_NAME = 'role_code'
    ) THEN
        ALTER TABLE sys_user
            ADD COLUMN role_code VARCHAR(20) NOT NULL DEFAULT 'OWNER'
            COMMENT '权限角色编码（ADMIN平台管理员 / OWNER门店主理人）' AFTER role;
    END IF;

    -- 2.2 在 sys_user 表补齐会话令牌版本号列 token_version（重置/改密时自增撤销旧 JWT）
    IF NOT EXISTS (
        SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS
        WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'sys_user' AND COLUMN_NAME = 'token_version'
    ) THEN
        ALTER TABLE sys_user
            ADD COLUMN token_version INT NOT NULL DEFAULT 1
            COMMENT '会话令牌版本号（重置/修改密码时自增，使既有 JWT 立即失效）' AFTER status;
    END IF;

    -- 2.3 在 sales_order 表补齐所属导入批次列 batch_id
    IF NOT EXISTS (
        SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS
        WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'sales_order' AND COLUMN_NAME = 'batch_id'
    ) THEN
        ALTER TABLE sales_order
            ADD COLUMN batch_id BIGINT DEFAULT NULL
            COMMENT '所属导入批次 ID' AFTER store_id;
    END IF;

    -- 2.4 在 sales_order 表补齐多租户批次联合索引 idx_store_batch (store_id, batch_id)
    IF NOT EXISTS (
        SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS
        WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'sales_order' AND INDEX_NAME = 'idx_store_batch'
    ) THEN
        ALTER TABLE sales_order
            ADD KEY idx_store_batch (store_id, batch_id);
    END IF;

    -- 2.5 在 sales_order 表补齐稳定账单行幂等指纹列 row_fingerprint（存量行允许 NULL）
    IF NOT EXISTS (
        SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS
        WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'sales_order' AND COLUMN_NAME = 'row_fingerprint'
    ) THEN
        ALTER TABLE sales_order
            ADD COLUMN row_fingerprint VARCHAR(64) DEFAULT NULL
            COMMENT '账单行稳定幂等指纹（含原始业务日期与行内序号，用于库层原子去重）' AFTER is_weekend;
    END IF;

    -- 2.6 在 sales_order 表补齐数据库层原子去重唯一索引 uk_store_row_fp (store_id, row_fingerprint)
    IF NOT EXISTS (
        SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS
        WHERE TABLE_SCHEMA = v_db AND TABLE_NAME = 'sales_order' AND INDEX_NAME = 'uk_store_row_fp'
    ) THEN
        ALTER TABLE sales_order
            ADD UNIQUE KEY uk_store_row_fp (store_id, row_fingerprint);
    END IF;
END //
DELIMITER ;

CALL sp_smartshop_migrate_v3();
DROP PROCEDURE IF EXISTS sp_smartshop_migrate_v3;

-- ------------------------------------------------------------
-- 3. 存量账号字段空值规范化（仅补全缺省值，绝不对任意同名账号自动提权）
-- ------------------------------------------------------------
UPDATE sys_user
SET role_code = 'OWNER'
WHERE role_code IS NULL OR TRIM(role_code) = '';

UPDATE sys_user
SET token_version = 1
WHERE token_version IS NULL OR token_version < 1;
