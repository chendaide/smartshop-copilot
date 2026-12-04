<template>
  <div class="restock-page" v-loading="loading">
    <!-- 页面主标题与参数控制栏 -->
    <div class="page-head">
      <div>
        <h1 class="page-title">智能备货</h1>
        <p class="page-sub">结合近 30 天销量、天气与周末规律算出明日备货量，并用近 7 天真实销量检验准度</p>
      </div>
      <div class="head-actions">
        <button type="button" class="btn-ghost" :disabled="!items.length" @click="exportCsv">
          导出采购 CSV
        </button>
        <button type="button" class="btn-ink" :disabled="loading" @click="generatePlan">
          一键生成智能备货单
        </button>
      </div>
    </div>

    <!-- 多因子参数配置条 -->
    <section class="factor-bar">
      <div class="factor-item">
        <span class="factor-label">目标日期</span>
        <el-date-picker v-model="planDate" type="date" value-format="YYYY-MM-DD" style="width: 146px" />
      </div>
      <div class="factor-item">
        <span class="factor-label">明日天气</span>
        <div class="weather-pills">
          <button
            v-for="w in weatherOptions"
            :key="w.value"
            type="button"
            class="w-pill"
            :class="{ active: weatherFactor === w.value }"
            @click="weatherFactor = w.value"
          >
            {{ w.label }}
          </button>
        </div>
      </div>
      <div class="factor-item">
        <span class="factor-label">客流日类型</span>
        <el-switch v-model="isHoliday" active-text="周末 / 节假日" inactive-text="常规工作日" />
      </div>
    </section>

    <!-- 口径与天气样本透明说明条（商家易懂版） -->
    <section v-if="summary" class="policy-banner">
      <span
        class="pill-badge"
        :class="summary.weatherSampleMode === 'DATA_DRIVEN' ? 'pill-green' : 'pill-amber'"
      >
        {{ summary.weatherSampleMode === 'DATA_DRIVEN' ? '已学习本店历史天气规律' : '按通用天气经验微调' }}
      </span>
      <span class="policy-text">
        {{ friendlyWeatherNote }} · 已纳入近 {{ summary.historyBusinessDays ?? 0 }} 个营业日（含当日卖 0 份的天数，避免虚高备货）
      </span>
    </section>

    <!-- 4 列商家易懂 KPI 卡片（专业口径保留在悬浮问号提示中） -->
    <section class="kpi-grid" v-if="summary">
      <div class="kpi-box">
        <div class="kpi-label">明日建议备货总量</div>
        <div class="kpi-val num-tabular">{{ summary.totalRecommendedQty }} <small>份</small></div>
        <div class="kpi-foot num-tabular">
          老经验需备 {{ summary.totalBaselineQty }} 份{{ qtyDiffSummary }}
        </div>
      </div>

      <div class="kpi-box">
        <div class="kpi-label">预计明日进货成本</div>
        <div class="kpi-val num-tabular">¥ {{ summary.totalEstimatedCost }}</div>
        <div class="kpi-foot num-tabular">
          老经验约需 ¥ {{ summary.totalBaselineCost ?? summary.totalEstimatedCost }}{{ costDiffSummary }}
        </div>
      </div>

      <div class="kpi-box">
        <div class="kpi-label-row">
          <span class="kpi-label">单品日均预测偏差</span>
          <el-tooltip
            effect="dark"
            placement="top"
            :content="accuracyTooltip"
          >
            <span class="help-dot" tabindex="0">?</span>
          </el-tooltip>
        </div>
        <div v-if="backtest?.available" class="kpi-val num-tabular" :class="accuracyImproved ? 'text-green' : 'text-blue'">
          ±{{ backtest.aiMae }} <small>份/天</small>
        </div>
        <div v-else class="kpi-val num-tabular muted-val">样本不足</div>
        <div class="kpi-foot num-tabular">
          <template v-if="backtest?.available">
            老经验偏差 ±{{ backtest.baselineMae }} 份 · 近 {{ backtest.originDays }} 天总误差率 {{ backtest.aiWmapePct }}%（老经验 {{ backtest.baselineWmapePct }}%）
          </template>
          <template v-else>
            需至少 8 个营业日流水以检验预测准度
          </template>
        </div>
      </div>

      <div class="kpi-box">
        <div class="kpi-label-row">
          <span class="kpi-label">模拟多备浪费率</span>
          <el-tooltip
            effect="dark"
            placement="top"
            content="按过去 7 个营业日真实销量反推：多备出的原料成本占总进货成本的比例（越低越省料）；现货满足率为不缺货比例。不含实际库房盘点损耗，仅供参考。"
          >
            <span class="help-dot" tabindex="0">?</span>
          </el-tooltip>
        </div>
        <div v-if="backtest?.available" class="kpi-val num-tabular" :class="Number(backtest.simOverstockReductionPct) > 0 ? 'text-green' : 'text-blue'">
          {{ backtest.aiSimOverstockRatePct }}%
        </div>
        <div v-else class="kpi-val num-tabular muted-val">—</div>
        <div class="kpi-foot num-tabular">
          <template v-if="backtest?.available">
            老经验 {{ backtest.baselineSimOverstockRatePct }}% · 现货满足率 {{ backtest.aiSimFillRatePct }}% · 日均少浪费 ¥{{ backtest.simDailySavingYuan }}
          </template>
          <template v-else>
            按历史实际销量反推备货浪费与现货满足率
          </template>
        </div>
      </div>
    </section>

    <!-- 近 7 天预测准度检验折线图 -->
    <section class="surface-card" v-if="backtest">
      <div class="block-header backtest-header">
        <div class="header-copy">
          <div class="block-title">近 {{ backtest.originDays || 7 }} 天预测准度检验（真实卖出 vs AI 预测）</div>
          <div class="block-subtitle">
            {{ backtest.available
              ? `检验日期 ${backtest.startDate} 至 ${backtest.endDate}（每天只用当天之前的历史销量盲测，不偷看未来数据）`
              : backtest.reason }}
          </div>
        </div>
        <div v-if="backtest.available" class="mini-legend">
          <span class="lg-item"><i class="lg-dot dark"></i>真实卖出</span>
          <span class="lg-item"><i class="lg-dot blue"></i>AI 预测</span>
          <span class="lg-item"><i class="lg-dot purple"></i>老经验预测</span>
        </div>
      </div>

      <template v-if="backtest.available">
        <div ref="backtestChartRef" class="chart-box backtest-chart"></div>
        <div class="sim-disclaimer">
          <strong>检验口径说明：</strong>采用逐日无泄漏滚动回测（Rolling-Origin Backtest），以实际成交销量近似真实需求（不含库房实盘与未记录缺货），综合误差 WMAPE 为 {{ backtest.aiWmapePct }}%（单品日销量越低，百分比误差天然越敏感，建议同时关注单品日均偏差 ±{{ backtest.aiMae }} 份）。
        </div>
      </template>
    </section>

    <!-- 双色圆角分组柱状对比图（支持 Top 15 聚焦与全部滑动浏览，避免长菜名挤成一团） -->
    <section class="surface-card" v-if="items.length">
      <div class="block-header bar-header">
        <div class="header-copy">
          <div class="block-title">各菜品明日备货对比（老经验 vs AI 建议）</div>
          <div class="block-subtitle">
            浅紫柱为老经验量（月日均 × 1.15），蓝柱为 AI 建议量；悬停柱子可查看完整菜名、规格编码与进货成本
          </div>
        </div>
        <div class="bar-controls">
          <div v-if="items.length > 15" class="chart-mode-pills">
            <button
              v-for="m in barModeOptions"
              :key="m.value"
              type="button"
              class="cm-pill"
              :class="{ active: barChartMode === m.value }"
              @click="switchBarChartMode(m.value)"
            >
              {{ m.label }}
            </button>
          </div>
          <div class="mini-legend">
            <span class="lg-item"><i class="lg-sq purple"></i>老经验</span>
            <span class="lg-item"><i class="lg-sq blue"></i>AI 建议</span>
          </div>
        </div>
      </div>
      <div ref="barChartRef" class="chart-box bar-chart-box"></div>
    </section>

    <!-- AI 明日采购执行简报（单次华为云 MaaS 生成，所有数量仍由统计模型精确锁死） -->
    <section v-if="aiBrief?.points?.length" class="surface-card brief-card">
      <div class="block-header brief-header">
        <div class="header-copy">
          <div class="block-title">AI 明日采购执行简报</div>
          <div class="block-subtitle">
            基于上方统计模型算定的精准备货单提炼 3 条明日执行重点
            <template v-if="aiBrief.enhancedSkuCount > 0">
              · 已为变动最大的 {{ aiBrief.enhancedSkuCount }} 款重点商品生成定制采购备注
            </template>
          </div>
        </div>
        <span
          class="pill-badge"
          :class="aiBrief.engineMode === 'REAL_MAAS' ? 'pill-green' : 'pill-lavender'"
        >
          {{ aiBrief.engineMode === 'REAL_MAAS' ? '华为云 MaaS 生成' : '智能统计简报' }}
        </span>
      </div>
      <div class="brief-list">
        <div v-for="(pt, idx) in aiBrief.points" :key="idx" class="brief-item">
          <span class="brief-tag">{{ pt.tag || `要点 ${idx + 1}` }}</span>
          <span class="brief-text">{{ pt.text }}</span>
        </div>
      </div>
    </section>

    <!-- 明细采购清单 -->
    <section class="surface-card">
      <div class="block-header table-header">
        <div class="header-copy">
          <div class="block-title">明日智能采购明细清单</div>
          <span class="block-subtitle num-tabular">
            {{ tableKeyword.trim() ? `命中 ${filteredItems.length} / 共 ${items.length} 个菜品` : `共 ${items.length} 个在售菜品` }}
          </span>
        </div>
        <div class="table-search">
          <el-input
            v-model="tableKeyword"
            size="small"
            clearable
            placeholder="搜索菜品名、SKU 或品类..."
            style="width: 220px"
          />
        </div>
      </div>
      <el-table :data="pagedItems" style="width: 100%">
        <el-table-column prop="skuCode" label="SKU 编码" width="110" />
        <el-table-column prop="productName" label="商品名称" min-width="150">
          <template #default="{ row }">
            <strong class="sku-name">{{ row.productName }}</strong>
          </template>
        </el-table-column>
        <el-table-column prop="category" label="品类" width="100" />
        <el-table-column prop="avg7Qty" label="近7日均销" width="92" />
        <el-table-column prop="predictedDemand" label="预计销量" width="88" />
        <el-table-column prop="baselineQty" label="老经验量" width="90" />
        <el-table-column label="AI 建议量" width="104">
          <template #default="{ row }">
            <strong class="ai-qty num-tabular">{{ row.recommendedQty }} 份</strong>
          </template>
        </el-table-column>
        <el-table-column label="增减调整" width="98">
          <template #default="{ row }">
            <span
              class="pill-badge num-tabular"
              :class="row.diffQty > 0 ? 'pill-amber' : row.diffQty < 0 ? 'pill-green' : 'pill-lavender'"
            >
              {{ row.diffQty > 0 ? '+' + row.diffQty : row.diffQty }} 份
            </span>
          </template>
        </el-table-column>
        <el-table-column label="进货成本" width="98">
          <template #default="{ row }">
            <span class="num-tabular">¥ {{ row.estimatedCost }}</span>
          </template>
        </el-table-column>
        <el-table-column label="推荐原因" min-width="250">
          <template #default="{ row }">
            <div class="reason-cell">
              <span v-if="row.aiEnhanced" class="ai-mini-badge" title="华为云 MaaS 结合品类与趋势定制">AI</span>
              <span>{{ row.reason }}</span>
            </div>
          </template>
        </el-table-column>
      </el-table>
      <div v-if="filteredItems.length > 10" class="table-pagination">
        <el-pagination
          v-model:current-page="tablePage"
          v-model:page-size="tablePageSize"
          :page-sizes="[10, 20, 50]"
          :total="filteredItems.length"
          size="small"
          background
          layout="sizes, prev, pager, next"
        />
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts'
import { ElMessage } from 'element-plus'
import { api } from '../api'

