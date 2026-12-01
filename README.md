<p align="center">
  <img src="./docs/brand-logo.png" alt="智店副驾 Logo" width="110" />
</p>

<h1 align="center">智店副驾 · SmartShop Copilot</h1>

<p align="center">
  <strong>面向中小餐饮与零售门店的 AI 经营诊断与智能决策 SaaS 平台</strong><br/>
  第十一届华为 ICT 大赛中国创新赛 · 赛题 1（基于华为云产品打造 AI 创新应用）
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F?logo=springboot&logoColor=white" alt="Spring Boot 3.5" />
  <img src="https://img.shields.io/badge/Vue-3.5-4FC08D?logo=vuedotjs&logoColor=white" alt="Vue 3.5" />
  <img src="https://img.shields.io/badge/Huawei%20Cloud-RDS%20%7C%20Redis%20%7C%20MaaS%20%7C%20CodeArts-C7000B" alt="Huawei Cloud" />
  <img src="https://img.shields.io/badge/License-MIT-2563EB" alt="MIT License" />
</p>

---

## 一、项目背景与核心亮点

中小餐饮、轻食与零售门店每天在堂食、美团、饿了么及小程序等渠道产生大量交易流水，却普遍面临“**看不懂隐性低毛利陷阱、凭经验拍脑袋备货损耗高、滞销品缺乏精准营销**”三大痛点。

**智店副驾（SmartShop Copilot）** 融合 **华为云码道（CodeArts）代码智能体、华为云 RDS（MySQL 8.0）、华为云 Redis 与华为云 ModelArts Studio（MaaS）**，构建“数据感知 → 对话归因 → 行动决策”的商业级多租户 SaaS 闭环：

1. **多租户 SaaS 与用户体系**：支持账号注册登录（BCrypt + JWT）、个人资料与密码管理、名下多门店秒级切换，全部业务表、Redis 缓存键及 Text-to-SQL 查询均按 `store_id` 严格隔离，并提供「一键免密体验演示门店」通道（内置 `星辰轻食旗舰店` 与 `云端茶咖体验店` 两家差异化门店）。
2. **模块 1 · 智能数据接入与经营异常感知引擎**：支持 POS/外卖流水 CSV 拖拽清洗入库（BOM 剥离、脏数据过滤、缺失成本补全）、多维 ECharts 经营诊断大屏（含菜品「销量×毛利率」四象限矩阵与自定义毛利红线）、商品售价与成本在线测算、Markdown 诊断周报一键导出，以及基于 **华为云 Redis** 的热点看板缓存加速。
3. **模块 2 · 安全可控 Text-to-SQL 对话式分析智能体**：结合业务 Schema 注入与 Redis 多轮会话记忆，调用 **华为云 MaaS** 将自然语言转为标准 MySQL 8.0 查询；内置 `SqlSafetyValidator` 五层只读安全拦截沙箱（禁删改、防多语句注入、白名单表校验、自动 `LIMIT` 防护与租户隔离），自动推荐 ECharts 图表与业务归因结论。
4. **模块 3 · 多因子智能备货与毛利守底一键营销**：融合近 7/30 日动销权重、周末/节假日周期、天气因子与保质期安全库存生成明日采购建议单（支持 CSV 导出与损耗率对比）；营销引擎自动基于商品成本计算不亏本促销底价，调用 MaaS 一键输出美团团购、抖音短视频与微信社群高转化文案。

---

## 二、系统整体技术架构

![智店副驾系统整体技术架构图](./docs/architecture.png)

### 技术栈
- **前端**：Vue 3 + Vite 6 + TypeScript + Element Plus + ECharts + Axios（浅色毛玻璃 Glassmorphism 设计系统）
- **后端**：Spring Boot 3.5 + MyBatis-Plus 3.5 + Spring Data Redis + Hutool 5.8 + MySQL 8.0
- **华为云底座**：华为云码道（CodeArts）代码智能体与 `auto-deploy` Skills、华为云 RDS、华为云 Redis、华为云 ModelArts Studio（MaaS）

---

## 三、快速启动（本地开发模式）

### 环境要求
- JDK 17+（已在 JDK 22 验证通过）
- Maven 3.9+
- Node.js 18+
- MySQL 8.0+

### 1. 初始化数据库
在 MySQL 中执行幂等建库脚本（自动创建 `smart_shop_copilot` 数据库、8 张核心表及演示账号与双门店示例数据）：
```powershell
cmd /c "mysql -u root -p --default-character-set=utf8mb4 < backend\src\main\resources\sql\init.sql"
```

### 2. 配置本地密码并启动后端（端口 8080）
在 `backend/src/main/resources/` 下新建被 `.gitignore` 忽略的 `application-local.yml`（或通过环境变量 `DB_PASSWORD` 注入）：
```yaml
spring:
  datasource:
    password: 你的本地MySQL密码
```
启动后端服务：
```powershell
cd backend
mvn test
mvn spring-boot:run
```

### 3. 启动前端（端口 5173）
```powershell
cd frontend
npm install
npm run dev
```
访问 `http://localhost:5173`，可点击 **「一键免密体验演示门店」**（或使用演示账号 `demo` / `123456` 登录），亦可注册新餐馆体验空白门店上传 CSV 流水。

---

## 四、一键切换华为云 RDS / Redis / MaaS 与云端部署

1. 复制 `.env.cloud.example` 为 `.env.cloud`（已被 `.gitignore` 屏蔽），填入华为云 RDS、Redis 与 ModelArts Studio（MaaS）连接参数；
2. 执行根目录融合脚本将最新前端产物打包进 Spring Boot 静态目录：
   ```powershell
   .\build-for-cloud.ps1
   ```
3. 在 **华为云码道（CodeArts）** 中使用 `auto-deploy` Skill 配合 `--env-file .env.cloud` 一键部署至华为云 ECS。

---

## 五、开源许可证

本项目基于 [MIT License](./LICENSE) 开源。
