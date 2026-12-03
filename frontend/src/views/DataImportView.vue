<template>
  <div class="import-page">
    <div class="page-head">
      <div>
        <h1 class="page-title">账单导入</h1>
        <p class="page-sub">
          上传收银机或外卖平台导出的 Excel / CSV 销售账单，系统自动识别列名、补全毛利并导入当前门店
        </p>
      </div>
    </div>

    <div class="import-grid" :class="{ 'is-step1': currentStep === 1 }">
      <!-- 左侧：3 步向导式账单导入卡片 -->
      <section class="surface-card etl-card">
        <div class="block-header">
          <span class="block-title">上传销售账单</span>
          <a href="/api/data/template-csv" download class="link-action">下载标准 CSV 模板</a>
        </div>

        <!-- 3 步向导指示条 -->
        <div class="step-strip">
          <div class="step-pill" :class="{ active: currentStep === 1, done: currentStep > 1 }">
            <span class="step-num num-tabular">1</span>
            <span>上传账单</span>
          </div>
          <span class="step-arrow">→</span>
          <div class="step-pill" :class="{ active: currentStep === 2, done: currentStep > 2 }">
            <span class="step-num num-tabular">2</span>
            <span>核对列名与设置</span>
          </div>
          <span class="step-arrow">→</span>
          <div class="step-pill" :class="{ active: currentStep === 3 }">
            <span class="step-num num-tabular">3</span>
            <span>完成入库</span>
          </div>
        </div>

        <!-- Step 1：上传任意 .xlsx / .xls / .csv 账单 -->
        <div v-if="currentStep === 1" class="step-body" v-loading="parsingFile" element-loading-text="正在解析表格并识别列名...">
          <el-upload
            drag
            :show-file-list="false"
            accept=".xlsx,.xls,.csv"
            :before-upload="handleFileSelect"
            class="clean-upload"
          >
            <div class="upload-inner">
              <div class="upload-badge" aria-hidden="true">
                <svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="#2563EB" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                  <path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4" />
                  <polyline points="17 8 12 3 7 8" />
                  <line x1="12" y1="3" x2="12" y2="15" />
                </svg>
              </div>
              <div class="upload-title">将收银 / 外卖 Excel 或 CSV 拖到此处，或 <span>点击选择文件</span></div>
              <div class="upload-tip">
                支持 .xlsx / .xls / .csv（美团、饿了么、客如云或任意中英文自定义表格），无需提前修改表头
              </div>
            </div>
          </el-upload>

          <p class="upload-foot-hint">
            重复导入同一份账单会自动跳过，不会重复入账；导错可随时在下方历史记录中一键撤销。
          </p>
        </div>

        <!-- Step 2：列名核对与导入设置 -->
        <div v-else-if="currentStep === 2" class="step-body">
          <div class="file-summary-bar">
            <div class="file-meta">
              <strong class="file-name">{{ parsedFileName }}</strong>
              <span class="file-stat num-tabular">
                共 {{ rawDataRows.length.toLocaleString() }} 行 · {{ parsedHeaders.length }} 列
              </span>
              <span class="pill-badge" :class="engineMode === 'REAL_MAAS' ? 'pill-green' : 'pill-lavender'">
                {{ engineMode === 'REAL_MAAS' ? '华为云 MaaS 识别' : '智能语义识别' }}
              </span>
            </div>
            <button type="button" class="btn-ghost btn-xs" @click="resetWizard">更换文件</button>
          </div>

          <!-- 自动补全提示 -->
          <div v-if="autoFillNotes.length" class="notes-box">
            <div class="notes-title">自动识别与补全说明</div>
            <ul>
              <li v-for="(note, idx) in autoFillNotes" :key="idx">{{ note }}</li>
            </ul>
          </div>

          <!-- 字段映射核对表 -->
          <div class="mapping-table-wrap">
            <table class="mapping-table">
              <thead>
                <tr>
                  <th style="width: 26%">系统标准字段</th>
                  <th style="width: 32%">原始账单列名</th>
                  <th style="width: 28%">列样例值 / 自动推导</th>
                  <th style="width: 14%">识别置信度</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="field in mappingFields" :key="field.fieldKey">
                  <td>
                    <div class="field-label">
                      <span>{{ field.label }}</span>
                      <span v-if="field.required" class="req-star">*</span>
                      <span
                        v-else-if="field.fieldKey === 'revenue' || field.fieldKey === 'unitPrice'"
                        class="either-tag"
                      >
                        二选一
                      </span>
                    </div>
                  </td>
                  <td>
                    <el-select
                      v-model="userMapping[field.fieldKey]"
                      clearable
                      placeholder="不映射（自动推导/缺省）"
                      size="small"
                      style="width: 100%"
                    >
                      <el-option
                        v-for="h in parsedHeaders"
                        :key="h"
                        :label="h"
                        :value="h"
                      />
                    </el-select>
                  </td>
                  <td>
                    <div v-if="userMapping[field.fieldKey]" class="sample-chips">
                      <span
                        v-for="(val, i) in getColumnPreview(userMapping[field.fieldKey])"
                        :key="i"
                        class="sample-chip"
                      >
                        {{ val }}
                      </span>
                    </div>
                    <span v-else class="hint-text">{{ field.autoDeriveHint }}</span>
                  </td>
                  <td>
                    <span
                      v-if="userMapping[field.fieldKey]"
                      class="conf-tag num-tabular"
                      :class="getConfidenceClass(field)"
                    >
                      {{ getDisplayConfidence(field) }}
                    </span>
                    <span v-else class="conf-tag conf-auto">自动补全</span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>

          <!-- 清洗与规模导入策略 -->
          <div class="options-panel">
            <div v-if="userMapping.costAmount" class="opt-row">
              <div class="opt-info">
                <div class="opt-title">成本列口径（已映射：{{ userMapping.costAmount }}）</div>
                <div class="opt-desc">区分账单成本列是「该行总成本」还是「单份成本」；默认按列名自动识别</div>
              </div>
              <el-select v-model="importOptions.costMode" size="small" style="width: 268px">
                <el-option label="自动识别（按列名判断）" value="auto" />
                <el-option label="订单行总成本（直接入库）" value="total" />
                <el-option label="单份/单位成本（自动 × 数量）" value="unit" />
              </el-select>
            </div>

            <div class="opt-row">
              <div class="opt-info">
                <div class="opt-title">数据导入范围</div>
                <div class="opt-desc">支持 10 万+ 行月度大账单全量导入，超过 5,000 行自动分片流式写入并归入同一批次</div>
              </div>
              <el-select v-model="importOptions.scope" size="small" style="width: 268px">
                <el-option
                  :label="`全量导入（全部 ${rawDataRows.length.toLocaleString()} 行，自动分片）`"
                  value="full"
                />
                <el-option label="仅账单最近 30 天全量（不抽样）" value="recent30_full" />
                <el-option label="快速体验（仅导入前 3,000 行）" value="top3000" />
              </el-select>
            </div>

            <div class="opt-row">
              <div class="opt-info">
                <div class="opt-title">历史日期平滑对齐至近期</div>
                <div class="opt-desc">
                  将历史归档账单的最新日期平移至今天并保留完整波动曲线，适合往期复盘；导入本月真实营业账单建议关闭
                </div>
              </div>
              <el-switch v-model="importOptions.alignDatesToRecent" />
            </div>

            <div class="opt-row">
              <div class="opt-info">
                <div class="opt-title">导入前清空当前门店旧数据</div>
                <div class="opt-desc">开启后先对全部待导行校验，无错再覆盖当前门店旧订单与商品（不影响其他门店）；关闭则追加去重</div>
              </div>
              <el-switch v-model="importOptions.clearExisting" />
            </div>
          </div>

          <!-- 大账单分片流式入库实时进度条 -->
          <div v-if="importingMapped && importProgress.totalRows > 0" class="chunk-progress-box">
            <div class="chunk-progress-head">
              <strong>
                正在分片清洗入库（第 {{ importProgress.currentChunk }} / {{ importProgress.totalChunks }} 批）
              </strong>
              <span class="num-tabular">
                {{ importProgress.processedRows.toLocaleString() }} / {{ importProgress.totalRows.toLocaleString() }} 行
                · 累计新增 {{ importProgress.importedRows.toLocaleString() }} 条
              </span>
            </div>
            <el-progress
              :percentage="importProgressPct"
              :stroke-width="8"
              :show-text="false"
              color="#2563EB"
            />
          </div>

          <div class="step-actions">
            <button type="button" class="btn-ghost" :disabled="importingMapped" @click="resetWizard">返回重新上传</button>
            <button
              type="button"
              class="btn-ink"
              :disabled="importingMapped"
              @click="handleConfirmImport"
            >
              {{
                importingMapped
                  ? `正在分批导入 (${importProgress.currentChunk}/${importProgress.totalChunks})...`
                  : '确认并开始导入'
              }}
            </button>
          </div>
        </div>

        <!-- Step 3：导入结果报告 -->
        <div v-else class="step-body">
          <div class="report-hero">
            <div class="report-hero-badge">✓</div>
            <div>
              <div class="report-hero-title">账单导入完成</div>
              <div class="report-hero-sub">
                文件 <strong>{{ importReport?.fileName }}</strong> 已写入当前门店 · 耗时
                <strong class="num-tabular">{{ importReport?.elapsedMs }} ms</strong>
                <span v-if="importReport?.alignedDateRange"> · 覆盖周期 {{ importReport.alignedDateRange }}</span>
              </div>
            </div>
          </div>

          <div class="report-grid-5">
            <div class="r-item">
              <span>扫描总行</span>
              <strong class="num-tabular">{{ importReport?.totalRows ?? 0 }}</strong>
            </div>
            <div class="r-item">
              <span>成功入库</span>
              <strong class="num-tabular text-green">{{ importReport?.importedRows ?? 0 }}</strong>
            </div>
            <div class="r-item">
              <span>新增商品数</span>
              <strong class="num-tabular text-blue">{{ importReport?.newSkuCount ?? 0 }}</strong>
            </div>
            <div class="r-item">
              <span>补全营收 / 成本</span>
              <strong class="num-tabular text-purple">
                {{ importReport?.derivedRevenueRows ?? 0 }} / {{ importReport?.estimatedCostRows ?? 0 }}
              </strong>
            </div>
            <div class="r-item">
              <span>跳过 / 去重</span>
              <strong class="num-tabular text-red">{{ importReport?.skippedRows ?? 0 }}</strong>
            </div>
          </div>

          <ul v-if="importReport?.errorSamples?.length" class="err-list">
            <li v-for="(e, i) in importReport.errorSamples" :key="i">{{ e }}</li>
          </ul>

          <div class="step-actions">
            <button type="button" class="btn-ghost" @click="resetWizard">继续导入其他账单</button>
            <button type="button" class="btn-ink" @click="router.push('/dashboard')">
              立即查看经营诊断大屏 →
            </button>
          </div>
        </div>
      </section>

      <!-- 右侧：当前门店数据概览与接入指南 -->
      <section class="surface-card demo-side-card">
        <div class="block-header">
          <span class="block-title">当前门店数据概览</span>
          <span class="pill-badge pill-blue">{{ currentStore?.industryType || '在营门店' }}</span>
        </div>

        <p class="store-overview-name">
          当前接入门店：<strong>{{ currentStore?.storeName || '未选择门店' }}</strong>
        </p>

        <div class="store-kpi-grid">
          <div class="store-kpi-item">
            <span class="sk-label">有效批次</span>
            <strong class="sk-val num-tabular">{{ storeDataSummary.activeBatches }}</strong>
          </div>
          <div class="store-kpi-item">
            <span class="sk-label">累计入库流水</span>
            <strong class="sk-val num-tabular text-blue">{{ storeDataSummary.totalImportedRows.toLocaleString() }}</strong>
          </div>
          <div class="store-kpi-item">
            <span class="sk-label">累计建档商品</span>
            <strong class="sk-val num-tabular">{{ storeDataSummary.totalNewSkus }}</strong>
          </div>
        </div>

        <div class="store-range-pill num-tabular">
          <span class="sr-dot" :class="storeDataSummary.totalImportedRows > 0 ? 'is-live' : 'is-empty'"></span>
          <span>
            {{
              storeDataSummary.latestDateRange
                ? `覆盖周期：${storeDataSummary.latestDateRange}`
                : '当前为空白门店，上传账单即可启用诊断'
            }}
          </span>
        </div>

        <!-- 最近一次导入动态卡片 / 空白店支持格式速览 -->
        <div v-if="storeDataSummary.latestBatch" class="latest-batch-box">
          <div class="lb-head">
            <span class="lb-label">最近一次导入</span>
            <span class="lb-time num-tabular">{{ formatShortTime(storeDataSummary.latestBatch.createdAt) }}</span>
          </div>
          <div class="lb-file" :title="storeDataSummary.latestBatch.fileName">
            {{ storeDataSummary.latestBatch.fileName }}
          </div>
          <div class="lb-meta num-tabular">
            本次入库 {{ Number(storeDataSummary.latestBatch.importedRows || 0).toLocaleString() }} 条 · 新增
            {{ Number(storeDataSummary.latestBatch.newSkuCount || 0) }} 款商品
          </div>
        </div>
        <div v-else class="latest-batch-box">
          <div class="lb-head">
            <span class="lb-label">支持直接导入的账单来源</span>
          </div>
          <div class="lb-sources">
            <span>美团外卖</span>
            <span>饿了么</span>
            <span>客如云 POS</span>
            <span>Excel / CSV</span>
          </div>
        </div>

        <div class="side-action-wrap">
          <button
            v-if="storeDataSummary.totalImportedRows > 0"
            type="button"
            class="btn-ink reset-btn"
            @click="router.push('/dashboard')"
          >
            前往经营诊断大屏 →
          </button>

          <button
            v-else
            type="button"
            class="btn-ghost reset-btn"
            :disabled="resetting"
            @click="handleInitDemo"
          >
            {{ resetting ? '正在生成体验数据...' : '暂无账单？先填充 30 天体验数据' }}
          </button>
        </div>

        <div v-if="demoResult" class="success-banner">
          {{ demoResult.message }}
        </div>
      </section>
    </div>

    <!-- 下方：历史导入记录与批次撤销 -->
    <section class="surface-card governance-card">
      <div class="gov-header">
        <div class="gov-title-wrap">
          <div class="etl-title-group">
            <span class="block-title">历史导入记录</span>
            <span class="pill-badge pill-green">单批可撤销</span>
          </div>
          <p class="gov-sub">
            展示当前门店最近 20 次导入记录，导错可随时撤销对应批次，或一键清空全部业务数据恢复空白门店
          </p>
        </div>

        <div class="gov-actions">
          <button
            type="button"
            class="btn-ghost btn-xs"
            :disabled="loadingBatches"
            @click="loadBatches"
          >
            {{ loadingBatches ? '刷新中...' : '刷新记录' }}
          </button>
          <button
            type="button"
            class="btn-danger-ghost btn-xs"
            :disabled="clearingStore"
            @click="handleClearStoreData"
          >
            {{ clearingStore ? '正在清空...' : '清空本店业务数据（还原空白店）' }}
          </button>
        </div>
      </div>

      <div v-loading="loadingBatches" class="batch-table-wrap">
        <el-table :data="batches" empty-text="当前门店暂无导入批次记录，上传账单或重置示例数据后将自动生成审计流水" style="width: 100%">
          <el-table-column prop="id" label="批次号" width="90">
            <template #default="{ row }">
              <span class="batch-id num-tabular">#{{ row.id }}</span>
            </template>
          </el-table-column>

          <el-table-column prop="fileName" label="文件名 / 数据来源" min-width="200" show-overflow-tooltip>
            <template #default="{ row }">
              <div class="batch-file-name">{{ row.fileName }}</div>
              <div v-if="row.operatorUsername" class="batch-operator">操作人：{{ row.operatorUsername }}</div>
            </template>
          </el-table-column>

          <el-table-column prop="importType" label="方式" width="115">
            <template #default="{ row }">
              <span class="pill-badge" :class="getImportTypeBadgeClass(row.importType)">
                {{ getImportTypeLabel(row.importType) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="入库 / 扫描" width="135">
            <template #default="{ row }">
              <div class="num-tabular batch-count">
                <strong>{{ row.importedRows ?? 0 }}</strong>
                <span>/ {{ row.totalRows ?? 0 }} 条</span>
              </div>
              <div v-if="row.newSkuCount > 0" class="batch-sku-hint num-tabular">
                +{{ row.newSkuCount }} 新 SKU
              </div>
            </template>
          </el-table-column>

          <el-table-column prop="alignedDateRange" label="覆盖日期" min-width="180">
            <template #default="{ row }">
              <span class="num-tabular date-range-text">{{ row.alignedDateRange || '—' }}</span>
            </template>
          </el-table-column>

          <el-table-column prop="createdAt" label="导入时间" width="165">
            <template #default="{ row }">
              <span class="num-tabular time-text">{{ formatDateTime(row.createdAt) }}</span>
            </template>
          </el-table-column>

          <el-table-column prop="status" label="状态" width="120">
            <template #default="{ row }">
              <span v-if="row.status === 1" class="pill-badge pill-green">有效</span>
              <div v-else class="revoked-wrap">
                <span class="pill-badge pill-red">已撤销</span>
                <span v-if="row.rolledBackAt" class="revoked-time num-tabular">
                  {{ formatShortTime(row.rolledBackAt) }}
                </span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="115" align="right">
            <template #default="{ row }">
              <button
                v-if="row.status === 1"
                type="button"
                class="rollback-btn"
                :disabled="rollingBackId === row.id"
                @click="handleRollbackBatch(row)"
              >
                {{ rollingBackId === row.id ? '回滚中...' : '撤销此批' }}
              </button>
              <span v-else class="muted-dash">已失效</span>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as XLSX from 'xlsx'
import { api } from '../api'
import { bumpAlertSync, currentStore, setAlertCount } from '../stores/auth'

interface MappingFieldItem {
  fieldKey: string
  label: string
  required: boolean
  sourceColumn: string
  confidence: number
  sampleValues: string[]
  autoDeriveHint: string
}

const router = useRouter()

// 3 步向导状态
const currentStep = ref<1 | 2 | 3>(1)
const parsingFile = ref(false)
const importingMapped = ref(false)

const parsedFileName = ref('')
const parsedHeaders = ref<string[]>([])
const rawDataRows = ref<string[][]>([])
const engineMode = ref<'REAL_MAAS' | 'RULE_ENGINE'>('RULE_ENGINE')
const mappingFields = ref<MappingFieldItem[]>([])
const autoFillNotes = ref<string[]>([])
const userMapping = reactive<Record<string, string>>({})
const originalSuggestedMapping = reactive<Record<string, string>>({})

const CHUNK_SIZE = 5000
const MAX_MONEY_VALUE = 99999999.99
const MAX_ORDER_QTY = 1000000

const importOptions = reactive({
  scope: 'full' as 'full' | 'recent30_full' | 'top3000',
  alignDatesToRecent: true,
  clearExisting: false,
  defaultCostRatePct: 42,
  costMode: 'auto' as 'auto' | 'total' | 'unit'
})

const importProgress = reactive({
  currentChunk: 0,
  totalChunks: 0,
  processedRows: 0,
  totalRows: 0,
  importedRows: 0
})

const importProgressPct = computed(() => {
  if (!importProgress.totalRows) return 0
  return Math.min(100, Math.round((importProgress.processedRows / importProgress.totalRows) * 100))
})

const importReport = ref<any>(null)
const resetting = ref(false)
const demoResult = ref<any>(null)

// 能力 A：本店导入批次与数据治理状态
const batches = ref<any[]>([])
const loadingBatches = ref(false)
const rollingBackId = ref<number | null>(null)
const clearingStore = ref(false)

/** 基于当前门店有效批次实时汇总数据资产概览 */
const storeDataSummary = computed(() => {
  const active = batches.value.filter((b) => b.status === 1)
  return {
    activeBatches: active.length,
    totalImportedRows: active.reduce((sum, b) => sum + Number(b.importedRows || 0), 0),
    totalNewSkus: active.reduce((sum, b) => sum + Number(b.newSkuCount || 0), 0),
    latestDateRange: active.find((b) => b.alignedDateRange)?.alignedDateRange || '',
    latestBatch: active[0] || null
  }
})

/** 实时同步当前门店待处理告警角标（导入/撤销/清空后立即更新侧边栏与顶部通知数） */
const syncCurrentStoreAlertBadge = async () => {
  try {
    const threshold = Number(currentStore.value?.marginThreshold ?? 25)
    const alerts: any = await api.getAlerts(threshold, false)
    if (Array.isArray(alerts)) {
      setAlertCount(alerts.filter((a: any) => a.status === 0).length)
    }
  } catch {
    // 忽略非阻断同步异常
  } finally {
    bumpAlertSync()
  }
}

/** 加载当前门店最近 20 条导入批次记录 */
const loadBatches = async () => {
  loadingBatches.value = true
  try {
    const list = await api.getImportBatches()
    batches.value = Array.isArray(list) ? list : []
  } catch (err: any) {
    ElMessage.error(err?.message || '获取导入批次历史失败')
  } finally {
    loadingBatches.value = false
  }
}

const getImportTypeLabel = (type: string) => {
  if (type === 'SMART_ETL') return '智能导入'
  if (type === 'CSV') return '标准 CSV'
  if (type === 'DEMO') return '体验数据'
  return type || '未知'
}

const getImportTypeBadgeClass = (type: string) => {
  if (type === 'SMART_ETL') return 'pill-blue'
  if (type === 'CSV') return 'pill-lavender'
  return 'pill-amber'
}

const formatDateTime = (raw?: string) => {
  if (!raw) return '—'
  return String(raw).replace('T', ' ').slice(0, 19)
}

const formatShortTime = (raw?: string) => {
  if (!raw) return ''
  return String(raw).replace('T', ' ').slice(5, 16)
}

/** 单批次撤销回滚（二次确认后精准删除该批次订单与孤立 SKU，并明确说明撤销范围） */
const handleRollbackBatch = async (row: any) => {
  try {
    await ElMessageBox.confirm(
      `确定要撤销批次 #${row.id}（${row.fileName}）吗？\n\n撤销范围说明：本操作仅精准删除本批次写入的 ${row.importedRows ?? 0} 条订单流水，以及不再被其他有效订单引用的关联孤立商品 SKU；不会影响其他有效批次与门店，但若该批次曾以「清空旧数据」覆盖模式导入，撤销本批次不会恢复此前已被覆盖清空的历史旧流水。`,
      '确认撤销此导入批次',
      {
        type: 'warning',
        confirmButtonText: '确认撤销回滚',
        cancelButtonText: '取消'
      }
    )
  } catch {
    return
  }
  rollingBackId.value = row.id
  try {
    const res = await api.rollbackImportBatch(row.id)
    ElMessage.success(res?.message || `已成功回滚批次 #${row.id}`)
    await Promise.all([loadBatches(), syncCurrentStoreAlertBadge()])
  } catch (err: any) {
    ElMessage.error(err?.message || '撤销批次失败')
  } finally {
    rollingBackId.value = null
  }
}

/** 一键清空当前门店全部业务数据并恢复空白门店 */
const handleClearStoreData = async () => {
  try {
    await ElMessageBox.confirm(
      '该操作将永久清空当前门店的全部订单流水、商品 SKU、备货记录、营销方案与异常告警，并将所有有效导入批次标为已失效（保留门店本身档案，恢复为可重新测试的空白门店）。此操作不可撤销，确定继续吗？',
      '高危操作 · 清空本店业务数据',
      {
        type: 'error',
        confirmButtonText: '确认清空并还原空白店',
        cancelButtonText: '取消'
      }
    )
  } catch {
    return
  }
  clearingStore.value = true
  try {
    const res = await api.clearStoreData()
    demoResult.value = null
    setAlertCount(0)
    bumpAlertSync()
    ElMessage.success(res?.message || '已清空当前门店全部业务数据，门店已恢复空白状态')
    await loadBatches()
  } catch (err: any) {
    ElMessage.error(err?.message || '清空门店业务数据失败')
  } finally {
    clearingStore.value = false
  }
}

/**
 * 智能解码 CSV 字节流（优先校验 BOM 与严格 UTF-8，失败则自动回退 GB18030/GBK），
 * 彻底解决国内 POS/美团/饿了么导出 CSV 中文表头和菜品名乱码问题。
 */
const decodeCsvText = (buffer: ArrayBuffer): string => {
  const bytes = new Uint8Array(buffer)
  if (bytes.length >= 3 && bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) {
    return new TextDecoder('utf-8').decode(bytes.subarray(3))
  }
  if (bytes.length >= 2 && bytes[0] === 0xff && bytes[1] === 0xfe) {
    return new TextDecoder('utf-16le').decode(bytes.subarray(2))
  }
  if (bytes.length >= 2 && bytes[0] === 0xfe && bytes[1] === 0xff) {
    return new TextDecoder('utf-16be').decode(bytes.subarray(2))
  }
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(bytes)
  } catch {
    try {
      return new TextDecoder('gb18030').decode(bytes)
    } catch {
      return new TextDecoder('gbk').decode(bytes)
    }
  }
}

/**
 * Step 1：浏览器端使用 SheetJS 解析 .xlsx / .xls / .csv，仅提取表头与前 5 行样本调用 AI 映射接口。
 */
const handleFileSelect = async (file: File): Promise<boolean> => {
  parsingFile.value = true
  try {
    const buffer = await file.arrayBuffer()
    const isCsv = file.name.toLowerCase().endsWith('.csv')
    const workbook = isCsv
      ? XLSX.read(decodeCsvText(buffer), { type: 'string', cellDates: false })
      : XLSX.read(buffer, { type: 'array', cellDates: false, codepage: 936 })
    const firstSheetName = workbook.SheetNames[0]
    if (!firstSheetName) {
      throw new Error('文件中未找到有效的工作表')
    }
    const sheet = workbook.Sheets[firstSheetName]
    // raw: false + dateNF 确保 Excel 日期输出 yyyy-mm-dd，时间保留 HH:mm:ss，避免变成纯数字序列号
    const matrix = XLSX.utils.sheet_to_json<any[]>(sheet, {
      header: 1,
      raw: false,
      dateNF: 'yyyy-mm-dd',
      defval: ''
    })
    if (!matrix || matrix.length < 2) {
      throw new Error('文件内容为空或仅有表头，无有效订单数据行')
    }

    const rawHeaderRow = matrix[0].map((cell) => String(cell ?? '').replace(/^\uFEFF/, '').trim())
    const validColIndexes: number[] = []
    const headers: string[] = []
    rawHeaderRow.forEach((h, idx) => {
      if (h) {
        validColIndexes.push(idx)
        headers.push(h)
      }
    })
    if (!headers.length) {
      throw new Error('未识别到有效表头，请确保第一行为字段列名')
    }

    const dataRows: string[][] = []
    for (let r = 1; r < matrix.length; r++) {
      const row = matrix[r]
      if (!row || !row.length) continue
      const projected = validColIndexes.map((idx) => String(row[idx] ?? '').trim())
      if (projected.some((v) => v !== '')) {
        dataRows.push(projected)
      }
    }
    if (!dataRows.length) {
      throw new Error('表头下方未检测到有效数据行')
    }

    parsedFileName.value = file.name
    parsedHeaders.value = headers
    rawDataRows.value = dataRows

    // 仅传表头 + 前 5 行样本给后端 AI 识别引擎（极速且省 Token）
    const sampleRows = dataRows.slice(0, 5)
    const inferRes = await api.inferMapping({
      fileName: file.name,
      headers,
      sampleRows
    })

    engineMode.value = inferRes.engineMode === 'REAL_MAAS' ? 'REAL_MAAS' : 'RULE_ENGINE'
    mappingFields.value = inferRes.fields || []
    autoFillNotes.value = inferRes.autoFillNotes || []

    Object.keys(userMapping).forEach((k) => delete userMapping[k])
    Object.keys(originalSuggestedMapping).forEach((k) => delete originalSuggestedMapping[k])
    for (const f of mappingFields.value) {
      userMapping[f.fieldKey] = f.sourceColumn || ''
      originalSuggestedMapping[f.fieldKey] = f.sourceColumn || ''
    }

    // 智能判定默认是否需要历史日期平移：若账单最新日期已在近 30 天内（当月真实账单），默认关闭平移
    const dateIdx = headers.indexOf(userMapping.saleDate || '')
    let maxDateTs = -Infinity
    if (dateIdx >= 0) {
      for (let i = 0; i < dataRows.length; i++) {
        const ts = parseDateTimestamp(dataRows[i][dateIdx])
        if (ts !== null && ts > maxDateTs) {
          maxDateTs = ts
        }
      }
    }
    importOptions.alignDatesToRecent =
      maxDateTs > -Infinity ? Date.now() - maxDateTs > 30 * 86400 * 1000 : false

    currentStep.value = 2
    ElMessage.success(`已解析 ${dataRows.length.toLocaleString()} 行数据，AI 已完成字段智能映射`)
  } catch (err: any) {
    ElMessage.error(err?.message || '解析账单文件失败，请确认文件未损坏')
  } finally {
    parsingFile.value = false
  }
  return false
}

const getColumnPreview = (colName: string): string[] => {
  const colIdx = parsedHeaders.value.indexOf(colName)
  if (colIdx < 0) return []
  const res: string[] = []
  for (const row of rawDataRows.value) {
    const v = row[colIdx]
    if (v) {
      res.push(v)
      if (res.length >= 2) break
    }
  }
  return res
}

const getDisplayConfidence = (field: MappingFieldItem): string => {
  const current = userMapping[field.fieldKey] || ''
  if (current !== (originalSuggestedMapping[field.fieldKey] || '')) {
    return '手动指定'
  }
  return field.confidence > 0 ? `${field.confidence}%` : '已匹配'
}

const getConfidenceClass = (field: MappingFieldItem): string => {
  const current = userMapping[field.fieldKey] || ''
  if (current !== (originalSuggestedMapping[field.fieldKey] || '')) {
    return 'conf-manual'
  }
  if (field.confidence >= 90) return 'conf-high'
  if (field.confidence >= 70) return 'conf-mid'
  return 'conf-auto'
}

/**
 * 浏览器侧解析日期时间戳（支持 YYYY-MM-DD、M/D/YYYY、紧凑 YYYYMMDD 及 Excel 日期序列号）。
 */
const parseDateTimestamp = (raw: string): number | null => {
  if (!raw) return null
  const text = raw.trim().split(/[T\s]/)[0]
  if (/^\d{8}$/.test(text)) {
    const iso = `${text.slice(0, 4)}-${text.slice(4, 6)}-${text.slice(6, 8)}`
    const ts = Date.parse(iso)
    return Number.isNaN(ts) ? null : ts
  }
  if (/^\d{5}(\.\d+)?$/.test(text)) {
    const serial = Math.floor(Number(text))
    if (serial >= 25569 && serial <= 73050) {
      return Date.UTC(1899, 11, 30) + serial * 86400 * 1000
    }
  }
  const normalized = text.replace(/\./g, '-')
  const ts = Date.parse(normalized)
  return Number.isNaN(ts) ? null : ts
}

const formatIsoDate = (ts: number): string => {
  const d = new Date(ts)
  const y = d.getFullYear()
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return `${y}-${m}-${day}`
}

const parseMoneyValue = (raw: string): number | null => {
  if (!raw) return null
  const cleaned = raw.trim().replace(/[¥￥$€£,\s]/g, '')
  if (!cleaned) return null
  const num = Number(cleaned)
  return Number.isFinite(num) ? num : null
}

/**
 * 按所选导入范围筛选待提交的原始行集合，并计算全文件统一参考最新日期（用于多片一致平移）。
 */
const prepareRowsForChunkedSubmit = (): {
  selectedRows: string[][]
  referenceMaxDate?: string
} => {
  const headers = parsedHeaders.value
  const allRows = rawDataRows.value
  const dateColIdx = headers.indexOf(userMapping.saleDate || '')
  let selectedRows: string[][] = []

  if (importOptions.scope === 'top3000') {
    selectedRows = allRows.slice(0, 3000)
  } else if (importOptions.scope === 'recent30_full') {
    if (dateColIdx >= 0) {
      let maxTs = -Infinity
      const rowTsList = new Array<number | null>(allRows.length)
      for (let i = 0; i < allRows.length; i++) {
        const ts = parseDateTimestamp(allRows[i][dateColIdx])
        rowTsList[i] = ts
        if (ts !== null && ts > maxTs) {
          maxTs = ts
        }
      }
      if (maxTs > -Infinity) {
        const minWindowTs = maxTs - 29 * 86400 * 1000
        for (let i = 0; i < allRows.length; i++) {
          const ts = rowTsList[i]
          if (ts !== null && ts >= minWindowTs) {
            selectedRows.push(allRows[i])
          } else if (ts === null && importOptions.clearExisting) {
            // 覆盖模式下保留无效日期行以便预检精准拦截，避免残缺账单覆盖旧库
            selectedRows.push(allRows[i])
          }
        }
      }
    }
    if (!selectedRows.length) {
      selectedRows = allRows
    }
  } else {
    // full：全量导入，无行数上限（自动分片流式写入）
    selectedRows = allRows
  }

  let refMaxTs = -Infinity
  if (dateColIdx >= 0) {
    for (let i = 0; i < selectedRows.length; i++) {
      const ts = parseDateTimestamp(selectedRows[i][dateColIdx])
      if (ts !== null && ts > refMaxTs) {
        refMaxTs = ts
      }
    }
  }

  return {
    selectedRows,
    referenceMaxDate: refMaxTs > -Infinity ? formatIsoDate(refMaxTs) : undefined
  }
}

/**
 * 覆盖导入前全量预检所有待导行，确保第 2..N 片不存在非法脏行，避免清空旧数据后中途失败。
 */
const prevalidateRowsForOverwrite = (rows: string[][]): string | null => {
  const headers = parsedHeaders.value
  const dateIdx = headers.indexOf(userMapping.saleDate || '')
  const nameIdx = headers.indexOf(userMapping.productName || '')
  const qtyIdx = headers.indexOf(userMapping.quantity || '')
  const revIdx = headers.indexOf(userMapping.revenue || '')
  const priceIdx = headers.indexOf(userMapping.unitPrice || '')
  const costIdx = headers.indexOf(userMapping.costAmount || '')

  for (let i = 0; i < rows.length; i++) {
    const row = rows[i]
    const rowNo = i + 1
    if (dateIdx < 0 || parseDateTimestamp(row[dateIdx] || '') === null) {
      return `第 ${rowNo} 行日期无效（${row[dateIdx] || '空'}）`
    }
    if (nameIdx < 0 || !(row[nameIdx] || '').trim()) {
      return `第 ${rowNo} 行商品名称为空`
    }
    const qtyRaw = qtyIdx >= 0 ? (row[qtyIdx] || '').replace(/,/g, '').trim() : ''
    const qty = Math.round(Number(qtyRaw))
    if (!qtyRaw || !Number.isFinite(qty) || qty <= 0 || qty > MAX_ORDER_QTY) {
      return `第 ${rowNo} 行销售数量非法或越界（${row[qtyIdx] || '空'}）`
    }
    const rev = revIdx >= 0 ? parseMoneyValue(row[revIdx] || '') : null
    const price = priceIdx >= 0 ? parseMoneyValue(row[priceIdx] || '') : null
    const effectiveRev = rev !== null && rev > 0 ? rev : price !== null && price > 0 ? price * qty : null
    if (effectiveRev === null || effectiveRev > MAX_MONEY_VALUE) {
      return `第 ${rowNo} 行金额/单价无效或超过上限（99,999,999.99）`
    }
    if (costIdx >= 0 && (row[costIdx] || '').trim()) {
      const cost = parseMoneyValue(row[costIdx] || '')
      if (cost === null || cost < 0 || cost > MAX_MONEY_VALUE) {
        return `第 ${rowNo} 行成本金额无效或超过上限`
      }
    }
  }
  return null
}

/**
 * Step 2 -> Step 3：按 5,000 行自动分片流式提交后端（支持 10 万+ 行全量入库并归入同一导入批次）。
 */
const handleConfirmImport = async () => {
  if (!userMapping.saleDate || !userMapping.productName || !userMapping.quantity) {
    ElMessage.warning('请先完成「销售日期」「商品名称」「销售数量」三项必填字段映射')
    return
  }
  if (!userMapping.revenue && !userMapping.unitPrice) {
    ElMessage.warning('「实收金额」与「商品单价」至少需要映射其中一项')
    return
  }

  const { selectedRows, referenceMaxDate } = prepareRowsForChunkedSubmit()
  if (!selectedRows.length) {
    ElMessage.warning('当前筛选范围内没有可导入的数据行')
    return
  }

  if (importOptions.clearExisting) {
    // 覆盖清空前先在浏览器侧完成全量预检，杜绝后半段分片报错导致旧库已被清空
    const badRowMsg = prevalidateRowsForOverwrite(selectedRows)
    if (badRowMsg) {
      ElMessage.error(`整文件校验未通过（${badRowMsg}），已中止覆盖导入。请先修正原表或关闭「导入前清空当前门店旧数据」开关。`)
      return
    }
    try {
      await ElMessageBox.confirm(
        `您已开启「导入前清空当前门店旧数据」，本次将覆盖导入 ${selectedRows.length.toLocaleString()} 行流水并清空当前门店原有订单与商品（不影响其他门店）。是否继续？`,
        '确认覆盖当前门店数据',
        { type: 'warning', confirmButtonText: '确认覆盖并导入', cancelButtonText: '取消' }
      )
    } catch {
      return
    }
  }

  const headers = parsedHeaders.value
  const activeCols = Array.from(
    new Set(Object.values(userMapping).filter((c) => Boolean(c && c.trim())))
  )
  const activeIndexes = activeCols.map((col) => ({ col, idx: headers.indexOf(col) })).filter((x) => x.idx >= 0)

  const totalChunks = Math.ceil(selectedRows.length / CHUNK_SIZE)
  importProgress.currentChunk = 0
  importProgress.totalChunks = totalChunks
  importProgress.processedRows = 0
  importProgress.totalRows = selectedRows.length
  importProgress.importedRows = 0

  importingMapped.value = true
  const startAt = performance.now()
  let activeBatchId: number | null = null
  const aggregated = {
    batchId: null as number | null,
    fileName: parsedFileName.value,
    totalRows: 0,
    importedRows: 0,
    newSkuCount: 0,
    derivedRevenueRows: 0,
    estimatedCostRows: 0,
    duplicateSkippedRows: 0,
    skippedRows: 0,
    alignedDateRange: '',
    elapsedMs: 0,
    errorSamples: [] as string[]
  }

  try {
    for (let chunkIdx = 0; chunkIdx < totalChunks; chunkIdx++) {
      importProgress.currentChunk = chunkIdx + 1
      const slice = selectedRows.slice(chunkIdx * CHUNK_SIZE, (chunkIdx + 1) * CHUNK_SIZE)
      const chunkPayload = slice.map((row) => {
        const obj: Record<string, string> = {}
        for (const { col, idx } of activeIndexes) {
          obj[col] = row[idx] ?? ''
        }
        return obj
      })

      const res = await api.importMappedData({
        fileName: parsedFileName.value,
        mapping: { ...userMapping },
        options: {
          alignDatesToRecent: importOptions.alignDatesToRecent,
          clearExisting: importOptions.clearExisting && chunkIdx === 0,
          defaultCostRatePct: importOptions.defaultCostRatePct,
          costMode: importOptions.costMode,
          appendBatchId: activeBatchId ?? undefined,
          isFinalChunk: chunkIdx === totalChunks - 1,
          referenceMaxDate
        },
        rows: chunkPayload
      })

      if (res?.batchId) {
        activeBatchId = Number(res.batchId)
        aggregated.batchId = activeBatchId
      }
      aggregated.totalRows += Number(res?.totalRows || 0)
      aggregated.importedRows += Number(res?.importedRows || 0)
      aggregated.newSkuCount += Number(res?.newSkuCount || 0)
      aggregated.derivedRevenueRows += Number(res?.derivedRevenueRows || 0)
      aggregated.estimatedCostRows += Number(res?.estimatedCostRows || 0)
      aggregated.duplicateSkippedRows += Number(res?.duplicateSkippedRows || 0)
      aggregated.skippedRows += Number(res?.skippedRows || 0)
      if (res?.alignedDateRange) {
        aggregated.alignedDateRange = res.alignedDateRange
      }
      if (Array.isArray(res?.errorSamples)) {
        for (const msg of res.errorSamples) {
          if (aggregated.errorSamples.length < 5) {
            aggregated.errorSamples.push(msg)
          }
        }
      }

      importProgress.processedRows = Math.min(selectedRows.length, (chunkIdx + 1) * CHUNK_SIZE)
      importProgress.importedRows = aggregated.importedRows
    }

    aggregated.elapsedMs = Math.max(1, Math.round(performance.now() - startAt))
    importReport.value = aggregated
    currentStep.value = 3
    ElMessage.success(`成功清洗并入库 ${aggregated.importedRows.toLocaleString()} 条订单流水`)
    await Promise.all([loadBatches(), syncCurrentStoreAlertBadge()])
  } catch (err: any) {
    const partialTip = activeBatchId
      ? `（已写入前序分片至批次 #${activeBatchId}，可在下方批次列表一键撤销）`
      : ''
    ElMessage.error((err?.message || '批量清洗入库失败') + partialTip)
    if (activeBatchId) {
      await loadBatches()
    }
  } finally {
    importingMapped.value = false
  }
}

const resetWizard = () => {
  currentStep.value = 1
  parsedFileName.value = ''
  parsedHeaders.value = []
  rawDataRows.value = []
  mappingFields.value = []
  autoFillNotes.value = []
}

const handleInitDemo = async () => {
  try {
    await ElMessageBox.confirm(
      '该操作将重置当前门店的演示商品与 30 天示例流水（若当前门店已导入真实订单，系统会自动拦截保护）。是否继续？',
      '确认重置演示数据',
      { type: 'warning', confirmButtonText: '确认重置', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  resetting.value = true
  try {
    demoResult.value = await api.initDemoData()
    ElMessage.success('30 天脱敏示例数据重置完成')
    await Promise.all([loadBatches(), syncCurrentStoreAlertBadge()])
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    resetting.value = false
  }
}

onMounted(() => {
  loadBatches()
})
</script>

<style scoped>
.import-page {
  display: flex;
  flex-direction: column;
  gap: 24px;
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

.import-grid {
  display: grid;
  grid-template-columns: 1.55fr 0.85fr;
  gap: 20px;
  align-items: start;
}

.import-grid.is-step1 {
  align-items: stretch;
}

.import-grid.is-step1 .etl-card,
.import-grid.is-step1 .demo-side-card {
  display: flex;
  flex-direction: column;
}

.side-action-wrap {
  margin-top: auto;
  padding-top: 14px;
}

.latest-batch-box {
  margin-top: 12px;
  padding: 12px 14px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid var(--border-hairline);
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.lb-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.lb-label {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--ink-muted);
}

.lb-time {
  font-size: 11px;
  color: var(--ink-muted);
}

.lb-file {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.lb-meta {
  font-size: 11.5px;
  color: var(--ink-secondary);
}

.lb-sources {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 2px;
}

.lb-sources span {
  padding: 3px 9px;
  border-radius: 999px;
  background: rgba(239, 246, 255, 0.9);
  color: #1d4ed8;
  font-size: 11.5px;
  font-weight: 600;
}

.import-grid.is-step1 .step-body {
  flex: 1;
  display: flex;
  flex-direction: column;
}

.import-grid.is-step1 .clean-upload {
  flex: 1;
  display: flex;
  flex-direction: column;
}

.import-grid.is-step1 .clean-upload :deep(.el-upload) {
  flex: 1;
  display: flex;
  width: 100%;
}

.import-grid.is-step1 .clean-upload :deep(.el-upload-dragger) {
  flex: 1;
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
}

.etl-title-group {
  display: flex;
  align-items: center;
  gap: 10px;
}

.step-strip {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 18px;
  padding: 10px 14px;
  border-radius: 12px;
  background: var(--bg-subtle);
  flex-wrap: wrap;
}

.step-pill {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ink-muted);
}

.step-num {
  width: 20px;
  height: 20px;
  border-radius: 50%;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 11px;
  font-weight: 700;
  background: rgba(148, 163, 184, 0.25);
  color: var(--ink-secondary);
}

.step-pill.active {
  color: var(--ink-primary);
}

.step-pill.active .step-num {
  background: var(--brand-blue);
  color: #ffffff;
}

.step-pill.done {
  color: var(--semantic-green-text);
}

.step-pill.done .step-num {
  background: #16a34a;
  color: #ffffff;
}

.step-arrow {
  color: var(--ink-muted);
  font-size: 12px;
}

.clean-upload :deep(.el-upload-dragger) {
  border: 1.5px dashed rgba(99, 102, 241, 0.35);
  border-radius: 16px;
  background: var(--bg-subtle);
  padding: 28px 24px;
  transition: border-color 0.2s ease, background-color 0.2s ease;
}

.clean-upload :deep(.el-upload-dragger:hover) {
  border-color: var(--brand-blue);
  background: rgba(255, 255, 255, 0.72);
}

.upload-inner {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
}

.upload-badge {
  width: 52px;
  height: 52px;
  border-radius: 14px;
  background: var(--glass-bg-strong);
  border: 1px solid var(--border-hairline);
  display: flex;
  align-items: center;
  justify-content: center;
}

.upload-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--ink-primary);
}

.upload-title span {
  color: var(--brand-blue);
}

.upload-tip {
  font-size: 12px;
  color: var(--ink-muted);
  max-width: 460px;
  line-height: 1.6;
}

.upload-foot-hint {
  margin: 14px 0 0;
  font-size: 12px;
  color: var(--ink-muted);
  text-align: center;
  line-height: 1.6;
}

.file-summary-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.75);
  border: 1px solid var(--border-hairline);
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.file-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.file-name {
  font-size: 13.5px;
  color: var(--ink-primary);
}

.file-stat {
  font-size: 12px;
  color: var(--ink-muted);
}

.btn-xs {
  height: 30px;
  padding: 0 12px;
  font-size: 12px;
}

.notes-box {
  padding: 10px 14px;
  border-radius: 12px;
  background: rgba(239, 246, 255, 0.78);
  border: 1px solid rgba(59, 130, 246, 0.2);
  margin-bottom: 14px;
}

.notes-title {
  font-size: 12px;
  font-weight: 700;
  color: #1d4ed8;
  margin-bottom: 4px;
}

.notes-box ul {
  margin: 0;
  padding-left: 16px;
  font-size: 12px;
  color: #1e40af;
  line-height: 1.6;
}

.mapping-table-wrap {
  border-radius: 12px;
  border: 1px solid var(--border-hairline);
  background: rgba(255, 255, 255, 0.72);
  overflow-x: auto;
  margin-bottom: 14px;
}

.mapping-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
}

.mapping-table th {
  text-align: left;
  padding: 9px 12px;
  background: rgba(248, 250, 252, 0.85);
  color: var(--ink-muted);
  font-weight: 600;
  border-bottom: 1px solid var(--border-hairline);
}

.mapping-table td {
  padding: 8px 12px;
  border-bottom: 1px solid rgba(226, 232, 240, 0.65);
  vertical-align: middle;
}

.mapping-table tr:last-child td {
  border-bottom: none;
}

.field-label {
  display: flex;
  align-items: center;
  gap: 4px;
  font-weight: 600;
  color: var(--ink-primary);
}

.req-star {
  color: #ef4444;
  font-weight: 700;
}

.either-tag {
  font-size: 10.5px;
  padding: 1px 6px;
  border-radius: 999px;
  background: rgba(245, 158, 11, 0.14);
  color: #b45309;
  font-weight: 600;
}

.sample-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.sample-chip {
  max-width: 150px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  padding: 2px 7px;
  border-radius: 6px;
  background: var(--bg-subtle);
  color: var(--ink-secondary);
  font-size: 11.5px;
}

.hint-text {
  font-size: 11.5px;
  color: var(--ink-muted);
}

.conf-tag {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 700;
}

.conf-high {
  background: rgba(220, 252, 231, 0.85);
  color: #166534;
}

.conf-mid {
  background: rgba(219, 234, 254, 0.85);
  color: #1d4ed8;
}

.conf-manual {
  background: rgba(237, 233, 254, 0.9);
  color: #6d28d9;
}

.conf-auto {
  background: rgba(241, 245, 249, 0.95);
  color: var(--ink-muted);
}

.options-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px;
  border-radius: 12px;
  background: var(--bg-subtle);
  margin-bottom: 16px;
}