const tomorrow = new Date(Date.now() + 86400_000)
const planDate = ref(tomorrow.toISOString().slice(0, 10))
const weatherFactor = ref('雨')
const isHoliday = ref(tomorrow.getDay() === 0 || tomorrow.getDay() === 6)

const weatherOptions = [
  { label: '晴天', value: '晴' },
  { label: '阴天', value: '阴' },
  { label: '雨天', value: '雨' },
  { label: '降温', value: '降温' }
]

const loading = ref(false)
const summary = ref<any>(null)
const aiBrief = ref<any>(null)
const backtest = ref<any>(null)
const items = ref<any[]>([])
const tableKeyword = ref('')
const tablePage = ref(1)
const tablePageSize = ref(10)
const barChartMode = ref<'topQty' | 'topSaved' | 'all'>('topQty')
const barChartRef = ref<HTMLElement | null>(null)
const backtestChartRef = ref<HTMLElement | null>(null)
let barChartInst: echarts.ECharts | null = null
let backtestChartInst: echarts.ECharts | null = null

const barModeOptions: Array<{ label: string; value: 'topQty' | 'topSaved' | 'all' }> = [
  { label: '备货最多 Top 15', value: 'topQty' },
  { label: '缩减最多 Top 15', value: 'topSaved' },
  { label: '全部菜品(可拖动)', value: 'all' }
]

