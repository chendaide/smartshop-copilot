<template>
  <div class="import-page">
    <div class="page-head">
      <div>
        <h1 class="page-title">数据接入 · AI 智能清洗台</h1>
        <p class="page-sub">
          拖入任意表头格式的 .xlsx / .xls / .csv 原始账单，AI 自动识别字段映射、推导毛利并建档入库至当前门店
        </p>
      </div>
    </div>

    <div class="import-grid">
      <!-- 左侧：3 步向导式 AI Smart ETL 接入台 -->
      <section class="surface-card etl-card">
        <div class="block-header">
          <div class="etl-title-group">
            <span class="block-title">AI 异构账单智能接入（Smart ETL）</span>
            <span class="pill-badge pill-blue">零代码自适应</span>
          </div>
          <a href="/api/data/template-csv" download class="link-action">下载标准 CSV 模板</a>
        </div>

        <!-- 3 步向导指示条 -->
        <div class="step-strip">
          <div class="step-pill" :class="{ active: currentStep === 1, done: currentStep > 1 }">
            <span class="step-num num-tabular">1</span>
            <span>上传任意账单</span>
          </div>
          <span class="step-arrow">→</span>
          <div class="step-pill" :class="{ active: currentStep === 2, done: currentStep > 2 }">
            <span class="step-num num-tabular">2</span>
            <span>AI 映射与清洗策略</span>
          </div>
          <span class="step-arrow">→</span>
          <div class="step-pill" :class="{ active: currentStep === 3 }">
            <span class="step-num num-tabular">3</span>
            <span>清洗入库报告</span>
          </div>
        </div>

        <!-- Step 1：上传任意 .xlsx / .xls / .csv 账单 -->
        <div v-if="currentStep === 1" class="step-body" v-loading="parsingFile" element-loading-text="正在解析工作表并调用 AI 识别表头...">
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
              <div class="upload-title">将任意 POS / 外卖 Excel 或 CSV 拖到此处，或 <span>点击选择文件</span></div>
              <div class="upload-tip">
                支持 .xlsx / .xls / .csv（含纯英文 POS 账单、美团/饿了么/客如云导出表），浏览器本地极速解析表头并由 AI 自动映射
              </div>
            </div>
          </el-upload>

          <div class="etl-highlights">
            <div class="hl-chip">自动识别中英文异构表头</div>
            <div class="hl-chip">自动推导 单价×数量 营收</div>
            <div class="hl-chip">历史日期一键平滑对齐至近 30 天</div>
            <div class="hl-chip">新 SKU 自动建档与多租户隔离</div>
          </div>
        </div>

        <!-- Step 2：AI 字段映射核对与清洗策略 -->
        <div v-else-if="currentStep === 2" class="step-body">
          <div class="file-summary-bar">
            <div class="file-meta">
              <strong class="file-name">{{ parsedFileName }}</strong>
              <span class="file-stat num-tabular">
                共 {{ rawDataRows.length.toLocaleString() }} 行 · {{ parsedHeaders.length }} 列
              </span>
              <span class="pill-badge" :class="engineMode === 'REAL_MAAS' ? 'pill-green' : 'pill-lavender'">
                {{ engineMode === 'REAL_MAAS' ? '华为云 MaaS 智能识别' : '多语言语义引擎识别' }}
              </span>
            </div>
            <button type="button" class="btn-ghost btn-xs" @click="resetWizard">更换文件</button>
          </div>

          <!-- 自动补全提示 -->
          <div v-if="autoFillNotes.length" class="notes-box">
            <div class="notes-title">AI 智能清洗与补全策略</div>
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
                <div class="opt-desc">若原表成本列为单品/单位成本，请选择「单位成本（自动 × 数量）」以确保毛利准确</div>
              </div>
              <el-select v-model="importOptions.costMode" size="small" style="width: 240px">
                <el-option label="自动识别（按列名判断）" value="auto" />
                <el-option label="订单行总成本（直接入库）" value="total" />
                <el-option label="单位/单品成本（自动 × 数量）" value="unit" />
              </el-select>
            </div>

            <div class="opt-row">
              <div class="opt-info">
                <div class="opt-title">数据导入规模（浏览器侧极速切片）</div>
                <div class="opt-desc">针对 10 万行以上大型 POS 账单，自动按日期窗口或行数切片，保障秒级入库</div>
              </div>
              <el-select v-model="importOptions.scope" size="small" style="width: 240px">
                <el-option label="最近 30 天窗口（推荐，上限 5000 条）" value="recent30" />
                <el-option label="前 3000 条快速导入" value="top3000" />
                <el-option label="前 10000 条全量分析" value="top10000" />
              </el-select>
            </div>

            <div class="opt-row">
              <div class="opt-info">
                <div class="opt-title">历史日期平滑对齐至近 30 天</div>
                <div class="opt-desc">完整保留原始客流周期曲线，将 2023 等历史公开账单平移至今天，导入即点亮大屏</div>
              </div>
              <el-switch v-model="importOptions.alignDatesToRecent" />
            </div>

            <div class="opt-row">
              <div class="opt-info">
                <div class="opt-title">导入前清空当前门店旧数据</div>
                <div class="opt-desc">开启后将覆盖当前门店原有订单与商品（不影响其他门店）；关闭则追加写入</div>
              </div>
              <el-switch v-model="importOptions.clearExisting" />
            </div>
          </div>

          <div class="step-actions">
            <button type="button" class="btn-ghost" @click="resetWizard">返回重新上传</button>
            <button
              type="button"
              class="btn-ink"
              :disabled="importingMapped"
              @click="handleConfirmImport"
            >
              {{ importingMapped ? '正在清洗建档并批量入库...' : '确认映射并一键清洗入库' }}
            </button>
          </div>
        </div>

        <!-- Step 3：清洗质量报告 -->
        <div v-else class="step-body">
          <div class="report-hero">
            <div class="report-hero-badge">✓</div>
            <div>
              <div class="report-hero-title">异构账单清洗入库完成</div>
              <div class="report-hero-sub">
                文件 <strong>{{ importReport?.fileName }}</strong> 已隔离写入当前门店 · 耗时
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
              <span>自动建档新 SKU</span>
              <strong class="num-tabular text-blue">{{ importReport?.newSkuCount ?? 0 }}</strong>
            </div>
            <div class="r-item">
              <span>推导营收 / 估算成本</span>
              <strong class="num-tabular text-purple">
                {{ importReport?.derivedRevenueRows ?? 0 }} / {{ importReport?.estimatedCostRows ?? 0 }}
              </strong>
            </div>
            <div class="r-item">
              <span>过滤脏数据</span>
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

      <!-- 右侧：内置 30 天脱敏数据集 -->
      <section class="surface-card demo-side-card">
        <div class="block-header">
          <span class="block-title">30 天脱敏门店数据集</span>
          <span class="pill-badge pill-lavender">演示与评测底座</span>
        </div>

        <p class="desc-text">
          仅为当前门店生成贴近真实中小餐饮业态的
          <strong>30 天脱敏 SKU 与销售流水</strong>（不影响其他门店；若当前门店已有真实导入流水，系统会自动拦截保护防止误删）：
        </p>

        <div class="feature-stack">
          <div class="feature-item">
            <span class="f-dot blue"></span>
            <div>
              <strong>多渠道结构：</strong>涵盖堂食、美团外卖、饿了么、小程序 4 大渠道。
            </div>
          </div>
          <div class="feature-item">
            <span class="f-dot purple"></span>
            <div>
              <strong>周期与天气特征：</strong>周末日均订单约 1.5 倍；雨天堂食下滑、外卖占比自动抬升。
            </div>
          </div>
          <div class="feature-item">
            <span class="f-dot red"></span>
            <div>
              <strong>异常检测埋点：</strong>内置低毛利单品与滞销单品，便于实时验证告警扫描与智能备货压减效果。
            </div>
          </div>
        </div>

        <button
          type="button"
          class="btn-ink reset-btn"
          :disabled="resetting"
          @click="handleInitDemo"
        >
          {{ resetting ? '正在初始化数据...' : '一键初始化 / 重置 30 天脱敏数据集' }}
        </button>

        <div v-if="demoResult" class="success-banner">
          {{ demoResult.message }}
        </div>
      </section>
    </div>

    <!-- 下方：本店导入批次与数据治理（账单导入后悔药 + 一键还原空白店） -->
    <section class="surface-card governance-card">
      <div class="gov-header">
        <div class="gov-title-wrap">
          <div class="etl-title-group">
            <span class="block-title">本店导入批次与数据治理</span>
            <span class="pill-badge pill-green">可追溯 · 单批撤销</span>
          </div>
          <p class="gov-sub">
            展示当前门店最近 20 次账单导入记录，支持对误导批次精准回滚，或一键清空全部业务数据恢复空白门店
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

          <el-table-column label="操作" width="115" fixed="right" align="right">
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
import { onMounted, reactive, ref } from 'vue'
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

