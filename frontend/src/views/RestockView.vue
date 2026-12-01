<template>
  <div class="restock-page" v-loading="loading">
    <!-- 页面主标题与参数控制栏 -->
    <div class="page-head">
      <div>
        <h1 class="page-title">智能备货</h1>
        <p class="page-sub">结合近 7 日销量衰减、天气与节假日多因子模型，动态生成明日降本采购清单</p>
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

    <!-- 4 列量化降本 KPI -->
    <section class="kpi-grid" v-if="summary">
      <div class="kpi-box">
        <div class="kpi-label">AI 建议备货总量</div>
        <div class="kpi-val num-tabular">{{ summary.totalRecommendedQty }} <small>份</small></div>
        <div class="kpi-foot num-tabular">传统固定经验：{{ summary.totalBaselineQty }} 份</div>
      </div>
      <div class="kpi-box">
        <div class="kpi-label">预计明日原料成本</div>
        <div class="kpi-val num-tabular">¥ {{ summary.totalEstimatedCost }}</div>
        <div class="kpi-foot">已按近 7 日滞销趋势压减冗余</div>
      </div>
      <div class="kpi-box">
        <div class="kpi-label">模拟食材损耗优化</div>
        <div class="kpi-val num-tabular text-green">↓ {{ summary.wasteReductionPct }}%</div>
        <div class="kpi-foot num-tabular">传统 {{ summary.baselineWasteRatePct }}% → AI {{ summary.aiWasteRatePct }}%</div>
      </div>
      <div class="kpi-box">
        <div class="kpi-label">预计单日报损节省</div>
        <div class="kpi-val num-tabular text-blue">¥ {{ summary.estimatedDailySavingYuan }}</div>
        <div class="kpi-foot num-tabular">折合单店月均省 ¥ {{ (Number(summary.estimatedDailySavingYuan) * 30).toFixed(0) }}</div>
      </div>
    </section>

    <!-- 双色圆角分组柱状对比图 -->
    <section class="surface-card" v-if="items.length">
      <div class="block-header">
        <div>
          <div class="block-title">传统经验备货 vs AI 多因子建议备货</div>
          <div class="block-subtitle">浅紫柱为传统固定经验量，电光蓝柱为 AI 结合天气与滞销趋势优化后的精准建议量</div>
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
        <el-table-column prop="avg7Qty" label="近7日均销" width="95" />
        <el-table-column prop="baselineQty" label="传统经验量" width="98" />
        <el-table-column label="AI 建议备货" width="118">
          <template #default="{ row }">
            <strong class="ai-qty num-tabular">{{ row.recommendedQty }} 份</strong>
          </template>
        </el-table-column>
        <el-table-column label="较传统调整" width="108">
          <template #default="{ row }">
            <span
              class="pill-badge num-tabular"
              :class="row.diffQty > 0 ? 'pill-amber' : row.diffQty < 0 ? 'pill-green' : 'pill-lavender'"
            >
              {{ row.diffQty > 0 ? '+' + row.diffQty : row.diffQty }} 份
            </span>
          </template>
        </el-table-column>
        <el-table-column label="预估成本" width="104">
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
import { nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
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
const items = ref<any[]>([])
const barChartRef = ref<HTMLElement | null>(null)
let chartInst: echarts.ECharts | null = null

const renderChart = () => {
  if (chartInst) chartInst.dispose()
  if (!barChartRef.value || !items.value.length) return
  chartInst = echarts.init(barChartRef.value)
  chartInst.setOption({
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

const generatePlan = async () => {
  loading.value = true
  try {
    const data: any = await api.generateRestock({
      planDate: planDate.value,
      weatherFactor: weatherFactor.value,
      isHoliday: isHoliday.value
    })
    summary.value = data.summary
    items.value = data.items || []
    await nextTick()
    renderChart()
    ElMessage.success('智能备货清单已生成并持久化入库')
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    loading.value = false
  }
}

const exportCsv = () => {
  const header = 'SKU,商品名称,品类,传统经验量,AI建议备货量,预估成本(元),预测依据\n'
  const body = items.value
    .map((i) => `${i.skuCode},${i.productName},${i.category},${i.baselineQty},${i.recommendedQty},${i.estimatedCost},"${i.reason}"`)
    .join('\n')
  const blob = new Blob(['\uFEFF' + header + body], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `智店副驾_备货单_${planDate.value}.csv`
  a.click()
  URL.revokeObjectURL(url)
}

const handleResize = () => chartInst?.resize()

onMounted(() => {
  generatePlan()
  window.addEventListener('resize', handleResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  if (chartInst) chartInst.dispose()
})
</script>

<style scoped>
.restock-page {
  display: flex;
  flex-direction: column;
  gap: 24px;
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

.chart-box {
  height: 280px;
  width: 100%;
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