const accuracyImproved = computed(() => {
  if (!backtest.value?.available) return false
  return Number(backtest.value.aiMae) <= Number(backtest.value.baselineMae)
})

const friendlyWeatherNote = computed(() => {
  if (!summary.value) return ''
  if (summary.value.weatherSampleMode === 'DATA_DRIVEN') {
    return summary.value.weatherSampleNote || '已结合本店晴/雨/降温等历史客流差异动态调整'
  }
  return '当前账单未记录不同天气变化，暂按通用经验温和微调'
})

const qtyDiffSummary = computed(() => {
  if (!summary.value) return ''
  const diff = Number(summary.value.totalRecommendedQty || 0) - Number(summary.value.totalBaselineQty || 0)
  if (diff < 0) return `（少备 ${Math.abs(diff)} 份）`
  if (diff > 0) return `（增备 ${diff} 份）`
  return '（持平）'
})

const costDiffSummary = computed(() => {
  if (!summary.value) return ''
  const est = Number(summary.value.totalEstimatedCost || 0)
  const base = Number(summary.value.totalBaselineCost ?? est)
  const diff = Number((est - base).toFixed(2))
  if (diff < 0) return `（少压货 ¥${Math.abs(diff).toFixed(2)}）`
  if (diff > 0) return `（多备 ¥${diff.toFixed(2)}）`
  return ''
})

