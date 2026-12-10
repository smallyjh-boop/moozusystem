<template>
  <el-row :gutter="12">
    <el-col :span="12">
      <ContentWrap>
        <div class="font-bold mb-8px">小票模板</div>
        <el-radio-group v-model="type" class="mb-8px" @change="pickTemplate">
          <el-radio-button v-for="(v, k) in TEMPLATE_TYPES" :key="k" :value="k">{{
            v
          }}</el-radio-button>
        </el-radio-group>
        <div class="text-12px text-gray-500 mb-4px">
          {{ current?.custom ? '本店已自定义' : '使用系统默认模板' }}；变量写法见默认模板（如
          {{ '${storeName}' }}），最长 4000 字。
        </div>
        <el-input
          v-model="content"
          type="textarea"
          :rows="16"
          class="font-mono"
          data-testid="print-template"
        />
        <el-button type="primary" class="mt-8px" @click="doSaveTemplate">保存模板</el-button>
      </ContentWrap>
    </el-col>
    <el-col :span="12">
      <ContentWrap>
        <div class="font-bold mb-8px">打印预览</div>
        <el-form inline @submit.prevent>
          <el-form-item v-if="type !== 'SHIFT'" label="账单">
            <BillPicker v-model="refId" />
          </el-form-item>
          <el-form-item v-else label="班次编号">
            <el-input v-model="refId" style="width: 200px" />
          </el-form-item>
          <el-form-item>
            <el-button :disabled="!refId" data-testid="print-preview" @click="doPreview"
              >预览</el-button
            >
            <el-button type="primary" :disabled="!refId" @click="doPrint">打印</el-button>
          </el-form-item>
        </el-form>
        <div v-if="rendered" class="receipt" data-testid="print-receipt">
          <div v-for="(l, i) in rendered.lines" :key="i" class="whitespace-pre">{{ l || ' ' }}</div>
        </div>
        <el-alert
          v-if="job"
          class="mt-8px"
          :closable="false"
          :type="job.status === 'DONE' ? 'success' : 'info'"
          :title="`打印任务 ${job.id}：${statusLabel(job.status)}${job.deviceId ? '（打印机 ' + job.deviceId + '）' : '（本店没有在线打印机，只生成预览任务）'}`"
        >
          <el-button v-if="job.deviceId" link type="primary" @click="refreshJob"
            >刷新状态</el-button
          >
          <el-button
            v-if="job.deviceId && job.status !== 'DONE'"
            link
            type="warning"
            @click="doResend"
            >重发</el-button
          >
        </el-alert>
      </ContentWrap>
    </el-col>
  </el-row>
</template>

<script lang="ts" setup>
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import * as PayApi from '@/api/moozu/pay'
import type { PrintJobVO, PrintRenderedVO, PrintTemplateVO } from '@/api/moozu/pay'
import BillPicker from '@/views/moozu/backoffice/BillPicker.vue'
import { statusLabel } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'MoozuPayPrint' })

const TEMPLATE_TYPES: Record<string, string> = {
  SETTLE_BILL: '结账单',
  RECEIPT: '收款小票',
  SHIFT: '交班单'
}

const templates = ref<PrintTemplateVO[]>([])
const type = ref('SETTLE_BILL')
const current = ref<PrintTemplateVO>()
const content = ref('')
const refId = ref('')
const rendered = ref<PrintRenderedVO>()
const job = ref<PrintJobVO>()

const pickTemplate = () => {
  current.value = templates.value.find((t) => t.templateType === type.value)
  content.value = current.value?.content || ''
  rendered.value = undefined
  refId.value = ''
}

const load = async () => {
  templates.value = await PayApi.listPrintTemplates()
  pickTemplate()
}
useStorePage(load)

const doSaveTemplate = async () => {
  await PayApi.savePrintTemplate({ templateType: type.value, content: content.value })
  ElMessage.success('模板已保存')
  await load()
}

const doPreview = async () => {
  rendered.value = await PayApi.previewPrint(type.value, refId.value)
}

const doPrint = async () => {
  job.value = await PayApi.printReceipt({ templateType: type.value, refId: refId.value })
  if (!rendered.value) await doPreview()
}

const refreshJob = async () => {
  if (job.value) job.value = await PayApi.getPrintJob(job.value.id)
}

const doResend = async () => {
  if (job.value) job.value = await PayApi.resendPrint(job.value.id)
}
</script>

<style scoped>
.receipt {
  width: 320px;
  padding: 12px 16px;
  font-family: monospace;
  font-size: 13px;
  line-height: 1.5;
  background: #fffef5;
  border: 1px dashed var(--el-border-color);
}
</style>
