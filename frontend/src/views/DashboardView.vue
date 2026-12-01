<template>
  <div class="dashboard-page" v-loading="loading">
    <!-- 页面主标题与极简控制栏（复刻参考图 Analytics 头部布局） -->
    <div class="page-head">
      <div class="head-left">
        <h1 class="page-title">经营诊断</h1>
        <span v-if="overview?.kpi" class="date-pill num-tabular">
          {{ overview.kpi.startDate }} — {{ overview.kpi.endDate }}
        </span>
        <button
          type="button"
          class="speed-pill num-tabular"
          :class="{ 'is-hit': overview?.fromCache }"
          title="点击清空缓存并执行直查数据库测速"
          @click="clearAndQuery"
        >
          <span class="speed-dot"></span>
          <span>{{ overview?.fromCache ? '缓存命中' : '直查库' }} {{ overview?.queryTimeMs ?? '-' }} ms</span>
        </button>
      </div>

      <div class="head-right">
        <div class="control-group">
          <span class="control-label">周期</span>
          <el-select v-model="days" class="compact-select" @change="loadOverview(false)">
            <el-option label="近 7 天" :value="7" />
            <el-option label="近 14 天" :value="14" />
            <el-option label="近 30 天" :value="30" />
          </el-select>
        </div>

        <div class="control-group">
          <span class="control-label">毛利红线</span>
          <el-input-number
            v-model="marginThreshold"
            :min="10"
            :max="60"
            :step="5"
            size="small"
            controls-position="right"
            style="width: 78px"
            @change="handleThresholdChange"
          />
          <span class="control-unit">%</span>
        </div>

        <button type="button" class="btn-ghost" @click="openProductDrawer">商品成本</button>

        <button type="button" class="btn-ink" :disabled="exportingReport" @click="handleExportReport">
          <span>{{ exportingReport ? '导出中...' : '导出诊断周报' }}</span>
          <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
            <line x1="12" y1="19" x2="12" y2="5" />
            <polyline points="5 12 12 5 19 12" />
          </svg>
        </button>
      </div>
    </div>

    <!-- 核心三联可视化区（呼应参考图 Sales + Leads + Orders 三栏美学） -->
    <section class="hero-trio">
      <!-- 1. 营收与毛利趋势（Sales 风格） -->
      <div class="trio-col surface-card">
        <div class="block-header">
          <span class="block-title">营收趋势</span>
          <button type="button" class="link-action" @click="openProductDrawer">调价测算</button>
        </div>
        <div class="hero-kpi">
          <div class="hero-kpi-main num-tabular">¥ {{ formatNum(overview?.kpi?.totalRevenue) }}</div>
          <span class="pill-badge pill-green num-tabular">
            毛利率 {{ overview?.kpi?.grossMarginPct ?? 0 }}%
          </span>
        </div>
        <div class="hero-kpi-sub num-tabular">
          总毛利 ¥ {{ formatNum(overview?.kpi?.totalProfit) }} · {{ overview?.kpi?.orderCount ?? 0 }} 单 · 客单 ¥ {{ formatNum(overview?.kpi?.avgOrderValue) }}
        </div>
        <div ref="trendChartRef" class="trio-chart"></div>
      </div>

      <!-- 2. 近期营收与毛利双色柱状结构（Leads 风格：电光蓝 + 薰衣草紫 + 虚线均值） -->
      <div class="trio-col surface-card">
        <div class="block-header">
          <span class="block-title">营收结构</span>
          <div class="mini-legend">
            <span class="lg-item"><i class="lg-dash"></i>均值</span>
            <span class="lg-item"><i class="lg-sq blue"></i>毛利</span>
            <span class="lg-item"><i class="lg-sq purple"></i>成本</span>
          </div>
        </div>
        <div ref="structureChartRef" class="trio-chart tall"></div>
      </div>

      <!-- 3. 渠道 × 时段客流热力矩阵（Orders 风格：薰衣草紫热力方格，支持切换渠道环形图） -->
      <div class="trio-col surface-card">
        <div class="block-header">
          <div class="title-tabs">
            <button
              type="button"
              class="tab-pill"
              :class="{ active: rightChartMode === 'heatmap' }"
              @click="switchRightChart('heatmap')"
            >
              客流热力
            </button>
            <button
              type="button"
              class="tab-pill"
              :class="{ active: rightChartMode === 'channel' }"
              @click="switchRightChart('channel')"
            >
              渠道占比
            </button>
          </div>
          <div v-if="rightChartMode === 'heatmap'" class="heat-legend">
            <span>低</span>
            <i class="hl-box l1"></i>
            <i class="hl-box l2"></i>
            <i class="hl-box l3"></i>
            <i class="hl-box l4"></i>
            <span>高</span>
          </div>
        </div>

        <!-- 薰衣草紫热力矩阵 -->
        <div v-if="rightChartMode === 'heatmap'" class="heatmap-wrap">
          <div class="heatmap-grid">
            <div v-for="row in heatmapMatrix.rows" :key="row.label" class="hm-row">
              <div class="hm-row-label">{{ row.label }}</div>
              <div
                v-for="(cell, cIdx) in row.cells"
                :key="`${row.label}-${cIdx}`"
                class="hm-cell num-tabular"
                :class="cell.levelClass"
                :title="`${row.label} · ${heatmapMatrix.hours[cIdx]}:00 预计订单约 ${cell.value} 单`"
              >
                <span>{{ cell.value }}</span>
              </div>
            </div>
            <div class="hm-corner"></div>
            <div v-for="h in heatmapMatrix.hours" :key="h" class="hm-col-label num-tabular">{{ h }}</div>
          </div>
        </div>

        <!-- 渠道结构环形图 -->
        <div v-else ref="channelChartRef" class="trio-chart tall"></div>
      </div>
    </section>

    <!-- 中排：SKU「销量 × 毛利率」四象限诊断矩阵 -->
    <section class="surface-card matrix-section">
      <div class="block-header">
        <div>
          <div class="block-title">菜品「销量 × 毛利率」四象限诊断矩阵</div>
          <div class="block-subtitle">红色虚线为当前 {{ marginThreshold }}% 低毛利预警红线，点击右上角「商品成本」可实时调价刷新</div>
        </div>
        <div class="mini-legend">
          <span class="lg-item"><i class="lg-dot blue"></i>健康明星品</span>
          <span class="lg-item"><i class="lg-dot amber"></i>滞销关注</span>
          <span class="lg-item"><i class="lg-dot red"></i>低毛利告警</span>
        </div>
      </div>
      <div ref="matrixChartRef" class="matrix-chart"></div>
    </section>

    <!-- 下排双栏（呼应参考图 Transactions 极简列表 + 右下角 AI 视觉聚焦卡） -->
    <section class="bottom-split">
      <!-- 左侧：经营异常与整改闭环列表 -->
      <div id="alerts-section" class="alerts-panel surface-card">
        <div class="block-header">
          <div class="alerts-heading">
            <span class="block-title">经营异常告警</span>
            <span class="block-subtitle num-tabular">{{ unresolvedAlertCount }} 项待处理 · 共 {{ alerts.length }} 项</span>
          </div>
          <div class="alerts-actions">
            <button
              type="button"
              class="btn-ghost btn-xs"
              :disabled="rescanningAlerts"
              @click="handleManualRescan"
            >
              {{ rescanningAlerts ? '扫描中...' : '重新扫描' }}
            </button>
            <button type="button" class="link-action" @click="router.push('/marketing')">
              去营销工坊处理
            </button>
          </div>
        </div>

        <div v-if="alerts.length === 0" class="empty-state">
          暂无经营异常告警，当前门店营收与毛利表现健康。
        </div>

        <div v-else class="tx-list">
          <div class="tx-head">
            <span>目标商品与诊断</span>
            <span>状态</span>
            <span>异常类型</span>
            <span class="text-right">操作</span>
          </div>

          <div class="tx-rows-scroll">
            <div
              v-for="item in alerts"
              :key="item.id"
              class="tx-row"
              :class="{ 'is-resolved': item.status === 1 }"
            >
              <div class="tx-main">
                <AlertEntityIcon
                  :target-name="item.targetName"
                  :alert-type="item.alertType"
                  :severity="item.severity"
                />
                <div class="tx-info">
                  <div class="tx-title-line">
                    <span class="tx-name">{{ item.targetName }}</span>
                    <span class="tx-date num-tabular">{{ item.alertDate }}</span>
                  </div>
                  <div class="tx-desc">{{ item.description }}</div>
                  <div class="tx-suggest">AI 建议：{{ item.aiSuggestion }}</div>
                </div>
              </div>

              <div class="tx-status">
                <span class="st-dot" :class="item.status === 1 ? 'done' : severityClass(item.severity)"></span>
                <span>{{ item.status === 1 ? '已处理' : severityLabel(item.severity) }}</span>
              </div>

              <div class="tx-type">{{ item.alertType }}</div>

              <div class="tx-action">
                <span v-if="item.status === 1" class="pill-badge pill-green">已闭环</span>
                <button v-else type="button" class="btn-ghost btn-xs" @click="handleResolve(item.id)">
                  标记已处理
                </button>
              </div>
            </div>
          </div>
        </div>
      </div>

      <!-- 右侧：AI 副驾智能洞察引导卡（复刻参考图右下角 3D 立方体聚焦卡片） -->
      <div class="spotlight-panel surface-card">
        <div class="block-header">
          <span class="block-title">AI 副驾洞察</span>
          <button type="button" class="link-action" @click="router.push('/restock')">明日备货建议</button>
        </div>

        <div class="spotlight-card" @click="router.push('/ai-analyst')">
          <div class="cube-stage" aria-hidden="true">
            <svg width="78" height="78" viewBox="0 0 80 80" fill="none">
              <defs>
                <linearGradient id="cubeTop" x1="16" y1="10" x2="64" y2="38" gradientUnits="userSpaceOnUse">
                  <stop stop-color="#60A5FA" />
                  <stop offset="1" stop-color="#3B82F6" />
                </linearGradient>
                <linearGradient id="cubeLeft" x1="16" y1="26" x2="40" y2="68" gradientUnits="userSpaceOnUse">
                  <stop stop-color="#2563EB" />
                  <stop offset="1" stop-color="#1D4ED8" />
                </linearGradient>
                <linearGradient id="cubeRight" x1="40" y1="26" x2="66" y2="68" gradientUnits="userSpaceOnUse">
                  <stop stop-color="#8B5CF6" />
                  <stop offset="1" stop-color="#4F46E5" />
                </linearGradient>
              </defs>
              <ellipse cx="40" cy="70" rx="22" ry="5" fill="#CBD5E1" fill-opacity="0.45" />
              <path d="M40 12L64 24L40 36L16 24L40 12Z" fill="url(#cubeTop)" />
              <path d="M16 24L40 36V64L16 52V24Z" fill="url(#cubeLeft)" />
              <path d="M64 24L40 36V64L64 52V24Z" fill="url(#cubeRight)" />
              <path d="M26 44L33 39L37 42L45 34" stroke="#FFFFFF" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round" />
            </svg>
          </div>

          <div class="spotlight-body">
            <div class="spotlight-kicker">需要更深度的归因？</div>
            <div class="spotlight-headline">
              一键唤醒 <span class="accent-blue">AI 经营副驾</span>
            </div>
            <p class="spotlight-copy">
              当前监测到 <strong class="num-tabular">{{ unresolvedAlertCount }}</strong> 项待处理异常，支持自然语言安全查库、自动绘制图表并生成降本备货与促销方案。
            </p>
          </div>

          <div class="spotlight-footer">
            <div class="spotlight-metric num-tabular">
              <strong>{{ overview?.kpi?.totalQuantity ?? 0 }}</strong>
              <span>份 / {{ days }}天销量</span>
            </div>
            <span class="spotlight-arrow">立即对话 →</span>
          </div>
        </div>
      </div>
    </section>

    <!-- 商品售价与成本在线管理抽屉 -->
    <el-drawer v-model="productDrawerVisible" title="门店商品售价与成本在线管理" size="640px">
      <p class="drawer-tip">
        修改任意菜品的零售价、单位成本或保质期后点击「保存」，系统将实时写入数据库并刷新毛利四象限矩阵与备货计算。
      </p>
      <el-table :data="productList" size="small">
        <el-table-column prop="skuCode" label="SKU" width="82" />
        <el-table-column prop="productName" label="商品名称" min-width="110" />
        <el-table-column label="售价(元)" width="112">
          <template #default="{ row }">
            <el-input-number v-model="row.unitPrice" :min="1" :precision="2" :step="1" size="small" style="width: 92px" />
          </template>
        </el-table-column>
        <el-table-column label="成本(元)" width="112">
          <template #default="{ row }">
            <el-input-number v-model="row.unitCost" :min="0.5" :precision="2" :step="0.5" size="small" style="width: 92px" />
          </template>
        </el-table-column>
        <el-table-column label="保质(天)" width="88">
          <template #default="{ row }">
            <el-input-number v-model="row.shelfLifeDays" :min="1" :max="30" size="small" style="width: 68px" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="76" align="right">
          <template #default="{ row }">
            <button type="button" class="link-action" @click="handleSaveProduct(row)">保存</button>
          </template>
        </el-table-column>
      </el-table>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import * as echarts from 'echarts'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import { authState, currentStore, setAlertCount } from '../stores/auth'
