<template>
  <div class="import-page">
    <div class="page-head">
      <div>
        <h1 class="page-title">数据接入</h1>
        <p class="page-sub">上传 POS / 外卖流水 CSV 自动清洗入库，或一键重置 30 天脱敏餐饮门店演示底座</p>
      </div>
    </div>

    <div class="import-grid">
      <!-- 左侧：CSV 上传与智能清洗 -->
      <section class="surface-card">
        <div class="block-header">
          <span class="block-title">POS / 外卖流水 CSV 上传</span>
          <a href="/api/data/template-csv" download class="link-action">下载标准模板</a>
        </div>

        <el-upload
          drag
          :show-file-list="false"
          accept=".csv"
          :before-upload="handleBeforeUpload"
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
            <div class="upload-title">将门店订单 CSV 拖到此处，或 <span>点击选择文件</span></div>
            <div class="upload-tip">
              自动完成 UTF-8 BOM 剥离、异常数量过滤、缺失成本/品名补全、回算毛利并刷新缓存
            </div>
          </div>
        </el-upload>

        <!-- 清洗结果报告 -->
        <div v-if="importReport" class="report-panel">
          <div class="report-head">
            <span>最近一次清洗报告</span>
            <span class="report-file">{{ importReport.fileName }}</span>
          </div>
          <div class="report-grid">
            <div class="r-item">
              <span>扫描总行</span>
              <strong class="num-tabular">{{ importReport.totalRows }}</strong>
            </div>
            <div class="r-item">
              <span>成功入库</span>
              <strong class="num-tabular text-green">{{ importReport.importedRows }}</strong>
            </div>
            <div class="r-item">
              <span>自动修复</span>
              <strong class="num-tabular text-blue">{{ importReport.repairedRows }}</strong>
            </div>
            <div class="r-item">
              <span>过滤脏数据</span>
              <strong class="num-tabular text-red">{{ importReport.skippedRows }}</strong>
            </div>
          </div>
          <ul v-if="importReport.errorSamples?.length" class="err-list">
            <li v-for="(e, i) in importReport.errorSamples" :key="i">{{ e }}</li>
          </ul>
        </div>
      </section>

      <!-- 右侧：内置 30 天脱敏数据集 -->
      <section class="surface-card">
        <div class="block-header">
          <span class="block-title">30 天脱敏门店数据集</span>
          <span class="pill-badge pill-lavender">演示与评测底座</span>
        </div>

        <p class="desc-text">
          执行 <code>init.sql</code> 幂等重建 6 张核心业务表，自动生成贴近真实中小餐饮门店的
          <strong>13 个 SKU 主数据 + 30 天（约 1500~2000 条）脱敏销售流水</strong>：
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
              <strong>异常检测埋点：</strong>内置 2 款低毛利单品（鲜榨橙汁 23.3%、脆皮鸡翅 18.8%）与 1 款滞销单品（提拉米苏），便于实时验证告警扫描与智能备货压减效果。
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
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api } from '../api'

const importReport = ref<any>(null)
const resetting = ref(false)
const demoResult = ref<any>(null)

const handleBeforeUpload = async (file: File): Promise<boolean> => {
  try {
    importReport.value = await api.importCsv(file)
    ElMessage.success(`成功清洗并导入 ${importReport.value.importedRows} 条流水记录`)
  } catch (err: any) {
    ElMessage.error(err.message)
  }
  return false
}

const handleInitDemo = async () => {
  resetting.value = true
  try {
    demoResult.value = await api.initDemoData()
    ElMessage.success('30 天脱敏示例数据重置完成')
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    resetting.value = false
  }
}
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
  grid-template-columns: 1fr 1fr;
  gap: 20px;
}

.clean-upload :deep(.el-upload-dragger) {
  border: 1.5px dashed rgba(99, 102, 241, 0.3);
  border-radius: 16px;
  background: var(--bg-subtle);
  padding: 36px 24px;
  transition: border-color 0.2s ease, background-color 0.2s ease;
}

.clean-upload :deep(.el-upload-dragger:hover) {
  border-color: var(--brand-blue);
  background: rgba(255, 255, 255, 0.7);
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
  max-width: 380px;
  line-height: 1.6;
}

.report-panel {
  margin-top: 18px;
  padding: 16px;
  background: var(--bg-subtle);
  border-radius: 14px;
}

.report-head {
  display: flex;
  justify-content: space-between;
  font-size: 12.5px;
  font-weight: 700;
  color: var(--ink-primary);
  margin-bottom: 12px;
}

.report-file {
  color: var(--ink-muted);
  font-weight: 500;
}

.report-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
}

.r-item {
  background: var(--glass-bg-strong);
  border-radius: 10px;
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.r-item span {
  font-size: 11px;
  color: var(--ink-muted);
}

.r-item strong {
  font-size: 18px;
  font-weight: 800;
  color: var(--ink-primary);
}

.text-green { color: var(--semantic-green-text); }
.text-blue { color: var(--brand-blue); }
.text-red { color: var(--semantic-red-text); }

.err-list {
  margin-top: 10px;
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

.desc-text code {
  font-family: 'JetBrains Mono', monospace;
  font-size: 12px;
  background: var(--bg-subtle);
  padding: 2px 6px;
  border-radius: 6px;
  color: var(--ink-primary);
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

@media (max-width: 1000px) {
  .import-grid {
    grid-template-columns: 1fr;
  }

  .report-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