const accuracyTooltip = computed(() => {
  const days = backtest.value?.originDays || 7
  return `拿过去 ${days} 个营业日逐日盲测：单品日均预测偏差（MAE）越小表示每款菜每天猜得越准；总误差率（WMAPE）为累计偏差占总销量比例，当菜品拆得很细、单品每天只卖 1~2 份时百分比天然偏高，建议结合单品偏差份数一起看。`
})

// 明细采购表快速搜索过滤与分页（默认每页 10 条，避免 80+ 菜品拉得过长）
const filteredItems = computed(() => {
  const kw = tableKeyword.value.trim().toLowerCase()
  if (!kw) return items.value
  return items.value.filter(
    (i) =>
      String(i.productName || '').toLowerCase().includes(kw) ||
      String(i.skuCode || '').toLowerCase().includes(kw) ||
      String(i.category || '').toLowerCase().includes(kw)
  )
})

const pagedItems = computed(() => {
  const start = (tablePage.value - 1) * tablePageSize.value
  return filteredItems.value.slice(start, start + tablePageSize.value)
})

watch([tableKeyword, tablePageSize], () => {
  tablePage.value = 1
})

// 同名不同规格商品自动识别（例如披萨大/中/小号），避免图表 X 轴和提示框出现重名混淆
const duplicateNameSet = computed(() => {
  const counts = new Map<string, number>()
  for (const i of items.value) {
    const name = String(i.productName || '')
    counts.set(name, (counts.get(name) || 0) + 1)
  }
  const dups = new Set<string>()
  counts.forEach((cnt, name) => {
    if (cnt > 1) dups.add(name)
  })
  return dups
})