import AlertEntityIcon from '../components/AlertEntityIcon.vue'

const router = useRouter()

const days = ref(30)
const marginThreshold = ref(Number(currentStore.value?.marginThreshold ?? 25))
const exportingReport = ref(false)
const loading = ref(false)
const rescanningAlerts = ref(false)
const overview = ref<any>(null)
const alerts = ref<any[]>([])
const productDrawerVisible = ref(false)
const productList = ref<any[]>([])
const rightChartMode = ref<'heatmap' | 'channel'>('heatmap')

const trendChartRef = ref<HTMLElement | null>(null)
const structureChartRef = ref<HTMLElement | null>(null)
const channelChartRef = ref<HTMLElement | null>(null)
const matrixChartRef = ref<HTMLElement | null>(null)

let charts: echarts.ECharts[] = []

const unresolvedAlertCount = computed(() => alerts.value.filter((a) => a.status === 0).length)

const formatNum = (val: any) => {
  if (val === undefined || val === null) return '0.00'
  return Number(val).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

const severityClass = (sev: string) => {
  if (sev === 'HIGH') return 'high'
  if (sev === 'MEDIUM') return 'medium'
  return 'low'
}

const severityLabel = (sev: string) => {
  if (sev === 'HIGH') return '高危待办'
  if (sev === 'MEDIUM') return '中危关注'
  return '常规提示'
}

// 基于真实渠道占比与分时段客流构建「渠道 × 时段」热力矩阵（复刻参考图 Orders 视觉）
const heatmapMatrix = computed(() => {
  const hours = ['09', '11', '13', '17', '19', '21']
  const chList = overview.value?.channelStats || []
  const hourly = overview.value?.hourlyStats || []

  const defaultChannels = [
    { channel: '堂食', revenue: 45 },
    { channel: '美团外卖', revenue: 30 },
    { channel: '饿了么', revenue: 15 },
    { channel: '小程序', revenue: 10 }
  ]
  const channels = chList.length ? chList.slice(0, 4) : defaultChannels
  const totalChRev = channels.reduce((s: number, c: any) => s + Number(c.revenue || 0), 0) || 1

  const hourWeights = hours.map((h) => {
    const hNum = Number(h)
    const matched = hourly.filter((x: any) => Math.abs(Number(x.saleHour) - hNum) <= 1)
    const sum = matched.reduce((s: number, x: any) => s + Number(x.orderCount || 0), 0)
    return sum || (hNum === 11 || hNum === 19 ? 42 : hNum === 13 || hNum === 17 ? 26 : 12)
  })

  const rawRows = channels.map((c: any) => {
    const share = Number(c.revenue || 0) / totalChRev
    const vals = hourWeights.map((w) => Math.max(1, Math.round(w * share)))
    return { label: String(c.channel).slice(0, 4), vals }
  })

  const maxVal = Math.max(...rawRows.flatMap((r) => r.vals), 1)
  const rows = rawRows.map((r) => ({
    label: r.label,
    cells: r.vals.map((v) => {
      const ratio = v / maxVal
      let levelClass = 'lv1'
      if (ratio >= 0.8) levelClass = 'lv5'
      else if (ratio >= 0.6) levelClass = 'lv4'
      else if (ratio >= 0.4) levelClass = 'lv3'
      else if (ratio >= 0.2) levelClass = 'lv2'
      return { value: v, levelClass }
    })
  }))

  return { hours, rows }
})

const switchRightChart = async (mode: 'heatmap' | 'channel') => {
  rightChartMode.value = mode
  if (mode === 'channel') {
    await nextTick()
    renderChannelChart()
  }
}

const renderChannelChart = () => {
  if (!channelChartRef.value || !overview.value) return
  const existing = echarts.getInstanceByDom(channelChartRef.value)
  if (existing) existing.dispose()

  const c = echarts.init(channelChartRef.value)
  const ch = overview.value.channelStats || []
  c.setOption({
    tooltip: {
      trigger: 'item',
      backgroundColor: '#0B0D12',
      borderWidth: 0,
      textStyle: { color: '#fff', fontSize: 12 },
      formatter: '{b}<br/>营收：¥{c} ({d}%)'
    },
    legend: {
      bottom: 0,
      icon: 'circle',
      itemWidth: 8,
      itemHeight: 8,
      textStyle: { color: '#64748B', fontSize: 12 }
    },
    color: ['#2563EB', '#8B5CF6', '#60A5FA', '#C4B5FD'],
    series: [
      {
        type: 'pie',
        radius: ['52%', '74%'],
        center: ['50%', '43%'],
        itemStyle: { borderRadius: 6, borderColor: '#fff', borderWidth: 3 },
        label: { show: false },
        data: ch.map((item: any) => ({ name: item.channel, value: Number(item.revenue) }))
      }
    ]
  })
  charts.push(c)
}

const renderCharts = () => {
  charts.forEach((c) => c.dispose())
  charts = []
  if (!overview.value) return

  const daily = overview.value.dailyTrend || []

  // 1. 左图：极简双折线营收与毛利趋势（复刻 Sales 折线）
  if (trendChartRef.value) {
    const c = echarts.init(trendChartRef.value)
    c.setOption({
      tooltip: {
        trigger: 'axis',
        backgroundColor: '#0B0D12',
        borderWidth: 0,
        textStyle: { color: '#fff', fontSize: 12 }
      },
      grid: { left: 8, right: 8, top: 14, bottom: 22, containLabel: false },
      xAxis: {
        type: 'category',
        boundaryGap: false,
        axisLine: { show: false },
        axisTick: { show: false },
        axisLabel: { color: '#94A3B8', fontSize: 11, interval: 'auto' },
        data: daily.map((d: any) => String(d.saleDate).slice(5))
      },
      yAxis: {
        type: 'value',
        show: false
      },
      series: [
        {
          name: '日营收(元)',
          type: 'line',
          smooth: 0.3,
          showSymbol: false,
          symbolSize: 6,
          lineStyle: { width: 2.2, color: '#2563EB' },
          itemStyle: { color: '#2563EB' },
          areaStyle: {
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: 'rgba(37, 99, 235, 0.14)' },
              { offset: 1, color: 'rgba(37, 99, 235, 0.0)' }
            ])
          },
          data: daily.map((d: any) => Number(d.revenue))
        },
        {
          name: '日毛利(元)',
          type: 'line',
          smooth: 0.3,
          showSymbol: false,
          lineStyle: { width: 1.6, color: '#CBD5E1' },
          itemStyle: { color: '#94A3B8' },
          data: daily.map((d: any) => Number(d.profit))
        }
      ]
    })
    charts.push(c)
  }

  // 2. 中图：电光蓝 + 薰衣草紫堆叠柱状图 + 均值虚线（复刻 Leads 视觉重心）
  if (structureChartRef.value) {
    const c = echarts.init(structureChartRef.value)
    const slice = daily.slice(-6)
    const profits = slice.map((d: any) => Number(d.profit))
    const costs = slice.map((d: any) => Math.max(0, Number(d.revenue) - Number(d.profit)))
    const avgRev = slice.length
      ? Math.round(slice.reduce((s: number, d: any) => s + Number(d.revenue), 0) / slice.length)
      : 0

    c.setOption({
      tooltip: {
        trigger: 'axis',
        axisPointer: { type: 'none' },
        backgroundColor: '#0B0D12',
        borderWidth: 0,
        textStyle: { color: '#fff', fontSize: 12 }
      },
      grid: { left: 38, right: 10, top: 18, bottom: 24 },
      xAxis: {
        type: 'category',
        axisLine: { show: false },
        axisTick: { show: false },
        axisLabel: { color: '#94A3B8', fontSize: 11 },
        data: slice.map((d: any) => String(d.saleDate).slice(5))
      },
      yAxis: {
        type: 'value',
        splitNumber: 3,
        axisLabel: { color: '#94A3B8', fontSize: 11 },
        splitLine: { lineStyle: { color: '#F1F5F9', type: 'dashed' } }
      },
      series: [
        {
          name: '日毛利',
          type: 'bar',
          stack: 'rev',
          barWidth: 22,
          itemStyle: {
            borderRadius: [0, 0, 6, 6],
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: '#2563EB' },
              { offset: 1, color: '#1D4ED8' }
            ])
          },
          data: profits
        },
        {
          name: '成本支出',
          type: 'bar',
          stack: 'rev',
          barWidth: 22,
          itemStyle: {
            borderRadius: [8, 8, 0, 0],
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: '#C4B5FD' },
              { offset: 1, color: '#A78BFA' }
            ])
          },
          markLine: {
            silent: true,
            symbol: 'none',
            label: { show: false },
            lineStyle: { color: '#0B0D12', type: 'dashed', width: 1.2 },
            data: [{ yAxis: avgRev }]
          },
          data: costs
        }
      ]
    })
    charts.push(c)
  }

  // 3. 右图（若切换到渠道占比）
  if (rightChartMode.value === 'channel') {
    renderChannelChart()
  }

  // 4. 中排：SKU 销量 × 毛利率四象限散点矩阵（智能防重叠 + 支持滚轮缩放）
  if (matrixChartRef.value) {
    const c = echarts.init(matrixChartRef.value)
    const matrix = overview.value.skuMatrix || []
    const isDense = matrix.length > 16

    // 多 SKU 场景下仅常驻标注最具代表性的畅销 Top3 与关注/低毛利 Top3，其余悬停查看，彻底杜绝文字糊成一团
    const highlightNames = new Set<string>()
    if (isDense) {
      ;[...matrix]
        .sort((a: any, b: any) => Number(b.totalQuantity) - Number(a.totalQuantity))
        .slice(0, 3)
        .forEach((m: any) => highlightNames.add(m.productName))
      ;[...matrix]
        .sort((a: any, b: any) => Number(a.grossMarginPct) - Number(b.grossMarginPct))
        .slice(0, 3)
        .forEach((m: any) => highlightNames.add(m.productName))
    }

    const trimLabel = (txt: string) => (txt && txt.length > 12 ? txt.slice(0, 12) + '…' : txt)
    const escapeHtml = (val: unknown) =>
      String(val ?? '')
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;')
        .replace(/'/g, '&#39;')

    c.setOption({
      tooltip: {
        backgroundColor: '#0B0D12',
        borderWidth: 0,
        textStyle: { color: '#fff', fontSize: 12 },
        formatter: (p: any) => {
          const d = p.data
          return `<strong>${escapeHtml(d.name)}</strong> (${escapeHtml(d.category)})<br/>销量：${escapeHtml(d.value[0])} 份<br/>毛利率：${escapeHtml(d.value[1])}%<br/>营收：¥${escapeHtml(d.revenue)}`
        }
      },
      dataZoom: isDense
        ? [
            { type: 'inside', xAxisIndex: 0, filterMode: 'none' },
            { type: 'inside', yAxisIndex: 0, filterMode: 'none' }
          ]
        : [],
      grid: { left: 48, right: 28, top: 28, bottom: 38 },
      xAxis: {
        type: 'value',
        name: '销量 (份)',
        nameLocation: 'middle',
        nameGap: 24,
        nameTextStyle: { color: '#94A3B8', fontSize: 12 },
        axisLine: { lineStyle: { color: '#EEF0F5' } },
        axisLabel: { color: '#94A3B8', fontSize: 11 },
        splitLine: { lineStyle: { color: '#F4F6FA' } }
      },
      yAxis: {
        type: 'value',
        name: '毛利率 (%)',
        nameTextStyle: { color: '#94A3B8', fontSize: 12 },
        axisLine: { show: false },
        axisLabel: { color: '#94A3B8', fontSize: 11 },
        splitLine: { lineStyle: { color: '#F4F6FA' } }
      },
      series: [
        {
          type: 'scatter',
          symbolSize: (val: any) => {
            const base = isDense ? Math.sqrt(val[0]) * 1.35 : Math.sqrt(val[0]) * 1.85
            return Math.max(isDense ? 10 : 14, Math.min(isDense ? 24 : 34, base))
          },
          labelLayout: { hideOverlap: true },
          label: {
            show: true,
            position: 'top',
            formatter: (p: any) => {
              if (isDense && !highlightNames.has(p.data.name)) return ''
              return trimLabel(p.data.name)
            },
            fontSize: 11,
            color: '#334155',
            distance: 6
          },
          emphasis: {
            focus: 'self',
            scale: 1.3,
            label: {
              show: true,
              formatter: (p: any) => p.data.name,
              fontWeight: 700,
              color: '#0B1020'
            }
          },
          markLine: {
            silent: true,
            symbol: 'none',
            lineStyle: { color: '#EF4444', type: 'dashed', width: 1.5 },
            label: {
              formatter: `${marginThreshold.value}% 低毛利红线`,
              color: '#DC2626',
              fontSize: 11,
              position: 'insideEndTop'
            },
            data: [{ yAxis: marginThreshold.value }]
          },
          data: matrix.map((m: any) => {
            const margin = Number(m.grossMarginPct)
            const qty = Number(m.totalQuantity)
            const color = margin < marginThreshold.value ? '#EF4444' : qty < 50 ? '#F59E0B' : '#2563EB'
            return {
              name: m.productName,
              category: m.category,
              revenue: m.revenue,
              value: [qty, margin],
              itemStyle: {
                color,
                opacity: isDense ? 0.8 : 0.92,
                borderColor: '#FFFFFF',
                borderWidth: 1.5,
                shadowBlur: 8,
                shadowColor: 'rgba(37, 99, 235, 0.16)'
              }
            }
          })
        }
      ]
    })
    charts.push(c)
  }
}

