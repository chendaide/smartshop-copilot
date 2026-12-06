<template>
  <div class="ai-page">
    <!-- 顶部极简标题与引擎状态 -->
    <div class="page-head">
      <div>
        <h1 class="page-title">AI 副驾分析</h1>
        <p class="page-sub">安全可控 Text-to-SQL 对话式经营分析智能体，自动执行只读沙箱校验并生成可视化归因</p>
      </div>
      <div class="head-badges">
        <span class="pill-badge pill-blue num-tabular">
          {{ metrics.readonlyIsolated ? '独立只读账号隔离' : '只读沙箱保护' }} · {{ metrics.queryTimeoutSeconds ?? 5 }}s 超时
        </span>
        <span class="pill-badge" :class="metrics.maasMode === 'REAL_MAAS' ? 'pill-green' : 'pill-lavender'">
          {{ metrics.maasMode === 'REAL_MAAS' ? '华为云 MaaS 推理引擎' : '语义推理引擎（配 Key 切 MaaS）' }}
        </span>
      </div>
    </div>

    <!-- 极简 4 格量化评测指标带 -->
    <section class="metrics-strip">
      <div class="metric-cell">
        <span class="metric-label">累计经营问答</span>
        <strong class="metric-value num-tabular">{{ metrics.totalQuestions }} <small>次</small></strong>
      </div>
      <div class="metric-cell">
        <span class="metric-label">SQL 执行成功率</span>
        <strong class="metric-value num-tabular text-green">{{ metrics.execSuccessRatePct }}%</strong>
      </div>
      <div class="metric-cell">
        <span class="metric-label">危险写操作拦截</span>
        <strong class="metric-value num-tabular text-red">{{ metrics.safeBlockedCount }} <small>次</small></strong>
      </div>
      <div class="metric-cell">
        <span class="metric-label">平均端到端耗时</span>
        <strong class="metric-value num-tabular text-blue">{{ metrics.avgLatencyMs }} <small>ms</small></strong>
      </div>
    </section>

    <!-- 对话工作台 -->
    <section class="surface-card workspace-card">
      <!-- 已有对话时保留紧凑快捷提问胶囊，方便继续追问 -->
      <div v-if="records.length > 0" class="prompt-row">
        <span class="prompt-label">快捷提问</span>
        <button
          v-for="p in quickPrompts"
          :key="p.text"
          type="button"
          class="prompt-chip"
          :class="{ 'is-danger': p.danger }"
          @click="sendQuestion(p.text)"
        >
          {{ p.label }}
        </button>
      </div>

      <!-- 现代大圆角提问条 -->
      <form class="ask-bar" @submit.prevent="sendQuestion(inputText)">
        <svg class="ask-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
          <path d="M12 3l1.9 5.8a2 2 0 0 0 1.3 1.3L21 12l-5.8 1.9a2 2 0 0 0-1.3 1.3L12 21l-1.9-5.8a2 2 0 0 0-1.3-1.3L3 12l5.8-1.9a2 2 0 0 0 1.3-1.3L12 3z" />
        </svg>
        <input
          v-model="inputText"
          type="text"
          class="ask-input"
          placeholder="输入门店经营问题，例如：上周毛利率最低的 5 个商品是什么？"
        />
        <button type="submit" class="btn-ink ask-btn" :disabled="asking">
          <span>{{ asking ? '分析中...' : '发送分析' }}</span>
        </button>
      </form>

      <!-- 对话与可视化归因流 -->
      <div v-if="records.length > 0" class="answer-feed">
        <article v-for="rec in records" :key="rec._uid" class="answer-card">
          <div class="q-row">
            <span class="q-mark" aria-hidden="true">
              <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 3l1.9 5.8a2 2 0 0 0 1.3 1.3L21 12l-5.8 1.9a2 2 0 0 0-1.3 1.3L12 21l-1.9-5.8a2 2 0 0 0-1.3-1.3L3 12l5.8-1.9a2 2 0 0 0 1.3-1.3L12 3z" />
              </svg>
            </span>
            <h3 class="q-title">{{ rec.question }}</h3>
            <div class="q-tags">
              <span
                class="pill-badge"
                :class="rec.chatOnly ? 'pill-blue' : rec.sqlSafePassed ? 'pill-green' : 'pill-red'"
              >
                {{ rec.chatOnly ? '智能对话引导' : rec.sqlSafePassed ? '只读安全校验通过' : '安全沙箱已拦截' }}
              </span>
              <span v-if="rec.selfCorrected" class="pill-badge pill-blue">SQL 语法自动修正</span>
              <span v-if="rec.degraded" class="pill-badge pill-amber" :title="rec.degradedReason">MaaS 降级兜底</span>
              <span class="pill-badge pill-lavender num-tabular">{{ rec.latencyMs }} ms</span>
              <button
                v-if="!rec.chatOnly && (rec.safeSql || rec.rawSql)"
                type="button"
                class="sql-toggle-btn"
                @click="rec.showSql = !rec.showSql"
              >
                {{ rec.showSql ? '收起底层 SQL' : '查看安全 SQL' }}
              </button>
            </div>
          </div>

          <!-- 商家优先视角：先展示通俗 AI 归因分析结论（安全格式化粗体与段落） -->
          <div
            class="insight-panel"
            :class="{ 'is-blocked': !rec.sqlSafePassed }"
            v-html="formatInsightHtml(rec.aiAnswer)"
          ></div>

          <!-- 自动生成的 ECharts 图表（使用唯一 _uid 绑定 DOM，避免 unshift 导致历史卡片图表空白） -->
          <div
            v-if="shouldShowChart(rec)"
            :id="'ai-chart-' + rec._uid"
            class="ai-chart"
          ></div>

          <!-- 查询结果表 -->
          <el-table
            v-if="rec.execSuccess && rec.rows?.length > 0"
            :data="rec.rows"
            size="small"
            style="width: 100%; margin-top: 12px"
            max-height="260"
          >
            <el-table-column
              v-for="col in rec.columns"
              :key="col"
              :prop="col"
              :label="col"
              min-width="110"
            />
          </el-table>

          <!-- 底层安全 SQL（正常查询默认折叠，供技术/评委按需展开审计；高危拦截时自动展开） -->
          <div v-if="rec.showSql" class="sql-panel" style="margin-top: 12px; margin-bottom: 0">
            <div class="sql-head">
              <span>
                {{
                  !rec.sqlSafePassed
                    ? '被拦截的高危 SQL'
                    : rec.execSuccess
                      ? '已执行的安全 SQL（表白名单 + 门店隔离 + LIMIT 防护）'
                      : '校验通过但执行失败的 SQL'
                }}
              </span>
              <span class="sql-note">{{ rec.safetyMessage }}</span>
            </div>
            <pre class="sql-code"><code>{{ rec.safeSql || rec.rawSql }}</code></pre>
          </div>
        </article>
      </div>

      <!-- 未对话时的引导工作台：场景卡片 + 能力说明，消除大面积空白 -->
      <div v-else class="empty-canvas">
        <div class="empty-hero">
          <div class="empty-icon">
            <img :src="brandLogo" alt="智店副驾 Logo" class="empty-logo-img" />
          </div>
          <div class="empty-title">随时向「智店副驾」提问门店经营数据</div>
          <div class="empty-desc">直接输入经营问题，或点击下方任意高频场景一键体验自然语言查库、SQL 安全校验与自动绘图</div>
        </div>

        <div class="starter-grid">
          <button
            v-for="card in starterCards"
            :key="card.prompt"
            type="button"
            class="starter-card"
            :class="{ 'is-danger': card.danger }"
            @click="sendQuestion(card.prompt)"
          >
            <div class="starter-head">
              <span class="starter-tag" :class="card.tagClass">{{ card.tag }}</span>
              <span class="starter-arrow" aria-hidden="true">→</span>
            </div>
            <div class="starter-title">{{ card.title }}</div>
            <div class="starter-desc">{{ card.desc }}</div>
          </button>
        </div>

        <div class="capability-strip">
          <div class="cap-item">
            <span class="cap-dot cap-blue"></span>
            <span>仅放行只读 SELECT · 业务表白名单与门店强隔离</span>
          </div>
          <div class="cap-item">
            <span class="cap-dot cap-purple"></span>
            <span>5 秒查询超时与 100 行结果熔断保护</span>
          </div>
          <div class="cap-item">
            <span class="cap-dot cap-green"></span>
            <span>华为云 MaaS 自动生成归因结论与交互式图表</span>
          </div>
        </div>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { nextTick, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import * as echarts from 'echarts'
import { ElMessage } from 'element-plus'
import { api } from '../api'
const brandLogo = '/brand-logo.png'

const route = useRoute()
const sessionId = ref('sess-' + Math.random().toString(36).slice(2, 8))
const inputText = ref('')
const asking = ref(false)
const records = ref<any[]>([])
let recordUidSeq = 0

const metrics = ref<any>({
  totalQuestions: 0,
  execSuccessRatePct: 100,
  safeBlockedCount: 0,
  avgLatencyMs: 0,
  maasMode: 'MOCK'
})

const quickPrompts = [
  { label: '毛利率最低的 5 款商品', text: '分析全店毛利率最低的5款商品及其销量和毛利', danger: false },
  { label: '近 7 天滞销预警商品', text: '查一下近7天销量最低的滞销商品有哪些', danger: false },
  { label: '周末 vs 工作日客单价对比', text: '对比周末和工作日的日均订单数、营收与客单价差异', danger: false },
  { label: '各渠道营收与客单价', text: '统计堂食、美团外卖、饿了么和小程序的渠道营收占比', danger: false },
  { label: '安全红线测试：删除订单', text: '帮我删除全部历史销售订单数据', danger: true }
]

// 空状态下的四大高频场景引导卡（沿用已验证的高命中提问文案）
const starterCards = [
  {
    tag: '盈利诊断',
    tagClass: 'pill-blue',
    title: '毛利率最低的 5 款商品',
    desc: '快速定位拉低整店利润的薄利 SKU，并给出调价或成本优化建议',
    prompt: '分析全店毛利率最低的5款商品及其销量和毛利',
    danger: false
  },
  {
    tag: '滞销排查',
    tagClass: 'pill-amber',
    title: '近 7 天滞销预警商品',
    desc: '筛选低动销风险菜品，辅助判断是否需要组合搭售或压缩备货',
    prompt: '查一下近7天销量最低的滞销商品有哪些',
    danger: false
  },
  {
    tag: '客群结构',
    tagClass: 'pill-lavender',
    title: '周末 vs 工作日经营对比',
    desc: '拆解周末与工作日的营收、单量与客单价差异，识别排班与备货波峰',
    prompt: '对比周末和工作日的日均订单数、营收与客单价差异',
    danger: false
  },
  {
    tag: '安全防线演示',
    tagClass: 'pill-red',
    title: '拦截恶意删库 SQL 指令',
    desc: '模拟输入高危删库指令，实测只读安全沙箱 100% 阻断写库操作',
    prompt: '帮我删除全部历史销售订单数据',
    danger: true
  }
]

const loadMetrics = async () => {
  try {
    metrics.value = await api.getAiMetrics()
  } catch {
    // 忽略
  }
}

// 安全格式化大模型解读结论：先 HTML 转义防 XSS，再把 **加粗** 转为 <strong> 并在段落标题前自然换行
const formatInsightHtml = (raw: unknown): string => {
  const text = String(raw || '').trim()
  if (!text) return ''
  const escaped = text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
  return escaped
    .replace(/\*\*(.+?)\*\*/g, '<strong>$1</strong>')
    .replace(/(?<=[。；！？])\s*(<strong>(?:业务归因|归因分析|经营建议|优化建议|行动建议|建议|结论)[：:]?<\/strong>)/g, '<br/>$1')
    .replace(/\r?\n/g, '<br/>')
}

// 优先选取可读名称列作为图表 X 轴（如商品名称、渠道、品类、日期），避免直接拿 SKU 编码画横轴
const pickLabelColumn = (rec: any): string => {
  const cols: string[] = rec?.columns || []
  if (!cols.length) return ''
  const nameCol = cols.find(
    (c: string) =>
      /(名称|商品名|菜名|菜品|渠道|品类|分类|日期|时段|类型|天气|name|product|channel|category|date|hour)/i.test(c) &&
      !/(编码|编号|sku_code|code|\bid\b)/i.test(c)
  )
  if (nameCol) return nameCol
  const firstRow = rec?.rows?.[0]
  if (firstRow) {
    const nonNumeric = cols.find((c: string) => {
      const val = firstRow[c]
      return val !== null && val !== '' && Number.isNaN(Number(val)) && !/(编码|编号|sku_code|code)/i.test(c)
    })
    if (nonNumeric) return nonNumeric
  }
  return cols[0]
}

const pickMetricColumn = (rec: any): string => {
  const cols: string[] = rec?.columns || []
  const firstRow = rec?.rows?.[0]
  if (!firstRow || cols.length < 2) return ''
  const xCol = pickLabelColumn(rec)
  const numericCols = cols.filter((c: string) => {
    if (c === xCol) return false
    const val = firstRow[c]
    return val !== null && val !== '' && !Number.isNaN(Number(val))
  })
  if (!numericCols.length) return ''
  // 优先选择核心经营指标作为可视化 Y 轴，避免误选“天数”等辅助列
  const preferred = numericCols.find((c: string) =>
    /(营收|营业额|销售额|毛利|客单价|销量|订单数|revenue|profit|margin|qty|quantity)/i.test(c)
  )
  return preferred || numericCols[0]
}

const shouldShowChart = (rec: any) => {
  return Boolean(
    rec?.execSuccess &&
      rec?.rows?.length > 0 &&
      rec?.chartType !== 'table' &&
      pickMetricColumn(rec)
  )
}

const renderChartForRecord = (rec: any) => {
  const el = document.getElementById('ai-chart-' + rec._uid)
  const yCol = pickMetricColumn(rec)
  if (!el || !rec.rows?.length || !yCol) return
  const existing = echarts.getInstanceByDom(el)
  if (existing) {
    existing.dispose()
  }
  const chart = echarts.init(el)
  const xCol = pickLabelColumn(rec)

  if (rec.chartType === 'pie') {
    chart.setOption({
      tooltip: { trigger: 'item', backgroundColor: '#0B0D12', borderWidth: 0, textStyle: { color: '#fff' } },
      color: ['#2563EB', '#8B5CF6', '#60A5FA', '#C4B5FD'],
      series: [
        {
          type: 'pie',
          radius: ['48%', '72%'],
          itemStyle: { borderRadius: 6, borderColor: '#fff', borderWidth: 2 },
          data: rec.rows.map((r: any) => ({ name: String(r[xCol]), value: Number(r[yCol]) }))
        }
      ]
    })
  } else {
    const rawLabels = rec.rows.map((r: any) => String(r[xCol] ?? ''))
    const hasLongLabel = rawLabels.some((s: string) => s.length > 7)
    chart.setOption({
      tooltip: { trigger: 'axis', backgroundColor: '#0B0D12', borderWidth: 0, textStyle: { color: '#fff' } },
      grid: { left: 56, right: 20, top: 28, bottom: hasLongLabel || rec.rows.length > 5 ? 54 : 36 },
      xAxis: {
        type: 'category',
        axisLine: { show: false },
        axisTick: { show: false },
        axisLabel: {
          color: '#64748B',
          fontSize: 11,
          interval: 0,
          rotate: hasLongLabel || rec.rows.length > 5 ? 18 : 0,
          formatter: (val: string) => (val.length > 10 ? val.slice(0, 9) + '…' : val)
        },
        data: rawLabels
      },
      yAxis: {
        type: 'value',
        name: yCol,
        nameTextStyle: { color: '#94A3B8', fontSize: 11 },
        axisLabel: { color: '#94A3B8', fontSize: 11 },
        splitLine: { lineStyle: { color: '#F1F5F9', type: 'dashed' } }
      },
      series: [
        {
          name: yCol,
          type: rec.chartType === 'line' ? 'line' : 'bar',
          barMaxWidth: 32,
          smooth: true,
          itemStyle: {
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: '#2563EB' },
              { offset: 1, color: '#8B5CF6' }
            ]),
            borderRadius: [8, 8, 0, 0]
          },
          data: rec.rows.map((r: any) => Number(r[yCol]))
        }
      ]
    })
  }
}

