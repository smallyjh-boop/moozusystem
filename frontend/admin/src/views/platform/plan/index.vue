<template>
  <ContentWrap>
    <div class="flex items-center justify-between mb-12px">
      <el-text type="info"
        >套餐 = 功能键 + 配额 + 价格。有效功能 = 套餐 ∪ 订阅单开 − 单关；门店数 /
        账号数超配额阻断，包房 / 短信 / AI 超额按量计费。</el-text
      >
      <el-button type="primary" data-testid="plan-add" @click="openEdit()">新增套餐</el-button>
    </div>
    <el-table :data="plans" size="small" data-testid="plan-table">
      <el-table-column label="编码" prop="code" width="100" />
      <el-table-column label="名称" prop="name" width="120" />
      <el-table-column label="功能" min-width="180">
        <template #default="{ row }">
          <el-tag v-for="f in splitFeatures(row.features)" :key="f" size="small" class="mr-4px">{{
            FEATURE_KEYS[f] || f
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="配额（店 / 房 / 账号 / 短信 / AI）" min-width="200">
        <template #default="{ row }">
          {{ q(row.quotaStores) }} / {{ q(row.quotaRooms) }} / {{ q(row.quotaAccounts) }} /
          {{ q(row.quotaSms) }} / {{ q(row.quotaAiCalls) }}
        </template>
      </el-table-column>
      <el-table-column label="月费（基础 + 每店 + 每房）" min-width="200">
        <template #default="{ row }">
          {{ fmtMoney(row.monthlyBasePrice, row.currency) }} +
          {{ fmtMoney(row.monthlyStorePrice, row.currency) }} +
          {{ fmtMoney(row.monthlyRoomPrice, row.currency) }}
        </template>
      </el-table-column>
      <el-table-column label="试用 / 宽限" width="100">
        <template #default="{ row }">{{ row.trialDays }} / {{ row.graceDays }} 天</template>
      </el-table-column>
      <el-table-column label="状态" width="70">
        <template #default="{ row }">{{ row.status === 0 ? '启用' : '停用' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="70">
        <template #default="{ row }">
          <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <el-dialog v-model="form.visible" title="套餐" width="640px">
    <el-form label-width="120px" @submit.prevent>
      <el-row>
        <el-col :span="12"
          ><el-form-item label="编码"><el-input v-model="form.code" /></el-form-item
        ></el-col>
        <el-col :span="12"
          ><el-form-item label="名称"><el-input v-model="form.name" /></el-form-item
        ></el-col>
      </el-row>
      <el-form-item label="功能">
        <el-checkbox-group v-model="form.features">
          <el-checkbox v-for="(v, k) in FEATURE_KEYS" :key="k" :value="k">{{ v }}</el-checkbox>
        </el-checkbox-group>
      </el-form-item>
      <el-row>
        <el-col v-for="k in QUOTAS" :key="k.key" :span="8">
          <el-form-item :label="k.label" label-width="80px">
            <el-input v-model="form[k.key]" placeholder="空 = 不限" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-row>
        <el-col v-for="k in PRICES" :key="k.key" :span="12">
          <el-form-item :label="k.label + '（元）'">
            <el-input v-model="form[k.key]" />
          </el-form-item>
        </el-col>
      </el-row>
      <el-row>
        <el-col :span="8"
          ><el-form-item label="年付收几个月" label-width="110px"
            ><el-input-number
              v-model="form.yearlyMonthsCharged"
              :min="1"
              :max="12"
              size="small" /></el-form-item
        ></el-col>
        <el-col :span="8"
          ><el-form-item label="试用天数" label-width="80px"
            ><el-input-number
              v-model="form.trialDays"
              :min="0"
              :max="365"
              size="small" /></el-form-item
        ></el-col>
        <el-col :span="8"
          ><el-form-item label="宽限天数" label-width="80px"
            ><el-input-number
              v-model="form.graceDays"
              :min="0"
              :max="90"
              size="small" /></el-form-item
        ></el-col>
      </el-row>
      <el-form-item label="状态">
        <el-radio-group v-model="form.status">
          <el-radio :value="0">启用</el-radio>
          <el-radio :value="1">停用</el-radio>
        </el-radio-group>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="form.visible = false">取消</el-button>
      <el-button type="primary" @click="doSave">保存</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import * as PlatformApi from '@/api/moozu/platform'
import { FEATURE_KEYS } from '@/api/moozu/platform'
import type { PlanVO } from '@/api/moozu/platform'
import { fmtMoney, toMinorUnits } from '@/views/moozu/common'

defineOptions({ name: 'PlatformPlan' })

const QUOTAS = [
  { key: 'quotaStores', label: '门店数' },
  { key: 'quotaRooms', label: '包房数' },
  { key: 'quotaAccounts', label: '账号数' },
  { key: 'quotaSms', label: '短信/月' },
  { key: 'quotaAiCalls', label: 'AI 次/月' }
]
const PRICES = [
  { key: 'monthlyBasePrice', label: '月基础费' },
  { key: 'monthlyStorePrice', label: '每店月费' },
  { key: 'monthlyRoomPrice', label: '每房月费' },
  { key: 'monthlyRoomOveragePrice', label: '超额包房/月' },
  { key: 'smsOveragePrice', label: '超额短信/条' },
  { key: 'aiOveragePrice', label: '超额 AI/次' }
]

const plans = ref<PlanVO[]>([])
const form = reactive<Record<string, any>>({ visible: false })

const splitFeatures = (s?: string) => (s || '').split(',').filter(Boolean)
const q = (v?: number | null) => (v === null || v === undefined ? '不限' : v)
const yuan = (v?: number) => fmtMoney(v ?? 0, 'X').replace('X ', '')

const load = async () => {
  plans.value = await PlatformApi.listPlans()
}
onMounted(load)

const openEdit = (p?: PlanVO) => {
  Object.assign(form, {
    visible: true,
    id: p?.id,
    code: p?.code || '',
    name: p?.name || '',
    tenantPackageId: p?.tenantPackageId,
    features: splitFeatures(p?.features),
    yearlyMonthsCharged: p?.yearlyMonthsCharged ?? 10,
    trialDays: p?.trialDays ?? 14,
    graceDays: p?.graceDays ?? 7,
    status: p?.status ?? 0,
    currency: p?.currency || 'CNY'
  })
  for (const k of QUOTAS)
    form[k.key] = p && (p as any)[k.key] != null ? String((p as any)[k.key]) : ''
  for (const k of PRICES) form[k.key] = yuan(p ? (p as any)[k.key] : 0)
}

const doSave = async () => {
  if (!form.code || !form.name) return ElMessage.error('请填写编码和名称')
  const body: Record<string, any> = {
    id: form.id,
    code: form.code,
    name: form.name,
    tenantPackageId: form.tenantPackageId,
    features: form.features,
    currency: form.currency,
    yearlyMonthsCharged: form.yearlyMonthsCharged,
    trialDays: form.trialDays,
    graceDays: form.graceDays,
    status: form.status
  }
  try {
    for (const k of QUOTAS) {
      const v = String(form[k.key] || '').trim()
      if (v && !/^\d+$/.test(v)) throw new Error(k.label + '必须是整数')
      body[k.key] = v ? Number(v) : null
    }
    for (const k of PRICES) body[k.key] = toMinorUnits(form[k.key] || '0')
  } catch (e: any) {
    return ElMessage.error(e.message)
  }
  await PlatformApi.savePlan(body)
  form.visible = false
  ElMessage.success('已保存')
  await load()
}
</script>
