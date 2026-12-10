<template>
  <ContentWrap>
    <div class="flex items-center gap-8px mb-12px">
      <el-button @click="load">刷新</el-button>
      <el-button type="primary" class="ml-auto" data-testid="sub-open" @click="openNew"
        >开通订阅</el-button
      >
    </div>
    <el-table :data="subs" size="small" data-testid="sub-table">
      <el-table-column label="品牌" prop="brandName" min-width="120" />
      <el-table-column label="套餐" prop="planCode" width="90" />
      <el-table-column label="周期" width="70">
        <template #default="{ row }">{{ row.billingCycle === 'YEAR' ? '年付' : '月付' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag size="small" :type="statusType(row.status)">{{ statusLabel(row.status) }}</el-tag>
          <span v-if="row.inTrial" class="text-12px text-gray-500">试用</span>
        </template>
      </el-table-column>
      <el-table-column label="付费至" width="150">
        <template #default="{ row }">{{ fmtTime(row.paidUntilUtc) }}</template>
      </el-table-column>
      <el-table-column label="门店（用/配）" width="100">
        <template #default="{ row }"
          >{{ row.storeCount ?? '-' }} / {{ row.storeQuota ?? '不限' }}</template
        >
      </el-table-column>
      <el-table-column label="包房（用/配）" width="100">
        <template #default="{ row }"
          >{{ row.roomCount ?? '-' }} / {{ row.roomQuota ?? '不限' }}</template
        >
      </el-table-column>
      <el-table-column label="有效功能" min-width="160">
        <template #default="{ row }">
          <el-tag v-for="f in row.features" :key="f" size="small" class="mr-4px">{{
            FEATURE_KEYS[f] || f
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="200" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openQty(row)">调配额</el-button>
          <el-button link type="primary" @click="openFeatures(row)">单开 / 单关</el-button>
          <el-button link @click="goBills(row)">账单</el-button>
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <el-dialog v-model="nw.visible" title="开通订阅" width="460px">
    <el-form label-width="100px" @submit.prevent>
      <el-form-item label="品牌（租户）">
        <el-select v-model="nw.brandTenantId" filterable>
          <el-option v-for="t in tenants" :key="t.id" :value="String(t.id)" :label="t.name" />
        </el-select>
      </el-form-item>
      <el-form-item label="套餐">
        <el-select v-model="nw.planId">
          <el-option v-for="p in plans" :key="p.id" :value="String(p.id)" :label="p.name" />
        </el-select>
      </el-form-item>
      <el-form-item label="周期">
        <el-radio-group v-model="nw.billingCycle">
          <el-radio value="MONTH">月付</el-radio>
          <el-radio value="YEAR">年付</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="试用"><el-switch v-model="nw.trial" /></el-form-item>
      <el-form-item label="首期已付"><el-switch v-model="nw.markFirstBillPaid" /></el-form-item>
      <el-form-item v-if="nw.markFirstBillPaid" label="付款凭证"
        ><el-input v-model="nw.payRef"
      /></el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="nw.visible = false">取消</el-button>
      <el-button type="primary" @click="doOpen">开通</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="qty.visible" title="调整配额（中途增减按天折算）" width="420px">
    <el-form label-width="90px" @submit.prevent>
      <el-form-item v-for="k in QTY_KEYS" :key="k.key" :label="k.label">
        <el-input v-model="qty[k.key]" placeholder="留空不改" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="qty.visible = false">取消</el-button>
      <el-button type="primary" @click="doQty">保存</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="feat.visible" title="功能单开 / 单关" width="460px">
    <el-form label-width="80px" @submit.prevent>
      <el-form-item label="单开">
        <el-checkbox-group v-model="feat.extra">
          <el-checkbox v-for="(v, k) in FEATURE_KEYS" :key="k" :value="k">{{ v }}</el-checkbox>
        </el-checkbox-group>
      </el-form-item>
      <el-form-item label="单关">
        <el-checkbox-group v-model="feat.disabled">
          <el-checkbox v-for="(v, k) in FEATURE_KEYS" :key="k" :value="k">{{ v }}</el-checkbox>
        </el-checkbox-group>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="feat.visible = false">取消</el-button>
      <el-button type="primary" @click="doFeatures">保存</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import * as PlatformApi from '@/api/moozu/platform'
import { FEATURE_KEYS } from '@/api/moozu/platform'
import type { PlanVO, SubscriptionVO } from '@/api/moozu/platform'
import { fmtTime, statusLabel, statusType } from '@/views/moozu/backoffice/labels'

defineOptions({ name: 'PlatformSubscription' })

const QTY_KEYS = [
  { key: 'storeQuota', label: '门店数' },
  { key: 'roomQuota', label: '包房数' },
  { key: 'accountQuota', label: '账号数' },
  { key: 'smsQuota', label: '短信' },
  { key: 'aiQuota', label: 'AI 次数' }
]

const router = useRouter()
const subs = ref<SubscriptionVO[]>([])
const plans = ref<PlanVO[]>([])
const tenants = ref<{ id: string; name: string }[]>([])
const nw = reactive({
  visible: false,
  brandTenantId: '',
  planId: '',
  billingCycle: 'MONTH',
  trial: true,
  markFirstBillPaid: false,
  payRef: ''
})
const qty = reactive<Record<string, any>>({ visible: false })
const feat = reactive({
  visible: false,
  subscriptionId: '',
  extra: [] as string[],
  disabled: [] as string[]
})

const load = async () => {
  subs.value = await PlatformApi.listSubscriptions()
}
onMounted(load)

const openNew = async () => {
  const [p, t] = await Promise.all([PlatformApi.listPlans(), PlatformApi.getTenantList()])
  plans.value = p.filter((x) => x.status === 0)
  tenants.value = t.filter((x) => !subs.value.some((s) => String(s.brandTenantId) === String(x.id)))
  Object.assign(nw, {
    visible: true,
    brandTenantId: '',
    planId: '',
    billingCycle: 'MONTH',
    trial: true,
    markFirstBillPaid: false,
    payRef: ''
  })
}
const doOpen = async () => {
  if (!nw.brandTenantId || !nw.planId) return ElMessage.error('请选择品牌和套餐')
  await PlatformApi.openSubscription({
    brandTenantId: nw.brandTenantId,
    planId: nw.planId,
    billingCycle: nw.billingCycle,
    trial: nw.trial,
    markFirstBillPaid: nw.markFirstBillPaid,
    payRef: nw.payRef || undefined
  })
  nw.visible = false
  ElMessage.success('已开通')
  await load()
}

const openQty = (s: SubscriptionVO) => {
  qty.visible = true
  qty.subscriptionId = s.id
  for (const k of QTY_KEYS) qty[k.key] = (s as any)[k.key] != null ? String((s as any)[k.key]) : ''
}
const doQty = async () => {
  const body: Record<string, any> = { subscriptionId: qty.subscriptionId }
  for (const k of QTY_KEYS) {
    const v = String(qty[k.key] || '').trim()
    if (v && !/^\d+$/.test(v)) return ElMessage.error(k.label + '必须是整数')
    if (v) body[k.key] = Number(v)
  }
  await PlatformApi.changeSubscriptionQuantity(body as any)
  qty.visible = false
  ElMessage.success('已调整（差额进入待入账）')
  await load()
}

const openFeatures = (s: SubscriptionVO) =>
  Object.assign(feat, { visible: true, subscriptionId: s.id, extra: [], disabled: [] })
const doFeatures = async () => {
  await PlatformApi.setSubscriptionFeatures({
    subscriptionId: feat.subscriptionId,
    extraFeatures: feat.extra,
    disabledFeatures: feat.disabled
  })
  feat.visible = false
  ElMessage.success('已保存')
  await load()
}

const goBills = (s: SubscriptionVO) =>
  router.push({ path: '/platform/bill', query: { brandTenantId: String(s.brandTenantId) } })
</script>