const extractVariantTag = (skuCode: string): string => {
  const code = String(skuCode || '').trim()
  if (!code) return ''
  const sizeMatch = code.match(/(?:^|[_-])(xxl|xl|s|m|l)$/i)
  if (sizeMatch) {
    return `[${sizeMatch[1].toUpperCase()}]`
  }
  return `[${code.slice(-6)}]`
}

const formatBarDisplayName = (item: any, compact = false): string => {
  const rawName = String(item.productName || item.skuCode || '')
  const hasDup = duplicateNameSet.value.has(rawName)
  const variant = hasDup ? ` ${extractVariantTag(item.skuCode)}` : ''
  if (!compact) {
    return `${rawName}${variant}`
  }
  // 英文菜名去掉常见冗余前缀 "The "，让真正关键的口味词展示完整
  let core = rawName.replace(/^The\s+/i, '')
  const maxLen = /[\u4e00-\u9fa5]/.test(core) ? 9 : 16
  if (core.length > maxLen) {
    core = core.slice(0, maxLen - 1).trimEnd() + '…'
  }
  return `${core}${variant}`
}

const barChartItems = computed(() => {
  const list = [...items.value]
  if (list.length <= 15 || barChartMode.value === 'all') {
    return list.sort((a, b) => Math.max(b.recommendedQty, b.baselineQty) - Math.max(a.recommendedQty, a.baselineQty))
  }
  if (barChartMode.value === 'topSaved') {
    return list
      .sort((a, b) => (b.baselineQty - b.recommendedQty) - (a.baselineQty - a.recommendedQty) || b.baselineQty - a.baselineQty)
      .slice(0, 15)
  }
  return list
    .sort((a, b) => Math.max(b.recommendedQty, b.baselineQty) - Math.max(a.recommendedQty, a.baselineQty) || b.recommendedQty - a.recommendedQty)
    .slice(0, 15)
})

const switchBarChartMode = (mode: 'topQty' | 'topSaved' | 'all') => {
  barChartMode.value = mode
  nextTick(() => renderBarChart())
}

const renderBarChart = () => {
  if (barChartInst) {
    barChartInst.dispose()
    barChartInst = null
  }
  const chartItems = barChartItems.value
  if (!barChartRef.value || !chartItems.length) return

  const showZoom = chartItems.length > 16
  const endPct = showZoom ? Math.min(100, Math.round((16 / chartItems.length) * 100)) : 100

  barChartInst = echarts.init(barChartRef.value)
  barChartInst.setOption({
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      backgroundColor: '#0B0D12',
      borderWidth: 0,
      textStyle: { color: '#fff', fontSize: 12 },
      formatter: (params: any[]) => {
        if (!Array.isArray(params) || !params.length) return ''
        const idx = params[0].dataIndex
        const item = chartItems[idx]
        if (!item) return ''
        const diff = Number(item.recommendedQty) - Number(item.baselineQty)
        const diffText = diff < 0 ? `省备 ${Math.abs(diff)} 份` : diff > 0 ? `增备 +${diff} 份` : '与老经验持平'
        return [
          `<div style="font-weight:700;margin-bottom:4px;">${formatBarDisplayName(item, false)}</div>`,
          `<div style="color:#94A3B8;font-size:11px;margin-bottom:6px;">SKU：${item.skuCode} · 品类：${item.category || '-'}</div>`,
          `<div>${params[0]?.marker || ''}老经验备货：<strong>${item.baselineQty}</strong> 份</div>`,
          `<div>${params[1]?.marker || ''}AI 建议备货：<strong>${item.recommendedQty}</strong> 份（${diffText}）</div>`,
          `<div style="margin-top:4px;color:#CBD5E1;">预计进货成本：¥ ${item.estimatedCost}</div>`
        ].join('')
      }
    },
    grid: { left: 54, right: 24, top: 22, bottom: showZoom ? 118 : 94 },
    dataZoom: showZoom
      ? [
          {
            type: 'slider',
            xAxisIndex: 0,
            start: 0,
            end: endPct,
            height: 18,
            bottom: 10,
            borderColor: 'transparent',
            backgroundColor: 'rgba(148,163,184,0.16)',
            fillerColor: 'rgba(37,99,235,0.22)',
            handleStyle: { color: '#2563EB' },
            textStyle: { color: '#64748B', fontSize: 10 }
          },
          { type: 'inside', xAxisIndex: 0 }
        ]
      : [],
    xAxis: {
      type: 'category',
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: {
        interval: 0,
        rotate: 26,
        margin: 10,
        color: '#475569',
        fontSize: 11
      },
      data: chartItems.map((i) => formatBarDisplayName(i, true))
    },
    yAxis: {
      type: 'value',
      name: '份数',
      nameTextStyle: { color: '#94A3B8', fontSize: 11 },
      minInterval: 1,
      axisLabel: { color: '#94A3B8', fontSize: 11 },
      splitLine: { lineStyle: { color: '#F1F5F9', type: 'dashed' } }
    },
    series: [
      {
        name: '老经验备货',
        type: 'bar',
        barMaxWidth: 18,
        barGap: '18%',
        itemStyle: { color: '#DDD6FE', borderRadius: [6, 6, 0, 0] },
        data: chartItems.map((i) => i.baselineQty)
      },
      {
        name: 'AI 建议备货',
        type: 'bar',
        barMaxWidth: 18,
        itemStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: '#2563EB' },
            { offset: 1, color: '#4F46E5' }
          ]),
          borderRadius: [6, 6, 0, 0]
        },
        data: chartItems.map((i) => i.recommendedQty)
      }
    ]
  })
}

