# 《智店副驾》需求规格与系统架构设计文档

## 1. 项目概述
- **作品名称**：智店副驾（SmartShop Copilot）——面向中小餐饮与零售门店的 AI 经营诊断与智能决策 SaaS 平台
- **参赛赛道**：第十一届华为 ICT 大赛中国创新赛 · 赛题 1（基于华为云产品打造 AI 创新应用）
- **解决痛点**：中小餐饮与零售门店面对来自 POS、美团、饿了么、小程序及异构 Excel/CSV 账单的交易流水，普遍存在“**异构账单难清洗、看不清隐性低毛利与渠道时段结构、拍脑袋备货缺乏回测依据、盲目打折侵蚀毛利**”四大痛点。
- **核心架构与技术栈**：
  - **前端**：Vue 3.5 + Vite 6 + TypeScript + Element Plus + ECharts + SheetJS（`xlsx`）+ Axios（浅色毛玻璃 Glassmorphism 设计系统）
  - **后端**：Spring Boot 3.5 + MyBatis-Plus 3.5 + Spring Data Redis + Hutool 5.8 + HikariCP
  - **数据库与缓存**：MySQL 8.0（本地开发 / 华为云 RDS 环境变量一键切换）、Redis（降级关闭 / 华为云 Redis 一键切换，带 30s 定时半开自愈复检）
  - **AI 能力**：华为云 ModelArts Studio（MaaS）大模型 API（OpenAI 兼容接口 `/openai/v1/chat/completions`，可按区域/模型自定义 `MAAS_ENDPOINT`），内置运行态真实调用观测（`MOCK / READY / HEALTHY / DEGRADED`），未配置 Key 或外部异常时优雅降级并向前端透明提示。
  - **工程与部署**：华为云码道（CodeArts）Spec 驱动开发与 `auto-deploy` 一键上云，前后端通过 `build-for-cloud.ps1` 融合为单 Jar 产物。

---

## 2. 多租户 SaaS、安全治理与可观测性底座

1. **认证与会话安全**：
   - 密码采用 BCrypt 强哈希；JWT 固定校验 `alg=HS256`，生产/云端环境强制要求独立 `JWT_SECRET`（≥32 字节），拒绝占位符与默认开发密钥。
   - 用户表内置 `token_version`，修改密码、管理员重置密码或禁用账号后历史 JWT 立即失效。
2. **多租户与 RBAC 隔离**：
   - 支持 `OWNER`（门店主理人）与 `ADMIN`（平台超级管理员，必须通过环境变量显式强口令引导初始化，严禁同名普通用户自动提权）。
   - 全局 `AuthInterceptor` 实时校验用户状态、`token_version` 与请求头 `X-Store-Id` 的门店归属权；全部业务表、Redis Key、Smart ETL 导入、批次撤销与 Text-to-SQL 查询均严格按 `store_id` 隔离。
3. **云底座真实运行态观测与自愈**：
   - `/api/system/status` 聚合数据源模式（本地 MySQL / 华为云 RDS）、Redis 三态（`DISABLED / AVAILABLE / DEGRADED`，支持 `?reprobe=true` 主动复检及运行期每 30 秒降级自愈）、MaaS 配置态与最近一次真实推理调用观测态（成功/降级次数、最近耗时、脱敏异常原因与接入点）、以及 Text-to-SQL 只读数据库账号隔离状态。

---

## 3. 核心业务闭环（对应赛题三大技术模块）

### 模块 1：AI 异构账单智能清洗（Smart ETL）与经营异常感知引擎
1. **零代码异构账单智能接入（Smart ETL）**：
   - 浏览器侧解析任意中英文 `.xlsx/.xls/.csv` POS/外卖原始账单，调用华为云 MaaS（或本地多语言启发式语义引擎）自动推断 12 个标准字段映射与置信度；
   - 自动推导缺失营收（`单价 × 数量`）、按行业细分品类估算缺失成本、可选将历史账单平滑对齐至近 30 天、自动建档新 SKU；
   - 门店级互斥锁置于编程式事务外层，并在数据库层通过 `UNIQUE KEY uk_store_row_fp (store_id, row_fingerprint)`（64 位 SHA-256 稳定行指纹）原子幂等去重；全部导入记录写入 `import_batch`，支持单批次精准撤销回滚。
