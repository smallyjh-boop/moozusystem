<template>
  <ContentWrap>
    <el-steps :active="step" finish-status="success" simple class="mb-16px">
      <el-step title="上传 CSV" />
      <el-step title="预检报告" />
      <el-step title="导入" />
      <el-step title="结果" />
    </el-steps>

    <!-- 1. 上传 -->
    <div v-if="step === 0">
      <el-alert type="info" :closable="false" class="mb-12px">
        <div>
          CSV（UTF-8），第一行为表头，列顺序不限，必填只有「手机号」。支持列：手机号、区号、姓名、等级、储值余额、赠送余额、次卡卡种、次卡剩余次数、次卡到期日、积分（英文列名 mobile / name / level / balance / bonus / cardType / cardTimes / cardExpire / points 亦可）。金额单位为元。
        </div>
        <div class="mt-4px">目标门店 = 当前门店（{{ moozuStore.currentStore?.name || '未选择' }}）：储值期初流水记在该店。</div>
      </el-alert>
      <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
      <template v-else>
        <div class="flex items-center gap-8px mb-8px">
          <input ref="fileInput" type="file" accept=".csv,text/csv" data-testid="import-file" @change="onFile" />
          <el-button link type="primary" @click="downloadTemplate">下载模板</el-button>
        </div>
        <el-input v-model="csvText" type="textarea" :rows="8" placeholder="也可以直接粘贴 CSV 文本" data-testid="import-text" />
        <div class="mt-12px">
          <el-button type="primary" :disabled="!csvText.trim()" :loading="busy" data-testid="import-precheck" @click="precheck">
            预检
          </el-button>
        </div>
      </template>
    </div>

    <!-- 2. 预检报告 -->
    <div v-if="step === 1 && report" data-testid="import-report">
      <ImportCounts :batch="report.batch" />
      <el-alert
        v-if="report.unknownHeaders?.length"
        type="warning"
        :closable="false"
        class="my-8px"
        :title="'未识别的列（将忽略）：' + report.unknownHeaders.join('、')"
      />
      <div class="font-bold mt-12px mb-4px">未通过的行（{{ report.problems.length }}）</div>
      <el-table :data="report.problems" size="small" max-height="320">
        <el-table-column label="行号" prop="rowNo" width="70" />
        <el-table-column label="状态" width="110"><template #default="{ row }">{{ IMPORT_ROW_STATUS[row.status] || row.status }}</template></el-table-column>
        <el-table-column label="手机号" prop="mobileMasked" width="130" />
        <el-table-column label="姓名" prop="nickname" width="100" />
        <el-table-column label="原因" prop="message" />
      </el-table>
      <div class="mt-12px flex gap-8px">
        <el-button @click="cancelBatch">作废，重新上传</el-button>
        <el-button
          type="primary"
          :disabled="!report.batch.validRows"
          :loading="busy"
          data-testid="import-confirm"
          @click="confirmAndRun"
        >
          确认导入 {{ report.batch.validRows }} 行
        </el-button>
      </div>
    </div>

    <!-- 3. 导入中 -->
    <div v-if="step === 2 && batch">
      <el-progress :percentage="progress" :status="batch.status === 'DONE' ? 'success' : undefined" data-testid="import-progress" />
      <div class="text-13px mt-8px">已导入 {{ batch.importedRows }} / {{ batch.validRows }}，失败 {{ batch.failedRows }}</div>
    </div>

    <!-- 4. 结果 -->
    <div v-if="step === 3 && batch" data-testid="import-result">
      <el-result
        :icon="batch.failedRows ? 'warning' : 'success'"
        :title="batch.failedRows ? '导入完成，有失败行' : '导入完成'"
        :sub-title="`导入 ${batch.importedRows} 行，失败 ${batch.failedRows} 行；储值本金 ${fmtMoney(batch.totalPrincipal, batch.currency)}、赠送 ${fmtMoney(batch.totalBonus, batch.currency)}`"
      />
      <el-table v-if="failedRows.length" :data="failedRows" size="small">
        <el-table-column label="行号" prop="rowNo" width="70" />
        <el-table-column label="手机号" prop="mobileMasked" width="130" />
        <el-table-column label="原因" prop="message" />
      </el-table>
      <div class="flex gap-8px mt-12px justify-center">
        <el-button v-if="batch.failedRows" :loading="busy" @click="retryFailed">失败行重试</el-button>
        <el-button type="primary" @click="reset">再导入一份</el-button>
      </div>
    </div>
  </ContentWrap>

  <ContentWrap title="导入批次">
    <el-table :data="batches" size="small" data-testid="import-batches">
      <el-table-column label="文件" prop="fileName" min-width="140" />
      <el-table-column label="状态" width="90"><template #default="{ row }">{{ IMPORT_BATCH_STATUS[row.status] || row.status }}</template></el-table-column>
      <el-table-column label="总行" prop="totalRows" width="70" />
      <el-table-column label="有效" prop="validRows" width="70" />
      <el-table-column label="已导入" prop="importedRows" width="80" />
      <el-table-column label="失败" prop="failedRows" width="70" />
      <el-table-column label="门店" width="120"><template #default="{ row }">{{ storeName(row.targetStoreId) }}</template></el-table-column>
      <el-table-column label="预检时间" width="150"><template #default="{ row }">{{ fmtTime(row.precheckedAtUtc) }}</template></el-table-column>
      <el-table-column label="操作" width="120">
        <template #default="{ row }">
          <el-button link type="primary" @click="openBatch(row)">查看</el-button>
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>
</template>

