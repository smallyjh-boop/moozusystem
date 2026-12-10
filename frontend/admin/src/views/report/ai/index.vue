<template>
  <el-row :gutter="12">
    <el-col :span="7">
      <ContentWrap>
        <div class="flex items-center justify-between mb-8px">
          <span class="font-bold">近 14 天</span>
          <el-button link type="primary" @click="loadList">刷新</el-button>
        </div>
        <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
        <div
          v-for="r in list"
          :key="r.id"
          class="item"
          :class="{ active: r.businessDate === date }"
          @click="pick(r.businessDate)"
        >
          <div class="font-bold">{{ r.businessDate }}</div>
          <div class="text-12px text-gray-500">{{ r.title }}</div>
          <div class="text-12px text-gray-400">推送：{{ statusLabel(r.pushStatus) }}</div>
        </div>
      </ContentWrap>
    </el-col>
    <el-col :span="17">
      <ContentWrap>
        <div class="flex items-center gap-8px mb-12px">
          <el-date-picker
            v-model="date"
            type="date"
            value-format="YYYY-MM-DD"
            :clearable="false"
            style="width: 150px"
            @change="loadOne"
          />
          <el-button type="primary" :loading="busy" data-testid="ai-generate" @click="doGenerate"
            >生成 / 重跑</el-button
          >
          <el-button :disabled="!report" :loading="busy" @click="doPush">推送</el-button>
          <span class="text-12px text-gray-400">需要套餐功能「AI 日报」；当日营业日报先生成</span>
        </div>
        <el-empty v-if="!report" description="该营业日还没有 AI 日报" />
        <div v-else data-testid="ai-report">
          <div class="text-18px font-bold mb-4px">{{ report.title }}</div>
          <div class="text-12px text-gray-500 mb-12px">
            生成器 {{ report.generator }} · {{ fmtTime(report.generatedAtUtc) }} · 推送
            {{ statusLabel(report.pushStatus) }}
            {{ report.pushTarget ? '→ ' + report.pushTarget : '' }}
          </div>
          <div class="whitespace-pre-wrap leading-relaxed">{{ report.content }}</div>
          <template v-for="sec in sections" :key="sec.key">
            <div v-if="sec.items.length" class="mt-12px">
              <div class="font-bold mb-4px">{{ sec.title }}</div>
              <ul class="pl-20px list-disc">
                <li v-for="(t, i) in sec.items" :key="i">{{ t }}</li>
              </ul>
            </div>
          </template>
        </div>
      </ContentWrap>
    </el-col>
  </el-row>
</template>

<script lang="ts" setup>
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import * as AuditApi from '@/api/moozu/audit'
import type { AiDailyReportVO } from '@/api/moozu/audit'
import { fmtTime, statusLabel, todayStr, useStoreDay } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'ReportAi' })

const date = useStoreDay()
const report = ref<AiDailyReportVO | null>(null)
const list = ref<AiDailyReportVO[]>([])
const busy = ref(false)

/** highlights / anomalies / suggestions 存的是 JSON 数组字符串（也兼容按行分隔的纯文本） */
const parseList = (s?: string): string[] => {
  if (!s) return []
  try {
    const v = JSON.parse(s)
    if (Array.isArray(v))
      return v.map((x) => (typeof x === 'string' ? x : x.text || x.title || JSON.stringify(x)))
  } catch {
    /* 纯文本 */
  }
  return s.split('\n').filter((x) => x.trim())
}
const sections = computed(() => [
  { key: 'h', title: '亮点', items: parseList(report.value?.highlights) },
  { key: 'a', title: '异常', items: parseList(report.value?.anomalies) },
  { key: 's', title: '建议', items: parseList(report.value?.suggestions) }
])

const loadOne = async () => {
  report.value = await AuditApi.getAiReport(date.value)
}
const loadList = async () => {
  list.value = (await AuditApi.listAiReports(todayStr(-13), todayStr())).sort((a, b) =>
    b.businessDate.localeCompare(a.businessDate)
  )
}
const { storeId } = useStorePage(() => Promise.all([loadOne(), loadList()]))

const pick = async (d: string) => {
  date.value = d
  await loadOne()
}

const doGenerate = async () => {
  busy.value = true
  try {
    report.value = await AuditApi.generateAiReport(date.value)
    ElMessage.success('AI 日报已生成')
    await loadList()
  } finally {
    busy.value = false
  }
}

const doPush = async () => {
  busy.value = true
  try {
    report.value = await AuditApi.pushAiReport(date.value)
    ElMessage.success('已推送')
    await loadList()
  } finally {
    busy.value = false
  }
}
</script>

<style scoped>
.item {
  padding: 8px 10px;
  margin-bottom: 6px;
  cursor: pointer;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
}

.item.active {
  background: var(--el-color-primary-light-9);
  border-color: var(--el-color-primary);
}
</style>