const loadOverview = async (forceRefresh = false) => {
  loading.value = true
  try {
    overview.value = await api.getDashboardOverview(days.value, forceRefresh)
    await nextTick()
    renderCharts()
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    loading.value = false
  }
}

const loadAlerts = async (forceRescan = false, throwOnError = false) => {
  try {
    const list = (await api.getAlerts(marginThreshold.value, forceRescan)) as any[]
    alerts.value = Array.isArray(list) ? list : []
    setAlertCount(alerts.value.filter((a) => a.status === 0).length)
  } catch (err) {
    if (throwOnError) {
      throw err
    }
    // 忽略初始化错误
  }
}

const handleManualRescan = async () => {
  rescanningAlerts.value = true
  try {
    await loadAlerts(true, true)
    ElMessage.success('已重新扫描经营异常并刷新 AI 诊断建议')
  } catch (err: any) {
    ElMessage.error(err?.message || '重新扫描经营异常失败')
  } finally {
    rescanningAlerts.value = false
  }
}

const handleThresholdChange = async () => {
  renderCharts()
  await loadAlerts(true)
  ElMessage.success(`已按 ${marginThreshold.value}% 毛利红线重新扫描经营异常`)
}

const openProductDrawer = async () => {
  productDrawerVisible.value = true
  try {
    productList.value = (await api.getProducts()) as any[]
  } catch (err: any) {
    ElMessage.error(err.message)
  }
}