<script lang="ts" setup>
import { computed, defineComponent, h, onMounted, ref } from 'vue'
import { ElDescriptions, ElDescriptionsItem, ElMessage } from 'element-plus'
import * as MemberApi from '@/api/moozu/member'
import { IMPORT_BATCH_STATUS, IMPORT_ROW_STATUS } from '@/api/moozu/member'
import type { ImportBatchVO, ImportReportVO } from '@/api/moozu/member'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { fmtMoney, fmtTime, runSafe, sameId } from '@/views/moozu/adminHelpers'

defineOptions({ name: 'MemberImport' })

/** 预检计数 */
const ImportCounts = defineComponent({
  props: { batch: { type: Object, required: true } },
  setup(props) {
    return () => {
      const b = props.batch as ImportBatchVO
      const items: [string, any][] = [
        ['总行数', b.totalRows],
        ['可导入', b.validRows],
        ['格式错误', b.errorRows],
        ['文件内重复', b.duplicateRows],
        ['本品牌已存在', b.existingRows],
        ['储值本金合计', fmtMoney(b.totalPrincipal, b.currency)],
        ['赠送合计', fmtMoney(b.totalBonus, b.currency)]
      ]
      return h(ElDescriptions, { column: 4, border: true, size: 'small' }, () =>
        items.map(([label, v]) => h(ElDescriptionsItem, { label }, () => String(v ?? 0)))
      )
    }
  }
})

const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const storeName = (id: any) => (id ? moozuStore.stores.find((s) => sameId(s.id, id))?.name || id : '-')
const step = ref(0)
const busy = ref(false)
const csvText = ref('')
const fileName = ref('import.csv')
const fileInput = ref<HTMLInputElement>()
const report = ref<ImportReportVO>()
const batch = ref<ImportBatchVO>()
const failedRows = ref<any[]>([])
const batches = ref<ImportBatchVO[]>([])
const progress = computed(() =>
  batch.value && batch.value.validRows
    ? Math.min(100, Math.round(((batch.value.importedRows + batch.value.failedRows) / batch.value.validRows) * 100))
    : 0
)

const loadBatches = async () => {
  try {
    batches.value = await MemberApi.getImportBatchList()
  } catch {
    batches.value = []
  }
}

const onFile = (e: Event) => {
  const f = (e.target as HTMLInputElement).files?.[0]
  if (!f) return
  fileName.value = f.name
  const reader = new FileReader()
  reader.onload = () => (csvText.value = String(reader.result || '').replace(/^﻿/, ''))
  reader.readAsText(f, 'utf-8')
}

const downloadTemplate = () => {
  const text = '手机号,姓名,等级,储值余额,赠送余额,次卡卡种,次卡剩余次数,次卡到期日,积分\n13800000000,张三,,100.00,0,,,,200\n'
  const blob = new Blob(['﻿' + text], { type: 'text/csv;charset=utf-8' })
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob)
  a.download = '会员导入模板.csv'
  a.click()
  URL.revokeObjectURL(a.href)
}

const precheck = async () => {
  busy.value = true
  const r = await runSafe(() => MemberApi.precheckImport({ fileName: fileName.value, csvText: csvText.value }))
  busy.value = false
  if (!r) return
  report.value = r
  step.value = 1
  await loadBatches()
}

const cancelBatch = async () => {
  if (report.value) await runSafe(() => MemberApi.cancelImport(report.value!.batch.id), '已作废')
  reset()
}

/** 分批执行（断点续传）：每次 200 行，直到没有待导入的行 */
const runAll = async (batchId: string) => {
  step.value = 2
  for (let i = 0; i < 1000; i++) {
    const b = await runSafe(() => MemberApi.runImport(batchId, 200))
    if (!b) break
    batch.value = b
    if (b.status === 'DONE' || b.importedRows + b.failedRows >= b.validRows) break
  }
  if (batch.value && batch.value.failedRows) {
    failedRows.value = (await runSafe(() => MemberApi.getImportRows(batchId, 'FAILED'))) || []
  } else {
    failedRows.value = []
  }
  step.value = 3
  await loadBatches()
}

const confirmAndRun = async () => {
  if (!report.value) return
  busy.value = true
  const b = await runSafe(() => MemberApi.confirmImport(report.value!.batch.id))
  if (b) {
    batch.value = b
    await runAll(String(b.id))
  }
  busy.value = false
}

const retryFailed = async () => {
  if (!batch.value) return
  busy.value = true
  const b = await runSafe(() => MemberApi.retryFailedImport(batch.value!.id))
  if (b) await runAll(String(b.id))
  busy.value = false
}

const openBatch = async (row: ImportBatchVO) => {
  if (!sameId(row.targetStoreId, storeId.value) && row.status !== 'DONE' && row.status !== 'CANCELLED') {
    ElMessage.warning('该批次的目标门店不是当前门店，继续导入前请在顶栏切换到 ' + storeName(row.targetStoreId))
  }
  const r = await runSafe(() => MemberApi.getImportReport(row.id))
  if (!r) return
  report.value = r
  batch.value = r.batch
  if (r.batch.status === 'PRECHECKED') {
    step.value = 1
  } else if (r.batch.status === 'IMPORTING') {
    if (sameId(r.batch.targetStoreId, storeId.value)) await runAll(String(r.batch.id))
    else step.value = 2
  } else {
    failedRows.value = r.problems.filter((p) => p.status === 'FAILED')
    step.value = 3
  }
}

const reset = () => {
  step.value = 0
  csvText.value = ''
  report.value = undefined
  batch.value = undefined
  failedRows.value = []
  if (fileInput.value) fileInput.value.value = ''
  loadBatches()
}

onMounted(loadBatches)
</script>
