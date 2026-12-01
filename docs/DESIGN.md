# 《智店副驾》需求规格与系统架构设计文档

## 1. 项目概述
- **作品名称**：智店副驾——面向中小餐饮/零售门店的 AI 经营诊断与智能决策平台
- **参赛赛道**：第十一届华为 ICT 大赛中国创新赛 · 赛题 1（基于华为云产品打造 AI 创新应用）
- **解决痛点**：中小餐饮/零售门店普遍缺乏专业数据分析师，面对 POS/外卖流水数据“看不懂经营异常、凭经验备货损耗高、滞销品不会做精准营销”。
- **技术栈**：
  - **前端**：Vue 3 + Vite + TypeScript + Element Plus + ECharts + Axios
  - **后端**：Spring Boot 3 + MyBatis-Plus + Spring Data Redis + Lombok + Hutool
  - **数据库与缓存**：MySQL 8.0（本地开发 / 华为云 RDS 一键切换）、Redis（本地或降级开关 / 华为云 Redis 一键切换）
  - **AI 能力**：华为云 ModelArts Studio（MaaS）大模型 API（OpenAI 兼容接口 `/v1/chat/completions`），支持在未配置 API Key 时启用本地演示 Mock 兜底以便快速联调，接入真实 Key 后全链路走 MaaS 推理。

---

## 2. 核心功能模块（对应初赛【模板1】三大技术模块）

### 模块 1：智能数据接入与经营异常感知引擎
1. **流水导入与清洗**：支持上传门店订单流水 CSV 文件（或一键加载系统内置的脱敏餐饮/零售示例数据集），后端完成字段校验、空值/异常值清洗后批量写入 MySQL（RDS）。
2. **经营诊断看板**：使用 ECharts 展示近 30 天营收与毛利趋势、客单价变化、菜品/SKU 销量与毛利四象限矩阵、时段客流热力分布。
3. **自动异常感知**：后端基于统计规则（如连续 3 日营收环比下降超 15%、单品毛利率低于 25%、近 7 日滞销预警）自动扫描并生成“今日经营风险告警列表”，聚合看板指标通过 **Redis 缓存**（带缓存失效与刷新机制），显著提升查询响应速度并支持展示“缓存命中耗时 vs 查库耗时”对比指标。

### 模块 2：安全可控的 Text-to-SQL 对话式经营分析智能体
1. **自然语言经营问答**：门店老板输入业务问题（例如：“上周毛利最低的 5 款商品是什么？”、“对比周末和工作日的客单价差异”）。
2. **Schema 注入 + MaaS 生成 SQL**：Spring Boot 将核心业务表的精简 Schema 与业务口径注入系统提示词，调用华为云 MaaS 大模型生成标准 MySQL 查询语句。
3. **只读 SQL 安全拦截沙箱**：执行前经过严格校验（仅允许 `SELECT` 语句，禁止 `DROP/DELETE/UPDATE/INSERT/ALTER/TRUNCATE` 及多语句分号注入，强制限制最大返回行数 `LIMIT 100`）。
4. **结构化结果 + 图表自动推荐 + 业务归因**：执行 SQL 获取真实结果后，前端自动以表格或 ECharts 图表渲染，并由 MaaS 给出通俗的业务归因与行动建议；多轮对话上下文存入 **Redis**。

### 模块 3：多因子智能备货与一键营销方案生成器
1. **多因子智能备货建议**：结合近 14/30 天历史销量均值、星期周期系数（工作日 vs 周末）、用户选择的明日天气（晴/雨/降温等）及节假日因子，计算明日各 SKU 建议备货量，对比“传统固定经验备货”测算预期损耗率与缺货率优化空间，并生成可导出的采购清单。
2. **滞销/临期商品一键营销**：一键选中异常或滞销 SKU，调用华为云 MaaS 结合门店成本与毛利底线，生成可直接发布的**美团/抖音团购方案、满减组合策略、朋友圈/社群推广文案**，并支持保存到营销方案记录表。

---

## 3. 数据库表设计（MySQL 8.0 / 华为云 RDS）

数据库名建议：`smart_shop_copilot`