const handleSaveProduct = async (row: any) => {
  try {
    await api.saveProduct(row)
    ElMessage.success(`已更新「${row.productName}」售价与成本`)
    await loadOverview(true)
    await loadAlerts(true)
  } catch (err: any) {
    ElMessage.error(err.message)
  }
}

const clearAndQuery = async () => {
  await api.clearDashboardCache()
  await loadOverview(true)
  ElMessage.success('已清空缓存并执行直查数据库测速')
}

const handleExportReport = async () => {
  exportingReport.value = true
  try {
    const blob = await api.exportDiagnosisReport(days.value, marginThreshold.value)
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    const storeTag = currentStore.value?.storeName || '门店'
    a.href = url
    a.download = `智店副驾_${storeTag}_经营诊断报告_${days.value}天.md`
    a.click()
    URL.revokeObjectURL(url)
    ElMessage.success('诊断周报已导出下载')
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    exportingReport.value = false
  }
}

const handleResolve = async (id: number) => {
  await api.resolveAlert(id)
  const target = alerts.value.find((a) => a.id === id)
  if (target) {
    target.status = 1
    setAlertCount(alerts.value.filter((a) => a.status === 0).length)
  }
  ElMessage.success('告警已标记为已处理')
  loadAlerts()
}

// 同步来自顶部通知中心的告警变更（如在铃铛弹窗点击“已处理”或“重新扫描”）
watch(
  () => authState.alertSyncVersion,
  () => {
    loadAlerts(false)
  }
)