const renderCharts = () => {
  if (backtestChartInst) {
    backtestChartInst.dispose()
    backtestChartInst = null
  }

  // 1. 近 7 天预测准度检验折线图
  if (backtestChartRef.value && backtest.value?.available && backtest.value?.dailySeries?.length) {
    const series = backtest.value.dailySeries
    backtestChartInst = echarts.init(backtestChartRef.value)
    backtestChartInst.setOption({
      tooltip: {
        trigger: 'axis',
        backgroundColor: '#0B0D12',
        borderWidth: 0,
        textStyle: { color: '#fff', fontSize: 12 },
        formatter: (params: any[]) => {
          if (!Array.isArray(params) || !params.length) return ''
          const idx = params[0].dataIndex
          const meta = series[idx]
          const tag = `${meta.date}（${meta.isWeekend ? '周末' : '工作日'} · ${meta.weather}）`
          const lines = params.map((p: any) => `${p.marker}${p.seriesName}：<strong>${p.value}</strong> 份`)
          return `${tag}<br/>${lines.join('<br/>')}`
        }
      },
      grid: { left: 46, right: 20, top: 20, bottom: 28 },
      xAxis: {
        type: 'category',
        axisLine: { show: false },
        axisTick: { show: false },
        axisLabel: { color: '#64748B', fontSize: 11 },
        data: series.map((d: any) => `${String(d.date).slice(5)}${d.isWeekend ? '(休)' : ''}`)
      },
      yAxis: {
        type: 'value',
        name: '总销量(份)',
        nameTextStyle: { color: '#94A3B8', fontSize: 11 },
        axisLabel: { color: '#94A3B8', fontSize: 11 },
        splitLine: { lineStyle: { color: '#F1F5F9', type: 'dashed' } }
      },
      series: [
        {
          name: '真实卖出',
          type: 'line',
          smooth: 0.25,
          symbolSize: 7,
          lineStyle: { width: 2.5, color: '#0F172A' },
          itemStyle: { color: '#0F172A' },
          data: series.map((d: any) => Number(d.actualQty))
        },
        {
          name: 'AI 预测',
          type: 'line',
          smooth: 0.25,
          symbolSize: 6,
          lineStyle: { width: 2.2, color: '#2563EB' },
          itemStyle: { color: '#2563EB' },
          data: series.map((d: any) => Number(d.aiPredictedQty))
        },
        {
          name: '老经验预测',
          type: 'line',
          smooth: 0.25,
          symbolSize: 5,
          lineStyle: { width: 1.8, type: 'dashed', color: '#8B5CF6' },
          itemStyle: { color: '#8B5CF6' },
          data: series.map((d: any) => Number(d.baselinePredictedQty))
        }
      ]
    })
  }

  // 2. 明日建议备货分组柱状图
  renderBarChart()
}