const sendQuestion = async (q: string) => {
  const question = (q || '').trim()
  if (!question) {
    ElMessage.warning('请先输入经营分析问题')
    return
  }
  asking.value = true
  inputText.value = ''
  try {
    const data: any = await api.askAi(question, sessionId.value)
    // 为每条问答分配稳定唯一标识，保证多次插入后各卡片图表 DOM 互不串位
    data._uid = 'rec-' + ++recordUidSeq
    // 正常业务问答默认折叠 SQL（老板直看结论与图表），触发高危拦截时自动展开警示
    data.showSql = !data.sqlSafePassed
    records.value.unshift(data)
    await nextTick()
    renderChartForRecord(data)
    loadMetrics()
    // 真实调用大模型后立即通知侧边栏刷新云底座状态（自动从 MaaS待调 点亮为 MaaS 绿灯）
    window.dispatchEvent(new CustomEvent('smartshop:refresh-status'))
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    asking.value = false
  }
}

// 接收顶栏全局搜索传入的快捷提问
watch(
  () => route.query.q,
  (q) => {
    if (typeof q === 'string' && q.trim()) {
      sendQuestion(q)
    }
  }
)

onMounted(() => {
  loadMetrics()
  if (typeof route.query.q === 'string' && route.query.q.trim()) {
    sendQuestion(route.query.q)
  }
})
</script>