2. **多维经营诊断大屏与真实二维热力图**：
   - 展示近 7/14/30 天营收与毛利双折线趋势、近 6 日毛利与成本堆叠柱状图、**真实二维交叉聚合「渠道 × 时段」热力矩阵**（SQL 直接 `GROUP BY channel, sale_hour`，支持切换去重交易笔数 `COUNT(DISTINCT order_no)` 与销售份数 `SUM(quantity)`，空时段如实展示 0）、菜品「销量 × 毛利率」四象限诊断矩阵（支持动态调整门店毛利红线与在线修改商品售价/成本实时重算历史毛利）。
   - 聚合指标接入 **华为云 Redis** 缓存（按 `store_id` 隔离），页面直观展示“缓存命中 vs 直查库”响应耗时。
3. **自动异常感知与跨模块联动闭环**：
   - 自动扫描低毛利预警、滞销预警、周环比营收下滑及基于真实渠道分布的渠道结构洞察，结合华为云 MaaS 批量生成贴合商品品类的差异化整改建议；
   - 每条告警支持一键**「AI 归因」**（携带业务问题直达对话分析）与**「去促销」**（携带真实 SKU 与营销目标直达营销工坊），同时支持一键导出 Markdown 诊断周报。

### 模块 2：安全可控的 Text-to-SQL 对话式经营分析智能体
1. **门店动态值域注入（Dynamic Schema Linking）**：
   - 每次提问前自动读取当前门店真实的渠道枚举、品类枚举、天气枚举、数据起止日期（`MIN/MAX(sale_date)`）与典型商品样例注入 Prompt，确保异构导入账单（含英文 POS/外卖数据集）也能精准生成可命中数据的 MySQL 8.0 查询；多轮上下文缓存在 **华为云 Redis**。
2. **六层只读安全沙箱 + 数据库层执行边界**：
   - `SqlSafetyValidator` 执行六层防护：去除 Markdown/注释、禁多语句分号注入、仅允许 `SELECT/WITH`、敏感关键词与系统/用户表黑名单、严格业务表白名单（禁止跨库、括号包裹表、隐式逗号连接、同名 CTE 遮蔽）、**执行层物理表隔离重写**（将全部业务表包裹为 `(SELECT * FROM table WHERE store_id = <currentStoreId>)` 并做 Fail-Closed 残余裸表断言）及自动补齐 `LIMIT 100`。
   - 独立 `aiReadonlyJdbcTemplate` 强制施加单次查询超时（默认 5 秒）与最大返回行数上限（默认 100 行），并支持通过 `AI_READONLY_DB_USERNAME` 启用独立只读 MySQL 账号连接池。
3. **受限单次语法自愈与可视化归因**：
   - 安全沙箱拒绝直接拦截并记入审计日志，绝不重试；仅对通过安全沙箱后数据库抛出的可修复 SQL 语法/字段/`ONLY_FULL_GROUP_BY` 错误，在真实 MaaS 模式下执行最多 1 次安全自愈（修正结果必须再次通过完整六层沙箱与租户重写），成功后自动绘制柱状/折线/环形图并生成业务归因结论。

### 模块 3：多起点滚动回测智能备货与可核算毛利一键营销
1. **含零销量营业日口径与多起点滚动回测备货**：
   - 明确定义**零销量营业日口径**：窗口内凡门店存在任意订单的日期均计入营业日分母，单品当日未售出按 0 份计入，彻底消除按天气分组日均误相加偏差；
   - 内置天气样本质量检验：仅当历史数据存在多天气分布且样本充足时启用带收缩平滑的数据驱动天气弹性系数，若因缺失天气列全部默认填「晴」则透明回退至保守先验并向页面说明；
   - **多起点滚动回测（Rolling-Origin Backtest）**：取最近最多 7 个营业日为预测起点，逐日严格只使用目标日之前的历史数据预测当日销量，与真实成交销量对照输出无保底的 **MAE、WMAPE** 以及清晰标注为“基于成交销量口径模拟”的过量率、满足率与日均冗余差额，并绘制预测曲线 vs 实际销量对比图。
2. **跨店严格校验与确定性可核算毛利营销**：
   - 严格校验传入 `skuCode` 必须归属当前门店，无效编码立即报错拦截（绝不静默替换其他商品）；
   - 读取当前门店真实 `margin_threshold`，由后端确定性核算单品安全底价（低毛利品自动锁定原价禁直降），并从门店真实数据筛选高毛利畅销明星品，精确核算**「明星品 + 目标品」组合套餐原价、套餐价、立减额、组合总成本、单套毛利与折后组合毛利率**；
   - 华为云 MaaS 仅在后端确定性核算的价格边界内生成贴合渠道（美团团购/抖音短视频/微信社群）的高转化推广文案。

---

## 4. 数据库表设计（MySQL 8.0 / 华为云 RDS，共 9 张核心表）