const generatePlan = async () => {
  loading.value = true
  try {
    const data: any = await api.generateRestock({
      planDate: planDate.value,
      weatherFactor: weatherFactor.value,
      isHoliday: isHoliday.value
    })
    summary.value = data.summary
    aiBrief.value = data.aiBrief || null
    backtest.value = data.backtest || null
    items.value = data.items || []
    tablePage.value = 1
    await nextTick()
    renderCharts()
    window.dispatchEvent(new CustomEvent('smartshop:refresh-status'))
    ElMessage.success('明日备货建议已生成，并同步完成近 7 天预测准度检验')
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    loading.value = false
  }
}

const exportCsv = () => {
  const header = 'SKU,商品名称,品类,近7日均销,预测需求,传统经验量,AI建议备货量,预估成本(元),预测依据\n'
  const body = items.value
    .map(
      (i) =>
        `${i.skuCode},${i.productName},${i.category},${i.avg7Qty},${i.predictedDemand},${i.baselineQty},${i.recommendedQty},${i.estimatedCost},"${String(i.reason || '').replace(/"/g, '""')}"`
    )
    .join('\n')
  const blob = new Blob(['\uFEFF' + header + body], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `智店副驾_备货单_${planDate.value}.csv`
  a.click()
  URL.revokeObjectURL(url)
}

const handleResize = () => {
  barChartInst?.resize()
  backtestChartInst?.resize()
}

onMounted(() => {
  generatePlan()
  window.addEventListener('resize', handleResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  if (barChartInst) barChartInst.dispose()
  if (backtestChartInst) backtestChartInst.dispose()
})
</script>

<style scoped>
.restock-page {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 16px;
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

.head-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.factor-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 24px;
  padding: 16px 22px;
  border-radius: var(--radius-lg);
  background: var(--glass-bg);
  backdrop-filter: var(--glass-blur);
  -webkit-backdrop-filter: var(--glass-blur);
  border: 1px solid var(--glass-border);
  box-shadow: var(--glass-shadow);
}

.factor-item {
  display: flex;
  align-items: center;
  gap: 10px;
}

.factor-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-secondary);
}

.weather-pills {
  display: inline-flex;
  gap: 4px;
  background: var(--glass-bg-strong);
  padding: 3px;
  border-radius: 10px;
  border: 1px solid var(--border-hairline);
}

.w-pill {
  border: none;
  background: transparent;
  padding: 5px 12px;
  border-radius: 7px;
  font-size: 12.5px;
  font-weight: 500;
  color: var(--ink-secondary);
  cursor: pointer;
  transition: background-color 0.16s ease, color 0.16s ease;
}

.w-pill.active {
  background: var(--brand-lavender-soft);
  color: var(--ink-primary);
  font-weight: 700;
}

.policy-banner {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  padding: 11px 16px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.56);
  border: 1px solid var(--glass-border);
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.policy-text {
  line-height: 1.5;
}

.kpi-box {
  background: var(--glass-bg);
  backdrop-filter: var(--glass-blur);
  -webkit-backdrop-filter: var(--glass-blur);
  border: 1px solid var(--glass-border);
  box-shadow: var(--glass-shadow);
  border-radius: var(--radius-lg);
  padding: 20px 22px;
}

.kpi-label-row {
  display: flex;
  align-items: center;
  gap: 6px;
}

.kpi-label {
  font-size: 12.5px;
  color: var(--ink-muted);
  font-weight: 500;
}

.help-dot {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 15px;
  height: 15px;
  border-radius: 50%;
  background: rgba(148, 163, 184, 0.22);
  color: var(--ink-secondary);
  font-size: 10.5px;
  font-weight: 700;
  cursor: help;
  flex-shrink: 0;
  transition: background-color 0.15s ease, color 0.15s ease;
}

.help-dot:hover {
  background: var(--brand-blue);
  color: #ffffff;
}