.opt-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
}

.opt-title {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-primary);
}

.opt-desc {
  font-size: 11.5px;
  color: var(--ink-muted);
  margin-top: 2px;
}

.step-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
}

.report-hero {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 16px;
  border-radius: 14px;
  background: rgba(220, 252, 231, 0.55);
  border: 1px solid rgba(22, 163, 74, 0.22);
  margin-bottom: 16px;
}

.report-hero-badge {
  width: 40px;
  height: 40px;
  border-radius: 50%;
  background: #16a34a;
  color: #ffffff;
  font-size: 20px;
  font-weight: 800;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.report-hero-title {
  font-size: 16px;
  font-weight: 800;
  color: #14532d;
}

.report-hero-sub {
  margin-top: 3px;
  font-size: 12.5px;
  color: #166534;
}

.report-grid-5 {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 16px;
}

.r-item {
  background: var(--glass-bg-strong);
  border: 1px solid var(--border-hairline);
  border-radius: 12px;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.r-item span {
  font-size: 11px;
  color: var(--ink-muted);
}

.r-item strong {
  font-size: 17px;
  font-weight: 800;
  color: var(--ink-primary);
}

.text-green { color: var(--semantic-green-text); }
.text-blue { color: var(--brand-blue); }
.text-purple { color: #7c3aed; }
.text-red { color: var(--semantic-red-text); }

.err-list {
  margin: 0 0 16px;
  padding-left: 18px;
  font-size: 12px;
  color: var(--semantic-red-text);
}

.desc-text {
  font-size: 13.5px;
  color: var(--ink-secondary);
  line-height: 1.75;
  margin-bottom: 16px;
}

.feature-stack {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin-bottom: 22px;
}

.feature-item {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  font-size: 13px;
  color: var(--ink-secondary);
  line-height: 1.65;
}

.f-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  margin-top: 7px;
  flex-shrink: 0;
}

.f-dot.blue { background: #2563eb; }
.f-dot.purple { background: #8b5cf6; }
.f-dot.green { background: #16a34a; }
.f-dot.red { background: #ef4444; }

.chunk-progress-box {
  padding: 12px 14px;
  border-radius: 12px;
  background: rgba(239, 246, 255, 0.82);
  border: 1px solid rgba(37, 99, 235, 0.2);
  margin-bottom: 14px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.chunk-progress-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  font-size: 12.5px;
  color: #1e3a8a;
}

.store-overview-name {
  font-size: 13px;
  color: var(--ink-secondary);
  margin: 0 0 12px;
}

.store-overview-name strong {
  color: var(--ink-primary);
}

.store-kpi-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  margin-bottom: 12px;
}

.store-kpi-item {
  padding: 10px 8px;
  border-radius: 12px;
  background: rgba(248, 250, 252, 0.85);
  border: 1px solid rgba(148, 163, 184, 0.16);
  display: flex;
  flex-direction: column;
  gap: 3px;
  text-align: center;
}

.sk-label {
  font-size: 11px;
  color: var(--ink-muted);
}

.sk-val {
  font-size: 17px;
  font-weight: 800;
  color: var(--ink-primary);
}

.store-range-pill {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 12px;
  border-radius: 10px;
  background: rgba(241, 245, 249, 0.85);
  font-size: 12px;
  color: var(--ink-secondary);
  margin-bottom: 16px;
}

.sr-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex-shrink: 0;
}

.sr-dot.is-live {
  background: #16a34a;
  box-shadow: 0 0 6px rgba(22, 163, 74, 0.55);
}

.sr-dot.is-empty {
  background: #94a3b8;
}

.reset-btn {
  height: 42px;
  padding: 0 22px;
  width: 100%;
}

.success-banner {
  margin-top: 14px;
  padding: 12px 14px;
  border-radius: 10px;
  background: rgba(220, 252, 231, 0.65);
  color: #166534;
  font-size: 13px;
  font-weight: 500;
}

/* ===== 本店导入批次与数据治理卡片 ===== */
.governance-card {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.gov-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.gov-title-wrap {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.gov-sub {
  font-size: 12.5px;
  color: var(--ink-muted);
}

.gov-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.btn-danger-ghost {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  border-radius: 10px;
  border: 1px solid rgba(239, 68, 68, 0.32);
  background: rgba(254, 242, 242, 0.78);
  color: #dc2626;
  font-weight: 600;
  cursor: pointer;
  transition: background-color 0.18s ease, border-color 0.18s ease, box-shadow 0.18s ease;
}

.btn-danger-ghost:hover:not(:disabled) {
  background: rgba(254, 226, 226, 0.92);
  border-color: rgba(220, 38, 38, 0.5);
  box-shadow: 0 4px 12px rgba(239, 68, 68, 0.14);
}

.btn-danger-ghost:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.batch-table-wrap {
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.45);
  border: 1px solid var(--border-hairline);
  padding: 4px 12px 8px;
}

.batch-id {
  font-weight: 700;
  color: var(--brand-blue-vivid);
}

.batch-file-name {
  font-weight: 600;
  color: var(--ink-primary);
  line-height: 1.4;
}

.batch-operator {
  font-size: 11.5px;
  color: var(--ink-muted);
  margin-top: 2px;
}

.batch-count {
  font-size: 13px;
  color: var(--ink-secondary);
}

.batch-count strong {
  color: var(--ink-primary);
  font-weight: 700;
}

.batch-sku-hint {
  font-size: 11px;
  color: var(--brand-blue);
  margin-top: 2px;
}

.date-range-text,
.time-text {
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.revoked-wrap {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
}

.revoked-time {
  font-size: 10.5px;
  color: var(--ink-muted);
}

.rollback-btn {
  padding: 5px 11px;
  border-radius: 8px;
  border: 1px solid rgba(239, 68, 68, 0.3);
  background: rgba(255, 255, 255, 0.78);
  color: #dc2626;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  transition: background-color 0.16s ease, border-color 0.16s ease;
}

.rollback-btn:hover:not(:disabled) {
  background: #fef2f2;
  border-color: rgba(220, 38, 38, 0.5);
}

.rollback-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.muted-dash {
  font-size: 12px;
  color: var(--ink-muted);
}

@media (max-width: 1120px) {
  .import-grid {
    grid-template-columns: 1fr;
  }

  .report-grid-5 {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