### 3.1 `store_product`（商品/菜品基础信息表）
| 字段名 | 类型 | 说明 |
| :--- | :--- | :--- |
| `id` | BIGINT PK AUTO_INCREMENT | 主键 |
| `sku_code` | VARCHAR(32) UNIQUE NOT NULL | 商品编码（如 `SKU001`） |
| `product_name` | VARCHAR(100) NOT NULL | 商品名称 |
| `category` | VARCHAR(50) NOT NULL | 品类（如招牌主食、现制饮品、小吃甜品、套餐） |
| `unit_price` | DECIMAL(10,2) NOT NULL | 零售单价（元） |
| `unit_cost` | DECIMAL(10,2) NOT NULL | 单位成本（元） |
| `shelf_life_days` | INT DEFAULT 3 | 保质期（天，用于损耗评估） |
| `status` | TINYINT DEFAULT 1 | 状态（1在售 0下架） |
| `created_at` | DATETIME DEFAULT CURRENT_TIMESTAMP | 创建时间 |

### 3.2 `sales_order`（门店销售订单流水表）
| 字段名 | 类型 | 说明 |
| :--- | :--- | :--- |
| `id` | BIGINT PK AUTO_INCREMENT | 主键 |
| `order_no` | VARCHAR(64) NOT NULL | 订单编号 |
| `sale_date` | DATE NOT NULL | 销售日期 |
| `sale_hour` | TINYINT NOT NULL | 销售小时（0-23） |
| `channel` | VARCHAR(32) NOT NULL | 渠道（堂食、美团外卖、饿了么、小程序） |
| `sku_code` | VARCHAR(32) NOT NULL | 商品编码 |
| `product_name` | VARCHAR(100) NOT NULL | 商品名称 |
| `quantity` | INT NOT NULL | 销售数量 |
| `revenue` | DECIMAL(10,2) NOT NULL | 实收金额（元） |
| `cost_amount` | DECIMAL(10,2) NOT NULL | 成本金额（元） |
| `profit` | DECIMAL(10,2) NOT NULL | 毛利额（元） |
| `weather` | VARCHAR(20) DEFAULT '晴' | 当日天气 |
| `is_weekend` | TINYINT DEFAULT 0 | 是否周末/节假日（1是 0否） |
| `created_at` | DATETIME DEFAULT CURRENT_TIMESTAMP | 入库时间 |

> 索引建议：`idx_sale_date (sale_date)`、`idx_sku_date (sku_code, sale_date)`、`idx_channel (channel)`。

### 3.3 `anomaly_alert`（经营异常告警记录表）
| 字段名 | 类型 | 说明 |
| :--- | :--- | :--- |
| `id` | BIGINT PK AUTO_INCREMENT | 主键 |
| `alert_date` | DATE NOT NULL | 告警日期 |
| `alert_type` | VARCHAR(50) NOT NULL | 告警类型（营收下滑/低毛利/滞销预警/渠道异常） |
| `severity` | VARCHAR(16) NOT NULL | 严重等级（HIGH/MEDIUM/LOW） |
| `target_name` | VARCHAR(100) | 涉及商品或渠道 |
| `description` | VARCHAR(500) NOT NULL | 异常描述 |
| `ai_suggestion` | TEXT | AI 归因与整改建议 |
| `status` | TINYINT DEFAULT 0 | 处理状态（0未处理 1已处理） |
| `created_at` | DATETIME DEFAULT CURRENT_TIMESTAMP | 创建时间 |

### 3.4 `restock_plan`（智能备货建议记录表）
| 字段名 | 类型 | 说明 |
| :--- | :--- | :--- |
| `id` | BIGINT PK AUTO_INCREMENT | 主键 |
| `plan_date` | DATE NOT NULL | 目标备货日期 |
| `weather_factor` | VARCHAR(32) | 预期天气因子 |
| `is_holiday` | TINYINT DEFAULT 0 | 是否周末/节假日 |
| `sku_code` | VARCHAR(32) NOT NULL | 商品编码 |
| `product_name` | VARCHAR(100) NOT NULL | 商品名称 |
| `baseline_qty` | INT NOT NULL | 传统固定经验备货量 |
| `recommended_qty` | INT NOT NULL | AI 多因子建议备货量 |
| `reason` | VARCHAR(500) | 预测依据说明 |
| `created_at` | DATETIME DEFAULT CURRENT_TIMESTAMP | 生成时间 |