const importOptions = reactive({
  scope: 'recent30' as 'recent30' | 'top3000' | 'top10000',
  alignDatesToRecent: true,
  clearExisting: false,
  defaultCostRatePct: 42,
  costMode: 'auto' as 'auto' | 'total' | 'unit'
})

const importReport = ref<any>(null)
const resetting = ref(false)
const demoResult = ref<any>(null)

// 能力 A：本店导入批次与数据治理状态
const batches = ref<any[]>([])
const loadingBatches = ref(false)
const rollingBackId = ref<number | null>(null)
const clearingStore = ref(false)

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
  if (type === 'SMART_ETL') return 'AI Smart ETL'
  if (type === 'CSV') return '标准 CSV'
  if (type === 'DEMO') return '示例数据集'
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
 * 浏览器侧解析日期时间戳（用于最近 30 天窗口切片）。
 */
const parseDateTimestamp = (raw: string): number | null => {
  if (!raw) return null
  const text = raw.trim().split(/[T\s]/)[0]
  const normalized = text.replace(/\./g, '-')
  const ts = Date.parse(normalized)
  return Number.isNaN(ts) ? null : ts
}

/**
 * 按所选导入规模对原始行切片并转为 Record<string, string>[] 提交后端。
 */
const sliceRowsForSubmit = (): Record<string, string>[] => {
  const headers = parsedHeaders.value
  const allRows = rawDataRows.value
  let selectedRows: string[][] = []

  if (importOptions.scope === 'top3000') {
    selectedRows = allRows.slice(0, 3000)
  } else if (importOptions.scope === 'top10000') {
    selectedRows = allRows.slice(0, 10000)
  } else {
    // 最近 30 天窗口（推荐，上限 5000 条）
    const dateColIdx = headers.indexOf(userMapping.saleDate || '')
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
        const windowRows: string[][] = []
        const invalidDateRows: string[][] = []
        for (let i = 0; i < allRows.length; i++) {
          const ts = rowTsList[i]
          if (ts === null) {
            invalidDateRows.push(allRows[i])
          } else if (ts >= minWindowTs) {
            windowRows.push(allRows[i])
          }
        }
        // 覆盖导入模式下对窗口内全部行预检必填字段，防止抽样步长漏掉非法的坏行
        const invalidFieldRows: string[][] = []
        if (importOptions.clearExisting) {
          const nameIdx = headers.indexOf(userMapping.productName || '')
          const qtyIdx = headers.indexOf(userMapping.quantity || '')
          const revIdx = headers.indexOf(userMapping.revenue || '')
          const priceIdx = headers.indexOf(userMapping.unitPrice || '')
          for (const row of windowRows) {
            const nameVal = nameIdx >= 0 ? (row[nameIdx] || '').trim() : ''
            const qtyNum = qtyIdx >= 0 ? Number((row[qtyIdx] || '').replace(/,/g, '')) : NaN
            const revNum = revIdx >= 0 ? Number((row[revIdx] || '').replace(/[¥￥$€£,\s]/g, '')) : NaN
            const priceNum = priceIdx >= 0 ? Number((row[priceIdx] || '').replace(/[¥￥$€£,\s]/g, '')) : NaN
            const moneyValid = (revIdx >= 0 && revNum > 0) || (priceIdx >= 0 && priceNum > 0)
            if (!nameVal || !Number.isFinite(qtyNum) || qtyNum <= 0 || !moneyValid) {
              invalidFieldRows.push(row)
              if (invalidFieldRows.length >= 20) break
            }
          }
        }
        // 若 30 天窗口超过 5000 条，等步长均匀抽样至 5000 条，完整保留全月每日客流曲线
        if (windowRows.length > 5000) {
          const step = windowRows.length / 5000
          for (let k = 0; k < 5000; k++) {
            selectedRows.push(windowRows[Math.floor(k * step)])
          }
        } else {
          selectedRows = windowRows
        }
        // 覆盖导入模式下绝不静默丢弃无效日期行或非法字段行，一并提交给后端触发中止覆盖保护
        if (importOptions.clearExisting && (invalidDateRows.length > 0 || invalidFieldRows.length > 0)) {
          selectedRows = [...selectedRows, ...invalidDateRows.slice(0, 20), ...invalidFieldRows]
        }
      }
    }
    if (!selectedRows.length) {
      selectedRows = allRows.slice(0, 5000)
    }
  }

  // 仅提取当前映射中实际使用到的列，大幅缩减 JSON 传输体积
  const activeCols = Array.from(
    new Set(Object.values(userMapping).filter((c) => Boolean(c && c.trim())))
  )
  const activeIndexes = activeCols.map((col) => ({ col, idx: headers.indexOf(col) })).filter((x) => x.idx >= 0)

  return selectedRows.map((row) => {
    const obj: Record<string, string> = {}
    for (const { col, idx } of activeIndexes) {
      obj[col] = row[idx] ?? ''
    }
    return obj
  })
}