const handleResize = () => charts.forEach((c) => c.resize())

onMounted(() => {
  loadOverview(false)
  loadAlerts()
  window.addEventListener('resize', handleResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  charts.forEach((c) => c.dispose())
})
</script>

<style scoped>
.dashboard-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

/* 顶部标题与操作行 */
.page-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 16px;
}

.head-left {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}

.page-title {
  font-size: 26px;
  font-weight: 800;
  color: var(--ink-primary);
  letter-spacing: -0.025em;
}

.date-pill {
  font-size: 12px;
  color: var(--ink-muted);
  background: var(--bg-subtle);
  padding: 5px 10px;
  border-radius: 8px;
}

.speed-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 11px;
  border-radius: 999px;
  border: 1px solid var(--border-hairline);
  background: var(--glass-bg-strong);
  color: var(--ink-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition: border-color 0.18s ease, background-color 0.18s ease;
}

.speed-pill:hover {
  background: var(--bg-subtle);
  border-color: var(--border-subtle);
}

.speed-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--brand-blue);
}

.speed-pill.is-hit .speed-dot {
  background: #16a34a;
}

.head-right {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}

.control-group {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
}

.control-label {
  color: var(--ink-muted);
}

.control-unit {
  color: var(--ink-secondary);
  font-size: 12px;
}