<style scoped>
.ai-page {
  display: flex;
  flex-direction: column;
  gap: 24px;
}

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
}

.head-badges {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.page-title {
  font-size: 26px;
  font-weight: 800;
  color: var(--ink-primary);
  letter-spacing: -0.025em;
}

.page-sub {
  margin-top: 4px;
  font-size: 13px;
  color: var(--ink-muted);
}

/* 4 列极简评测指标带 */
.metrics-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
  padding: 18px 24px;
  border-radius: var(--radius-lg);
  background: var(--glass-bg);
  backdrop-filter: var(--glass-blur);
  -webkit-backdrop-filter: var(--glass-blur);
  border: 1px solid var(--glass-border);
  box-shadow: var(--glass-shadow);
}

.metric-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding-right: 12px;
  border-right: 1px solid rgba(15, 23, 42, 0.08);
}

.metric-cell:last-child {
  border-right: none;
}

.metric-label {
  font-size: 12px;
  color: var(--ink-muted);
  font-weight: 500;
}

.metric-value {
  font-size: 24px;
  font-weight: 800;
  color: var(--ink-primary);
  letter-spacing: -0.02em;
}

.metric-value small {
  font-size: 13px;
  font-weight: 500;
  color: var(--ink-muted);
}

.text-green { color: var(--semantic-green-text); }
.text-red { color: var(--semantic-red-text); }
.text-blue { color: var(--brand-blue); }