/**
 * Step 2 -> Step 3：提交确认映射与切片行，触发后端批量清洗与新 SKU 建档。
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

  if (importOptions.clearExisting) {
    try {
      await ElMessageBox.confirm(
        '您已开启「导入前清空当前门店旧数据」，本次导入将永久覆盖当前门店原有订单与商品主数据（不影响其他门店；被覆盖清空的历史旧流水无法通过后续撤销批次恢复）。是否继续？',
        '确认覆盖当前门店数据',
        { type: 'warning', confirmButtonText: '确认覆盖并导入', cancelButtonText: '取消' }
      )
    } catch {
      return
    }
  }

  importingMapped.value = true
  try {
    const payloadRows = sliceRowsForSubmit()
    importReport.value = await api.importMappedData({
      fileName: parsedFileName.value,
      mapping: { ...userMapping },
      options: {
        alignDatesToRecent: importOptions.alignDatesToRecent,
        clearExisting: importOptions.clearExisting,
        defaultCostRatePct: importOptions.defaultCostRatePct,
        costMode: importOptions.costMode
      },
      rows: payloadRows
    })
    currentStep.value = 3
    ElMessage.success(`成功清洗并入库 ${importReport.value.importedRows} 条订单流水`)
    await Promise.all([loadBatches(), syncCurrentStoreAlertBadge()])
  } catch (err: any) {
    ElMessage.error(err?.message || '批量清洗入库失败')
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
  padding: 36px 24px;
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

.etl-highlights {
  margin-top: 16px;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.hl-chip {
  padding: 6px 11px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid var(--border-hairline);
  font-size: 12px;
  color: var(--ink-secondary);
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
.f-dot.red { background: #ef4444; }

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
