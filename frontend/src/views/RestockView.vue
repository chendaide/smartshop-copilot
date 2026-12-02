<template>
  <div class="restock-page" v-loading="loading">
    <!-- 页面主标题与参数控制栏 -->
    <div class="page-head">
      <div>
        <h1 class="page-title">智能备货</h1>
        <p class="page-sub">基于含零销量营业日口径、近 7/30 日趋势与周期因子生成明日备货单，并附多起点历史销量滚动回测</p>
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

    <!-- 口径与天气样本质量透明说明条 -->
    <section v-if="summary" class="policy-banner">
      <span
        class="pill-badge"
        :class="summary.weatherSampleMode === 'DATA_DRIVEN' ? 'pill-green' : 'pill-amber'"
      >
        {{ summary.weatherSampleMode === 'DATA_DRIVEN' ? '历史多天气弹性驱动' : '天气样本单一 · 保守先验' }}
      </span>
      <span class="policy-text">
        {{ summary.weatherSampleNote }} · 统计口径：近 {{ summary.historyBusinessDays ?? 0 }} 个营业日（{{ summary.zeroSalesDayPolicy }}）
      </span>
    </section>

    <!-- 4 列严谨量化 KPI（零人造保底，清晰标注回测与模拟口径） -->
    <section class="kpi-grid" v-if="summary">
      <div class="kpi-box">
        <div class="kpi-label">AI 建议备货总量</div>
        <div class="kpi-val num-tabular">{{ summary.totalRecommendedQty }} <small>份</small></div>
        <div class="kpi-foot num-tabular">传统固定经验：{{ summary.totalBaselineQty }} 份</div>
      </div>

      <div class="kpi-box">
        <div class="kpi-label">预计明日原料成本</div>
        <div class="kpi-val num-tabular">¥ {{ summary.totalEstimatedCost }}</div>
        <div class="kpi-foot num-tabular">传统经验成本：¥ {{ summary.totalBaselineCost ?? summary.totalEstimatedCost }}</div>
      </div>

      <div class="kpi-box">
        <div class="kpi-label">滚动回测销量误差 (WMAPE)</div>
        <div v-if="backtest?.available" class="kpi-val num-tabular" :class="wmapeImproved ? 'text-green' : 'text-blue'">
          {{ backtest.aiWmapePct }}%
        </div>
        <div v-else class="kpi-val num-tabular muted-val">样本不足</div>
        <div class="kpi-foot num-tabular">
          <template v-if="backtest?.available">
            基线 {{ backtest.baselineWmapePct }}% · MAE {{ backtest.aiMae }} vs {{ backtest.baselineMae }}（{{ backtest.originDays }} 起点）
          </template>
          <template v-else>
            需至少 8 个营业日流水以运行多起点回测
          </template>
        </div>
      </div>

      <div class="kpi-box">
        <div class="kpi-label">历史成交口径模拟冗余对比</div>
        <div v-if="backtest?.available" class="kpi-val num-tabular" :class="Number(backtest.simOverstockReductionPct) > 0 ? 'text-green' : 'text-blue'">
          {{ backtest.aiSimOverstockRatePct }}%
        </div>
        <div v-else class="kpi-val num-tabular muted-val">—</div>
        <div class="kpi-foot num-tabular">
          <template v-if="backtest?.available">
            基线模拟过量 {{ backtest.baselineSimOverstockRatePct }}% · 模拟满足率 {{ backtest.aiSimFillRatePct }}% · 日均差额 ¥{{ backtest.simDailySavingYuan }}
          </template>
          <template v-else>
            以成交销量近似需求（非真实库存盘点报损）
          </template>
        </div>
      </div>
    </section>

    <!-- 多起点滚动回测验证区：真实成交销量 vs 传统基线 vs AI 预测 -->
    <section class="surface-card" v-if="backtest">
      <div class="block-header">
        <div>
          <div class="block-title">多起点历史销量滚动回测验证（Rolling-Origin Backtest）</div>
          <div class="block-subtitle">
            {{ backtest.available
              ? `回测窗口 ${backtest.startDate} 至 ${backtest.endDate}（共 ${backtest.originDays} 个独立预测起点，仅用预测日之前历史数据，零未来数据泄漏）`
              : backtest.reason }}
          </div>
        </div>
        <div v-if="backtest.available" class="mini-legend">
          <span class="lg-item"><i class="lg-dot dark"></i>实际成交销量</span>
          <span class="lg-item"><i class="lg-dot blue"></i>AI 多因子预测</span>
          <span class="lg-item"><i class="lg-dot purple"></i>传统基线预测</span>
        </div>
      </div>

      <template v-if="backtest.available">
        <div ref="backtestChartRef" class="chart-box backtest-chart"></div>
        <div class="sim-disclaimer">
          <strong>口径说明：</strong>{{ backtest.methodologyNote }}
        </div>
      </template>
    </section>

    <!-- 双色圆角分组柱状对比图 -->
    <section class="surface-card" v-if="items.length">
      <div class="block-header">
        <div>
          <div class="block-title">明日备货量对比：传统经验 vs AI 多因子建议</div>
          <div class="block-subtitle">浅紫柱为传统固定经验量（全窗口营业日均 × 1.15），电光蓝柱为 AI 结合近 7 日动销趋势、周期与保质期后的建议量</div>
        </div>
        <div class="mini-legend">
          <span class="lg-item"><i class="lg-sq purple"></i>传统经验</span>
          <span class="lg-item"><i class="lg-sq blue"></i>AI 建议量</span>
        </div>
      </div>
      <div ref="barChartRef" class="chart-box"></div>
    </section>

    <!-- 明细采购清单 -->
    <section class="surface-card">
      <div class="block-header">
        <div class="block-title">明日智能采购明细清单</div>
        <span class="block-subtitle num-tabular">共 {{ items.length }} 个 SKU</span>
      </div>
      <el-table :data="items" style="width: 100%">
        <el-table-column prop="skuCode" label="SKU" width="88" />
        <el-table-column prop="productName" label="商品名称" width="136">
          <template #default="{ row }">
            <strong class="sku-name">{{ row.productName }}</strong>
          </template>
        </el-table-column>
        <el-table-column prop="category" label="品类" width="96" />
        <el-table-column prop="avg7Qty" label="近7日均销" width="92" />
        <el-table-column prop="predictedDemand" label="预测需求" width="88" />
        <el-table-column prop="baselineQty" label="传统经验量" width="96" />
        <el-table-column label="AI 建议备货" width="114">
          <template #default="{ row }">
            <strong class="ai-qty num-tabular">{{ row.recommendedQty }} 份</strong>
          </template>
        </el-table-column>
        <el-table-column label="较传统调整" width="106">
          <template #default="{ row }">
            <span
              class="pill-badge num-tabular"
              :class="row.diffQty > 0 ? 'pill-amber' : row.diffQty < 0 ? 'pill-green' : 'pill-lavender'"
            >
              {{ row.diffQty > 0 ? '+' + row.diffQty : row.diffQty }} 份
            </span>
          </template>
        </el-table-column>
        <el-table-column label="预估成本" width="100">
          <template #default="{ row }">
            <span class="num-tabular">¥ {{ row.estimatedCost }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="reason" label="多因子预测依据" min-width="240" />
      </el-table>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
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
const backtest = ref<any>(null)
const items = ref<any[]>([])
const barChartRef = ref<HTMLElement | null>(null)
const backtestChartRef = ref<HTMLElement | null>(null)
let barChartInst: echarts.ECharts | null = null
let backtestChartInst: echarts.ECharts | null = null

const wmapeImproved = computed(() => {
  if (!backtest.value?.available) return false
  return Number(backtest.value.aiWmapePct) <= Number(backtest.value.baselineWmapePct)
})

const renderCharts = () => {
  if (barChartInst) {
    barChartInst.dispose()
    barChartInst = null
  }
  if (backtestChartInst) {
    backtestChartInst.dispose()
    backtestChartInst = null
  }

  // 1. 多起点滚动回测折线对比图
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
          name: '实际成交销量',
          type: 'line',
          smooth: 0.25,
          symbolSize: 7,
          lineStyle: { width: 2.5, color: '#0F172A' },
          itemStyle: { color: '#0F172A' },
          data: series.map((d: any) => Number(d.actualQty))
        },
        {
          name: 'AI 多因子预测',
          type: 'line',
          smooth: 0.25,
          symbolSize: 6,
          lineStyle: { width: 2.2, color: '#2563EB' },
          itemStyle: { color: '#2563EB' },
          data: series.map((d: any) => Number(d.aiPredictedQty))
        },
        {
          name: '传统固定基线预测',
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
  if (barChartRef.value && items.value.length) {
    barChartInst = echarts.init(barChartRef.value)
    barChartInst.setOption({
      tooltip: {
        trigger: 'axis',
        backgroundColor: '#0B0D12',
        borderWidth: 0,
        textStyle: { color: '#fff', fontSize: 12 }
      },
      grid: { left: 42, right: 16, top: 20, bottom: 48 },
      xAxis: {
        type: 'category',
        axisLine: { show: false },
        axisTick: { show: false },
        axisLabel: { rotate: 18, color: '#64748B', fontSize: 11 },
        data: items.value.map((i) => i.productName)
      },
      yAxis: {
        type: 'value',
        axisLabel: { color: '#94A3B8', fontSize: 11 },
        splitLine: { lineStyle: { color: '#F1F5F9', type: 'dashed' } }
      },
      series: [
        {
          name: '传统固定经验备货',
          type: 'bar',
          barMaxWidth: 16,
          itemStyle: { color: '#DDD6FE', borderRadius: [6, 6, 0, 0] },
          data: items.value.map((i) => i.baselineQty)
        },
        {
          name: 'AI 多因子建议备货',
          type: 'bar',
          barMaxWidth: 16,
          itemStyle: {
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: '#2563EB' },
              { offset: 1, color: '#4F46E5' }
            ]),
            borderRadius: [6, 6, 0, 0]
          },
          data: items.value.map((i) => i.recommendedQty)
        }
      ]
    })
  }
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
    backtest.value = data.backtest || null
    items.value = data.items || []
    await nextTick()
    renderCharts()
    ElMessage.success('智能备货清单已生成并完成多起点历史销量滚动回测')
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

.kpi-label {
  font-size: 12.5px;
  color: var(--ink-muted);
  font-weight: 500;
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

.mini-legend {
  display: inline-flex;
  gap: 14px;
  font-size: 12px;
  color: var(--ink-secondary);
}

.lg-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.lg-sq {
  width: 9px;
  height: 9px;
  border-radius: 2px;
  display: inline-block;
}

.lg-sq.purple { background: #ddd6fe; }
.lg-sq.blue { background: #2563eb; }

.lg-dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  display: inline-block;
}

.lg-dot.dark { background: #0f172a; }
.lg-dot.blue { background: #2563eb; }
.lg-dot.purple { background: #8b5cf6; }

.chart-box {
  height: 280px;
  width: 100%;
}

.backtest-chart {
  height: 230px;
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
</style>