.kpi-val {
  font-size: 26px;
  font-weight: 800;
  color: var(--ink-primary);
  margin: 8px 0 6px;
  letter-spacing: -0.02em;
}

.kpi-val.muted-val {
  font-size: 20px;
  color: var(--ink-muted);
}

.kpi-val small {
  font-size: 13px;
  font-weight: 500;
  color: var(--ink-muted);
}

.text-green { color: var(--semantic-green-text); }
.text-blue { color: var(--brand-blue); }

.kpi-foot {
  font-size: 12px;
  color: var(--ink-muted);
  line-height: 1.45;
}

.backtest-header,
.bar-header,
.table-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px 16px;
}

.header-copy {
  min-width: 0;
  flex: 1 1 320px;
}

.bar-controls {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  flex-shrink: 0;
}

.chart-mode-pills {
  display: inline-flex;
  gap: 4px;
  padding: 3px;
  border-radius: 10px;
  background: rgba(241, 245, 249, 0.85);
  border: 1px solid var(--border-hairline);
}

.cm-pill {
  border: none;
  background: transparent;
  padding: 4px 10px;
  border-radius: 7px;
  font-size: 11.5px;
  font-weight: 500;
  color: var(--ink-secondary);
  cursor: pointer;
  white-space: nowrap;
  transition: background-color 0.15s ease, color 0.15s ease;
}

.cm-pill.active {
  background: #ffffff;
  color: var(--ink-primary);
  font-weight: 700;
  box-shadow: 0 1px 3px rgba(15, 23, 42, 0.08);
}

.mini-legend {
  display: inline-flex;
  align-items: center;
  gap: 14px;
  font-size: 12px;
  color: var(--ink-secondary);
  flex-shrink: 0;
  white-space: nowrap;
}

.lg-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}

.lg-sq {
  width: 9px;
  height: 9px;
  border-radius: 2px;
  display: inline-block;
  flex-shrink: 0;
}

.lg-sq.purple { background: #ddd6fe; }
.lg-sq.blue { background: #2563eb; }

.lg-dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  display: inline-block;
  flex-shrink: 0;
}

.lg-dot.dark { background: #0f172a; }
.lg-dot.blue { background: #2563eb; }
.lg-dot.purple { background: #8b5cf6; }

.chart-box {
  height: 280px;
  width: 100%;
}

.bar-chart-box {
  height: 340px;
}

.backtest-chart {
  height: 230px;
}

.table-search {
  flex-shrink: 0;
}

.sim-disclaimer {
  margin-top: 10px;
  padding: 10px 14px;
  border-radius: 10px;
  background: rgba(248, 250, 252, 0.78);
  border: 1px solid var(--border-hairline);
  font-size: 12px;
  color: var(--ink-muted);
  line-height: 1.55;
}

.sku-name {
  color: var(--ink-primary);
  font-weight: 600;
}

.ai-qty {
  color: var(--brand-blue);
  font-size: 14px;
}

.brief-card {
  background: linear-gradient(135deg, rgba(239, 246, 255, 0.78), rgba(245, 243, 255, 0.72));
}

.brief-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px 14px;
}

.brief-list {
  display: flex;
  flex-direction: column;
  gap: 9px;
  margin-top: 6px;
}

.brief-item {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  font-size: 13px;
  color: var(--ink-primary);
  line-height: 1.65;
}

.brief-tag {
  flex-shrink: 0;
  margin-top: 2px;
  padding: 1px 9px;
  border-radius: 999px;
  background: rgba(37, 99, 235, 0.12);
  color: var(--brand-blue);
  font-size: 11.5px;
  font-weight: 700;
}

.brief-text {
  flex: 1;
  min-width: 0;
}

.reason-cell {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  line-height: 1.55;
}

.ai-mini-badge {
  flex-shrink: 0;
  margin-top: 2px;
  padding: 0 6px;
  border-radius: 6px;
  background: linear-gradient(135deg, #2563eb, #7c3aed);
  color: #ffffff;
  font-size: 10px;
  font-weight: 700;
  line-height: 1.6;
}

.table-pagination {
  margin-top: 14px;
  display: flex;
  justify-content: flex-end;
}
</style>