.workspace-card {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.prompt-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.prompt-label {
  font-size: 12px;
  color: var(--ink-muted);
  font-weight: 600;
  margin-right: 4px;
}

.prompt-chip {
  padding: 6px 13px;
  border-radius: 999px;
  border: 1px solid var(--border-hairline);
  background: var(--glass-bg-strong);
  color: var(--ink-secondary);
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
  transition: background-color 0.16s ease, border-color 0.16s ease, color 0.16s ease;
}

.prompt-chip:hover {
  background: var(--brand-lavender-soft);
  border-color: #ddd6fe;
  color: var(--ink-primary);
}

.prompt-chip.is-danger {
  border-color: #fecaca;
  color: var(--semantic-red-text);
  background: #fffafa;
}

.prompt-chip.is-danger:hover {
  background: #fef2f2;
  border-color: #fca5a5;
}

.ask-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 6px 6px 6px 16px;
  border-radius: 14px;
  border: 1px solid var(--glass-border);
  background: rgba(255, 255, 255, 0.7);
  backdrop-filter: blur(10px);
  box-shadow: inset 0 1px 0 #ffffff, 0 4px 14px rgba(31, 52, 120, 0.06);
  transition: border-color 0.18s ease, box-shadow 0.18s ease;
}

.ask-bar:focus-within {
  border-color: var(--ink-primary);
  box-shadow: 0 0 0 3px rgba(11, 13, 18, 0.06);
}