.compact-select {
  width: 102px;
}

/* 三联核心可视化区 */
.hero-trio {
  display: grid;
  grid-template-columns: 1fr 1.08fr 1.15fr;
  gap: 18px;
}

.trio-col {
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.hero-kpi {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 4px;
}

.hero-kpi-main {
  font-size: 28px;
  font-weight: 800;
  color: var(--ink-primary);
  letter-spacing: -0.03em;
}

.hero-kpi-sub {
  font-size: 12px;
  color: var(--ink-muted);
  margin-bottom: 10px;
}

.trio-chart {
  height: 170px;
  width: 100%;
}

.trio-chart.tall {
  height: 222px;
}

/* 图例 */
.mini-legend {
  display: inline-flex;
  align-items: center;
  gap: 12px;
  font-size: 12px;
  color: var(--ink-secondary);
}

.lg-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.lg-dash {
  width: 12px;
  height: 0;
  border-top: 1.5px dashed #0b0d12;
  display: inline-block;
}

.lg-sq {
  width: 8px;
  height: 8px;
  border-radius: 2px;
  display: inline-block;
}

.lg-sq.blue { background: #2563eb; }
.lg-sq.purple { background: #b4a2fd; }

.lg-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  display: inline-block;
}

.lg-dot.blue { background: #2563eb; }
.lg-dot.amber { background: #f59e0b; }
.lg-dot.red { background: #ef4444; }

/* 右列热力/渠道切换与热力矩阵 */
.title-tabs {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  background: var(--bg-subtle);
  padding: 3px;
  border-radius: 9px;
}

.tab-pill {
  border: none;
  background: transparent;
  padding: 4px 10px;
  border-radius: 7px;
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-secondary);
  cursor: pointer;
  transition: background-color 0.16s ease, color 0.16s ease;
}

.tab-pill.active {
  background: var(--glass-bg-strong);
  color: var(--ink-primary);
  box-shadow: 0 2px 8px rgba(31, 52, 120, 0.1), inset 0 1px 0 #ffffff;
}

.heat-legend {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  color: var(--ink-muted);
}

.hl-box {
  width: 9px;
  height: 9px;
  border-radius: 2px;
  display: inline-block;
}

.hl-box.l1 { background: #f1effd; }
.hl-box.l2 { background: #ddd6fe; }
.hl-box.l3 { background: #c4b5fd; }
.hl-box.l4 { background: #9b87f5; }

.heatmap-wrap {
  flex: 1;
  display: flex;
  align-items: center;
}

.heatmap-grid {
  width: 100%;
  display: grid;
  grid-template-columns: 54px repeat(6, minmax(0, 1fr));
  gap: 6px;
  align-items: center;
}

.hm-row {
  display: contents;
}

.hm-row-label {
  font-size: 12px;
  color: var(--ink-secondary);
  font-weight: 500;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.hm-cell {
  height: 36px;
  border-radius: 6px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 11px;
  font-weight: 600;
  color: transparent;
  border: 1.5px solid transparent;
  cursor: pointer;
  transition: border-color 0.16s ease, color 0.16s ease, background-color 0.16s ease;
}

.hm-cell.lv1 { background: rgba(245, 243, 255, 0.75); }
.hm-cell.lv2 { background: rgba(235, 229, 255, 0.85); color: #7c3aed; }
.hm-cell.lv3 { background: #ddd6fe; color: #5b21b6; }
.hm-cell.lv4 { background: #c4b5fd; color: #4c1d95; }
.hm-cell.lv5 { background: #a78bfa; color: #ffffff; }

.hm-cell:hover {
  border-color: var(--ink-primary);
  background: var(--glass-bg-strong);
  color: var(--ink-primary);
}

.hm-col-label {
  text-align: center;
  font-size: 11px;
  color: var(--ink-muted);
  padding-top: 2px;
}

/* 四象限矩阵 */
.matrix-section {
  padding: 22px 24px 16px;
}

.matrix-chart {
  height: 270px;
  width: 100%;
}

/* 底部双栏 */
.bottom-split {
  display: grid;
  grid-template-columns: 1.9fr 1fr;
  gap: 18px;
  align-items: stretch;
}

.alerts-panel,
.spotlight-panel {
  display: flex;
  flex-direction: column;
}

.alerts-heading {
  display: flex;
  align-items: baseline;
  gap: 10px;
}

.alerts-actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.tx-list {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
}

.tx-rows-scroll {
  max-height: 350px;
  overflow-y: auto;
  padding-right: 6px;
}

.tx-rows-scroll::-webkit-scrollbar {
  width: 5px;
}

.tx-rows-scroll::-webkit-scrollbar-thumb {
  background: rgba(148, 163, 184, 0.35);
  border-radius: 999px;
}

.tx-rows-scroll::-webkit-scrollbar-thumb:hover {
  background: rgba(100, 116, 139, 0.55);
}

.tx-head {
  display: grid;
  grid-template-columns: 2.3fr 0.85fr 0.9fr 0.85fr;
  gap: 12px;
  padding: 0 8px 12px;
  border-bottom: 1px solid var(--border-hairline);
  font-size: 12px;
  color: var(--ink-muted);
  font-weight: 500;
}

.text-right {
  text-align: right;
}

.tx-row {
  display: grid;
  grid-template-columns: 2.3fr 0.85fr 0.9fr 0.85fr;
  gap: 12px;
  align-items: center;
  padding: 16px 8px;
  border-bottom: 1px solid var(--border-hairline);
  transition: background-color 0.16s ease;
}

.tx-row:hover {
  background: rgba(255, 255, 255, 0.55);
  border-radius: 12px;
}

.tx-row.is-resolved {
  opacity: 0.62;
}

.tx-main {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  min-width: 0;
}

.tx-info {
  min-width: 0;
}

.tx-title-line {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 2px;
}

.tx-name {
  font-size: 14px;
  font-weight: 700;
  color: var(--ink-primary);
}

.tx-date {
  font-size: 11px;
  color: var(--ink-muted);
}

.tx-desc {
  font-size: 12px;
  color: var(--ink-secondary);
  line-height: 1.5;
}

.tx-suggest {
  margin-top: 4px;
  font-size: 12px;
  color: var(--brand-blue);
  line-height: 1.45;
}

.tx-status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 500;
  color: var(--ink-primary);
}

.st-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
}

.st-dot.high { background: #ef4444; }
.st-dot.medium { background: #f59e0b; }
.st-dot.low { background: #8b5cf6; }
.st-dot.done { background: #16a34a; }

.tx-type {
  font-size: 13px;
  color: var(--ink-secondary);
}

.tx-action {
  text-align: right;
}

.btn-xs {
  height: 30px;
  padding: 0 11px;
  font-size: 12px;
}

.empty-state {
  padding: 40px 16px;
  text-align: center;
  color: var(--ink-muted);
  font-size: 13px;
  background: var(--bg-subtle);
  border-radius: var(--radius-md);
}

/* 右下角 AI 视觉聚焦卡 */
.spotlight-card {
  background: linear-gradient(145deg, rgba(219, 234, 254, 0.75), rgba(237, 233, 254, 0.7));
  border-radius: var(--radius-xl);
  padding: 24px 22px 20px;
  display: flex;
  flex-direction: column;
  gap: 16px;
  cursor: pointer;
  border: 1px solid rgba(255, 255, 255, 0.8);
  transition: border-color 0.2s ease, background 0.2s ease, box-shadow 0.2s ease;
}

.spotlight-card:hover {
  background: linear-gradient(145deg, rgba(219, 234, 254, 0.95), rgba(237, 233, 254, 0.9));
  border-color: rgba(255, 255, 255, 0.95);
  box-shadow: var(--shadow-hover);
}

.cube-stage {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 12px 0 4px;
}

.spotlight-kicker {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-secondary);
}

.spotlight-headline {
  font-size: 19px;
  font-weight: 800;
  color: var(--ink-primary);
  margin-top: 2px;
  letter-spacing: -0.02em;
}

.accent-blue {
  color: var(--brand-blue);
}

.spotlight-copy {
  margin-top: 8px;
  font-size: 12.5px;
  line-height: 1.65;
  color: var(--ink-secondary);
}

.spotlight-footer {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  padding-top: 12px;
  border-top: 1px solid rgba(15, 23, 42, 0.06);
}

.spotlight-metric strong {
  font-size: 20px;
  font-weight: 800;
  color: var(--ink-primary);
  margin-right: 4px;
}

.spotlight-metric span {
  font-size: 12px;
  color: var(--ink-muted);
}

.spotlight-arrow {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-primary);
}

.drawer-tip {
  margin-bottom: 14px;
  font-size: 13px;
  color: var(--ink-secondary);
  line-height: 1.6;
}

@media (max-width: 1180px) {
  .hero-trio {
    grid-template-columns: 1fr;
  }

  .bottom-split {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 720px) {
  .tx-head {
    display: none;
  }

  .tx-row {
    grid-template-columns: 1fr;
    gap: 8px;
  }

  .tx-action {
    text-align: left;
  }
}
</style>
