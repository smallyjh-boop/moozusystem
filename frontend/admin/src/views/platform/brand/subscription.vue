<template>
  <ContentWrap>
    <el-tabs v-model="tab">
      <el-tab-pane label="订阅与权益" name="sub">
        <el-empty v-if="!sub" description="本品牌还没有订阅（本地开发默认不受权益限制）" />
        <el-descriptions v-else :column="3" border size="small" data-testid="brand-subscription">
          <el-descriptions-item label="套餐">{{ sub.planCode }}</el-descriptions-item>
          <el-descriptions-item label="周期">{{
            sub.billingCycle === 'YEAR' ? '年付' : '月付'
          }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag size="small" :type="statusType(sub.status)">{{
              statusLabel(sub.status)
            }}</el-tag>
            <span v-if="sub.inTrial" class="ml-4px text-12px">试用中</span>
          </el-descriptions-item>
          <el-descriptions-item label="付费至">{{
            fmtTime(sub.paidUntilUtc)
          }}</el-descriptions-item>
          <el-descriptions-item label="宽限期至">{{
            fmtTime(sub.graceEndUtc)
          }}</el-descriptions-item>
          <el-descriptions-item label="只读生效">{{
            fmtTime(sub.readonlyEffectiveAtUtc)
          }}</el-descriptions-item>
          <el-descriptions-item label="门店（用 / 配）"
            >{{ sub.storeCount ?? '-' }} / {{ sub.storeQuota ?? '不限' }}</el-descriptions-item
          >
          <el-descriptions-item label="包房（用 / 配）"
            >{{ sub.roomCount ?? '-' }} / {{ sub.roomQuota ?? '不限' }}</el-descriptions-item
          >
          <el-descriptions-item label="账号配额">{{
            sub.accountQuota ?? '不限'
          }}</el-descriptions-item>
          <el-descriptions-item label="功能" :span="3">
            <el-tag v-for="f in sub.features" :key="f" size="small" class="mr-4px">{{
              FEATURE_KEYS[f] || f
            }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="AI 用量" :span="3">{{ aiUsageText }}</el-descriptions-item>
        </el-descriptions>
      </el-tab-pane>
      <el-tab-pane label="账单" name="bill">
        <el-table :data="bills" size="small">
          <el-table-column label="账单号" prop="billNo" min-width="170" />
          <el-table-column label="类型" prop="billType" width="90" />
          <el-table-column label="金额" width="110">
            <template #default="{ row }">{{ fmtMoney(row.amount, row.currency) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="80">
            <template #default="{ row }">{{ statusLabel(row.status) }}</template>
          </el-table-column>
          <el-table-column label="到期" width="160">
            <template #default="{ row }">{{ fmtTime(row.dueAtUtc) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="70">
            <template #default="{ row }">
              <el-button link type="primary" @click="viewItems(row.id)">明细</el-button>
            </template>
          </el-table-column>
        </el-table>
        <div class="font-bold mt-12px mb-8px">超额记录</div>
        <el-table :data="overages" size="small">
          <el-table-column label="配额" prop="quotaKey" width="120" />
          <el-table-column label="配额 / 实际" width="120">
            <template #default="{ row }">{{ row.quota }} / {{ row.actual }}</template>
          </el-table-column>
          <el-table-column label="时间" width="160">
            <template #default="{ row }">{{ fmtTime(row.occurredAtUtc) }}</template>
          </el-table-column>
          <el-table-column label="说明" prop="note" />
        </el-table>
      </el-tab-pane>
      <el-tab-pane label="平台代登录" name="imp">
        <el-table :data="imps" size="small">
          <el-table-column label="申请人" prop="requesterName" width="100" />
          <el-table-column label="原因" prop="reason" min-width="160" />
          <el-table-column label="时长" width="70">
            <template #default="{ row }">{{ row.durationMinutes }} 分</template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }">{{ statusLabel(row.status) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="200">
            <template #default="{ row }">
              <template v-if="row.status === 'PENDING'">
                <el-button link type="success" @click="doApprove(row.id, true)">授权</el-button>
                <el-button link type="danger" @click="doApprove(row.id, false)">拒绝</el-button>
              </template>
              <el-button link @click="viewAudit(row.id)">操作审计</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>
  </ContentWrap>

  <el-dialog v-model="itemsVisible" title="账单明细" width="600px">
    <el-table :data="items" size="small">
      <el-table-column label="项目" prop="itemType" width="110" />
      <el-table-column label="说明" prop="description" />
      <el-table-column label="金额" width="100">
        <template #default="{ row }">{{ fmtMoney(row.amount) }}</template>
      </el-table-column>
    </el-table>
  </el-dialog>

  <el-dialog v-model="auditVisible" title="代登录操作审计" width="760px">
    <el-table :data="audits" size="small">
      <el-table-column label="时间" width="160">
        <template #default="{ row }">{{ fmtTime(row.occurredAtUtc) }}</template>
      </el-table-column>
      <el-table-column label="操作人" prop="operatorName" width="90" />
      <el-table-column label="请求" min-width="220">
        <template #default="{ row }">{{ row.httpMethod }} {{ row.path }}</template>
      </el-table-column>
      <el-table-column label="结果" width="120">
        <template #default="{ row }">{{
          row.denied ? '拒绝：' + (row.denyReason || '') : row.resultCode
        }}</template>
      </el-table-column>
      <el-table-column label="IP" prop="clientIp" width="120" />
    </el-table>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import * as PlatformApi from '@/api/moozu/platform'
import { FEATURE_KEYS } from '@/api/moozu/platform'
import type {
  ImpersonationAuditVO,
  ImpersonationVO,
  PlatformBillItemVO,
  PlatformBillVO,
  SubscriptionVO
} from '@/api/moozu/platform'
import { fmtMoney } from '@/views/moozu/common'
import { fmtTime, statusLabel, statusType } from '@/views/moozu/backoffice/labels'

defineOptions({ name: 'BrandSubscription' })

const tab = ref('sub')
const sub = ref<SubscriptionVO | null>(null)
const aiUsage = ref<Record<string, any>>({})
const bills = ref<PlatformBillVO[]>([])
const overages = ref<any[]>([])
const imps = ref<ImpersonationVO[]>([])
const items = ref<PlatformBillItemVO[]>([])
const itemsVisible = ref(false)
const audits = ref<ImpersonationAuditVO[]>([])
const auditVisible = ref(false)

const aiUsageText = computed(
  () =>
    Object.entries(aiUsage.value)
      .map(([k, v]) => `${k}: ${v}`)
      .join('，') || '-'
)

const load = async () => {
  const [s, b, o, i, a] = await Promise.all([
    PlatformApi.getBrandSubscription(),
    PlatformApi.listBrandBills(),
    PlatformApi.listBrandOverages(),
    PlatformApi.listBrandImpersonations(),
    PlatformApi.getBrandAiUsage().catch(() => ({}))
  ])
  sub.value = s
  bills.value = b
  overages.value = o
  imps.value = i
  aiUsage.value = a || {}
}
onMounted(load)

const viewItems = async (id: string) => {
  items.value = await PlatformApi.listBrandBillItems(id)
  itemsVisible.value = true
}
const doApprove = async (id: string, approve: boolean) => {
  await PlatformApi.approveImpersonationBrand({ id, approve })
  ElMessage.success(approve ? '已授权' : '已拒绝')
  await load()
}
const viewAudit = async (id: string) => {
  audits.value = await PlatformApi.listBrandImpersonationAudits(id)
  auditVisible.value = true
}
</script>