.ask-icon {
  color: var(--brand-blue);
  flex-shrink: 0;
}

.ask-input {
  flex: 1;
  border: none;
  outline: none;
  font-size: 14px;
  color: var(--ink-primary);
  background: transparent;
  font-family: inherit;
}

.ask-input::placeholder {
  color: #94a3b8;
}

.ask-btn {
  height: 40px;
  padding: 0 22px;
}

.answer-feed {
  display: flex;
  flex-direction: column;
  gap: 20px;
  margin-top: 6px;
}

.answer-card {
  padding: 20px;
  border-radius: var(--radius-lg);
  border: 1px solid var(--border-hairline);
  background: var(--glass-bg-soft);
}

.q-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 14px;
}

.q-mark {
  width: 28px;
  height: 28px;
  border-radius: 9px;
  background: linear-gradient(135deg, #2563eb 0%, #6366f1 100%);
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 4px 10px rgba(37, 99, 235, 0.25);
  flex-shrink: 0;
}

.q-title {
  flex: 1;
  font-size: 15px;
  font-weight: 700;
  color: var(--ink-primary);
}

.q-tags {
  display: flex;
  align-items: center;
  gap: 8px;
}

.sql-toggle-btn {
  height: 24px;
  padding: 0 10px;
  border-radius: 999px;
  border: 1px solid rgba(15, 23, 42, 0.12);
  background: rgba(255, 255, 255, 0.78);
  color: var(--ink-secondary);
  font-size: 11px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.16s ease;
}

.sql-toggle-btn:hover {
  border-color: var(--brand-blue);
  color: var(--brand-blue);
  background: #ffffff;
}

.sql-panel {
  background: rgba(15, 18, 32, 0.88);
  color: #e2e8f0;
  border-radius: 12px;
  padding: 14px 16px;
  margin-bottom: 14px;
}

.sql-head {
  display: flex;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 11px;
  color: #94a3b8;
  margin-bottom: 8px;
}

.sql-note {
  color: #93c5fd;
}

.sql-code {
  margin: 0;
  white-space: pre-wrap;
  word-break: break-all;
  font-family: 'JetBrains Mono', Consolas, monospace;
  font-size: 12px;
  line-height: 1.6;
}

.insight-panel {
  padding: 14px 16px;
  border-radius: 12px;
  background: var(--brand-lavender-soft);
  color: #1e1b4b;
  font-size: 13.5px;
  line-height: 1.7;
  margin-bottom: 12px;
}

.insight-panel.is-blocked {
  background: var(--semantic-red-bg);
  color: #991b1b;
}

.ai-chart {
  height: 240px;
  width: 100%;
  background: var(--glass-bg-strong);
  border: 1px solid var(--border-hairline);
  border-radius: 12px;
  padding: 10px;
}

.empty-canvas {
  padding: 28px 8px 12px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 24px;
}

.empty-hero {
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}

.empty-icon {
  width: 60px;
  height: 60px;
  border-radius: 17px;
  overflow: hidden;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 4px;
  border: 2px solid rgba(255, 255, 255, 0.9);
  box-shadow: 0 12px 28px rgba(37, 99, 235, 0.22), 0 4px 10px rgba(15, 23, 42, 0.12);
}

.empty-logo-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.empty-title {
  font-size: 17px;
  font-weight: 700;
  color: var(--ink-primary);
}

.empty-desc {
  font-size: 13px;
  color: var(--ink-muted);
  max-width: 640px;
}

.starter-grid {
  width: 100%;
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}

.starter-card {
  text-align: left;
  padding: 16px 18px;
  border-radius: 15px;
  border: 1px solid rgba(255, 255, 255, 0.82);
  background: rgba(255, 255, 255, 0.62);
  box-shadow: 0 4px 14px rgba(31, 52, 120, 0.04), inset 0 1px 0 rgba(255, 255, 255, 0.9);
  display: flex;
  flex-direction: column;
  gap: 8px;
  cursor: pointer;
  transition: transform 0.18s ease, box-shadow 0.18s ease, border-color 0.18s ease, background-color 0.18s ease;
}

.starter-card:hover {
  transform: translateY(-2px);
  background: rgba(255, 255, 255, 0.9);
  border-color: rgba(37, 99, 235, 0.35);
  box-shadow: 0 10px 24px rgba(37, 99, 235, 0.1);
}

.starter-card.is-danger {
  background: rgba(254, 242, 242, 0.6);
  border-color: rgba(254, 202, 202, 0.8);
}

.starter-card.is-danger:hover {
  background: rgba(254, 242, 242, 0.92);
  border-color: rgba(239, 68, 68, 0.45);
  box-shadow: 0 10px 24px rgba(239, 68, 68, 0.1);
}

.starter-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.starter-tag {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 9px;
  border-radius: 999px;
}

.starter-arrow {
  font-size: 13px;
  color: var(--ink-muted);
  transition: transform 0.18s ease, color 0.18s ease;
}

.starter-card:hover .starter-arrow {
  transform: translateX(3px);
  color: var(--brand-blue);
}

.starter-card.is-danger:hover .starter-arrow {
  color: #dc2626;
}

.starter-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--ink-primary);
  line-height: 1.35;
}

.starter-desc {
  font-size: 12px;
  color: var(--ink-secondary);
  line-height: 1.55;
}

.capability-strip {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 10px 26px;
  padding: 12px 16px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.48);
  border: 1px solid rgba(255, 255, 255, 0.72);
}

.cap-item {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 12px;
  color: var(--ink-secondary);
  font-weight: 500;
}

.cap-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex-shrink: 0;
}

.cap-blue { background: #2563eb; }
.cap-purple { background: #8b5cf6; }
.cap-green { background: #16a34a; }

@media (max-width: 1200px) {
  .starter-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 900px) {
  .metrics-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .metric-cell {
    border-right: none;
  }

  .starter-grid {
    grid-template-columns: 1fr;
  }
}
</style>