数据库名：`smart_shop_copilot`（全新初始化见 `init.sql`，增量升级见 `migrate_v2_multitenant.sql` 与 `migrate_v3_admin_and_batch.sql`）：

| 序号 | 表名 | 职责说明 | 租户/关键约束 |
| :--- | :--- | :--- | :--- |
| 1 | `sys_user` | 系统用户表（BCrypt 密码、RBAC `role_code`、`token_version`） | `UNIQUE(username)` |
| 2 | `store_info` | 门店信息表（业态、城市、自定义低毛利红线 `margin_threshold`） | `KEY(owner_user_id)` |
| 3 | `store_product` | 门店商品/菜品主数据表（售价、成本、保质期、在售状态） | `UNIQUE(store_id, sku_code)` |
| 4 | `sales_order` | 门店销售订单流水表（关联 `batch_id` 与 64 位 `row_fingerprint`） | `UNIQUE(store_id, row_fingerprint)`、`KEY(store_id, sale_date)`、`KEY(store_id, batch_id)` |
| 5 | `anomaly_alert` | 经营异常告警记录表（类型、等级、AI 差异化整改建议、处理状态） | `KEY(store_id, alert_date)` |
| 6 | `restock_plan` | 智能备货建议记录表（目标日期、天气/节假日因子、基线与建议量） | `KEY(store_id, plan_date)` |
| 7 | `marketing_campaign` | AI 营销方案记录表（目标商品、策略核算说明与渠道文案） | `KEY(store_id, created_at)` |
| 8 | `ai_chat_log` | Text-to-SQL 对话与安全拦截审计日志表（SQL、安全状态、耗时） | `KEY(store_id, created_at)` |
| 9 | `import_batch` | 账单导入批次审计表（操作人、来源类型、入库行数、支持回滚） | `KEY(store_id, created_at)`、`KEY(status, created_at)` |

---

## 5. Redis 缓存设计（华为云 Redis，全量按门店隔离）
1. **看板聚合统计缓存**：`smartshop:dashboard:overview:{storeId}:{days}`（TTL 300s，含真实二维 `channelHourlyStats`），在导入流水、回滚批次、修改商品售价/成本或手动清缓存时主动失效。
2. **热销 SKU 榜单**：`smartshop:rank:hot_sku:{storeId}`（Redis ZSet，TTL 10 分钟）。
3. **AI 多轮对话记忆**：`smartshop:chat:session:{storeId}:{sessionId}`（Redis List，保留最近 6 轮，TTL 30 分钟）。
4. **优雅降级与自动复检**：当 `SMARTSHOP_REDIS_ENABLED=false` 时零触碰直查库；开启后若发生网络抖动降级至本地缓存，`RedisAvailabilityProbe` 每 30 秒自动执行半开 `PING` 复检，恢复后自动切回云端 Redis。

---

## 6. 核心 REST API 概览
- **系统与认证**：`GET /api/system/status?reprobe=false`、`POST /api/auth/register`、`POST /api/auth/login`、`POST /api/auth/demo-login`
- **个人与多门店**：`GET/PUT /api/user/profile`、`PUT /api/user/password`、`GET/POST/PUT/DELETE /api/stores`
- **模块 1（经营诊断 & Smart ETL）**：`GET /api/dashboard/overview`、`GET /api/dashboard/alerts`、`POST /api/dashboard/alerts/{id}/resolve`、`GET/POST /api/dashboard/products`、`GET /api/dashboard/report`、`POST /api/dashboard/cache/clear`、`POST /api/data/infer-mapping`、`POST /api/data/import-mapped`、`POST /api/data/import-csv`、`POST /api/data/init-demo`、`GET /api/data/batches`、`POST /api/data/batches/{id}/rollback`、`POST /api/data/clear-store-data`
- **模块 2（Text-to-SQL）**：`POST /api/ai/ask`、`GET /api/ai/logs`、`GET /api/ai/metrics`
- **模块 3（智能备货 & 可核算营销）**：`POST /api/restock/generate`、`GET /api/restock/history`、`POST /api/marketing/generate`、`GET /api/marketing/list`
- **平台超级管理员治理（RBAC `ADMIN`）**：`GET /api/admin/overview`、`GET /api/admin/users`、`PUT /api/admin/users/{id}/status`、`POST /api/admin/users/{id}/reset-password`、`DELETE /api/admin/users/{id}`、`GET /api/admin/stores`、`POST /api/admin/stores/{id}/clear-data`、`DELETE /api/admin/stores/{id}`、`GET /api/admin/batches`、`POST /api/admin/batches/{id}/rollback`