### 3.5 `marketing_campaign`（AI 营销方案记录表）
| 字段名 | 类型 | 说明 |
| :--- | :--- | :--- |
| `id` | BIGINT PK AUTO_INCREMENT | 主键 |
| `target_sku` | VARCHAR(100) NOT NULL | 目标推广商品 |
| `campaign_goal` | VARCHAR(100) NOT NULL | 营销目标（清滞销/提复购/拉新客） |
| `channel` | VARCHAR(50) NOT NULL | 投放渠道（美团团购/抖音短视频/微信社群） |
| `discount_strategy` | VARCHAR(500) | 满减/组合定价策略 |
| `copywriting` | TEXT NOT NULL | AI 生成的营销文案 |
| `created_at` | DATETIME DEFAULT CURRENT_TIMESTAMP | 生成时间 |

### 3.6 `ai_chat_log`（Text-to-SQL 对话审计日志表）
| 字段名 | 类型 | 说明 |
| :--- | :--- | :--- |
| `id` | BIGINT PK AUTO_INCREMENT | 主键 |
| `session_id` | VARCHAR(64) NOT NULL | 会话 ID |
| `user_question` | VARCHAR(500) NOT NULL | 用户自然语言提问 |
| `generated_sql` | TEXT | 生成的 SQL |
| `sql_safe_passed` | TINYINT DEFAULT 1 | 是否通过只读安全校验 |
| `exec_success` | TINYINT DEFAULT 1 | SQL 是否执行成功 |
| `latency_ms` | INT | 响应耗时（毫秒） |
| `ai_answer` | TEXT | AI 归因分析结论 |
| `created_at` | DATETIME DEFAULT CURRENT_TIMESTAMP | 创建时间 |

---

## 4. Redis 缓存设计（华为云 Redis）
1. **看板聚合统计缓存**：`smartshop:dashboard:overview:{days}`（TTL 300秒），在上传新流水时主动失效；接口同时返回 `fromCache` 与 `queryTimeMs` 字段，便于前端直观展示 Redis 缓存加速效果。
2. **热销/滞销榜单**：`smartshop:rank:hot_sku`（Redis ZSet，按近 7 天销量排序）。
3. **AI 对话上下文缓存**：`smartshop:chat:session:{sessionId}`（Redis List，保留最近 6 轮对话，TTL 1800秒）。

---

## 5. 目录结构规划
```text
d:\基于华为云产品打造AI创新应用\
├── docs\                        # 需求设计文档、架构图与云码道截图素材
│   ├── DESIGN.md                # 本设计文档
│   └── screenshots\             # 存放云码道开发/修复/部署截图
├── backend\                     # Spring Boot 3 后端工程（端口 8080）
│   ├── pom.xml
│   └── src\main\
│       ├── java\com\smartshop\  # controller / service / mapper / entity / dto / config / ai
│       └── resources\
│           ├── application.yml  # 支持环境变量一键切换本地与华为云 RDS/Redis/MaaS
│           └── sql\init.sql     # 建表脚本 + 30天脱敏门店模拟数据集
└── frontend\                    # Vue 3 + Vite + Element Plus + ECharts 前端工程（端口 5173）
    ├── package.json
    └── src\
        ├── api\                 # Axios 接口封装
        ├── views\               # Dashboard / AiAnalyst / Restock / Marketing / DataImport
        └── router\
```

---

## 6. 核心 REST API 约定
- `GET /api/dashboard/overview?days=30`：获取营收、毛利、订单数、客单价、趋势图、品类占比、热销/滞销榜、Redis 缓存命中与耗时信息
- `GET /api/dashboard/alerts`：获取自动扫描的经营异常告警列表
- `POST /api/data/import-csv`：上传 CSV 订单流水并清洗入库
- `POST /api/data/init-demo`：一键初始化/重置 30 天脱敏模拟餐饮门店订单数据（约 1500~2000 条）
- `POST /api/ai/ask`：Text-to-SQL 自然语言经营问答（返回安全校验状态、生成的 SQL、查询表格数据、推荐图表配置及 AI 归因总结）
- `POST /api/restock/generate`：按目标日期、天气因子、是否节假日生成多因子智能备货建议并计算与传统备货的对比指标
- `POST /api/marketing/generate`：针对指定滞销/主推商品一键生成多渠道营销策略与推广文案
- `GET /api/marketing/list`：获取历史营销方案列表
