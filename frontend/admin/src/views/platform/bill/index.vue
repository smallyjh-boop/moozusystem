<template>
  <ContentWrap>
    <el-form inline @submit.prevent>
      <el-form-item label="品牌">
        <el-select
          v-model="brandTenantId"
          clearable
          filterable
          placeholder="全部"
          style="width: 200px"
          @change="load"
        >
          <el-option v-for="t in tenants" :key="t.id" :value="String(t.id)" :label="t.name" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button @click="load">查询</el-button>
        <el-button type="warning" :loading="running" @click="doRunCycle">运行出账周期</el-button>
      </el-form-item>
    </el-form>
    <el-table :data="bills" size="small" data-testid="platform-bill-table">
      <el-table-column label="账单号" prop="billNo" min-width="170" />
      <el-table-column label="品牌" width="120">
        <template #default="{ row }">{{ tenantName(row.brandTenantId) }}</template>
      </el-table-column>
      <el-table-column label="类型" prop="billType" width="90" />
      <el-table-column label="周期" min-width="200">
        <template #default="{ row }"
          >{{ fmtTime(row.periodStartUtc).slice(0, 10) }} ~
          {{ fmtTime(row.periodEndUtc).slice(0, 10) }}</template
        >
      </el-table-column>
      <el-table-column label="金额" width="110">
        <template #default="{ row }">{{ fmtMoney(row.amount, row.currency) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <el-tag size="small" :type="statusType(row.status)">{{ statusLabel(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="到期" width="110">
        <template #default="{ row }">{{ fmtTime(row.dueAtUtc).slice(0, 10) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="130">
        <template #default="{ row }">
          <el-button link type="primary" @click="viewItems(row)">明细</el-button>
          <el-button v-if="row.status === 'UNPAID'" link type="success" @click="doPay(row)"
            >登记付款</el-button
          >
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <el-dialog v-model="itemsVisible" title="账单明细" width="640px">
    <el-table :data="items" size="small">
      <el-table-column label="项目" prop="itemType" width="120" />
      <el-table-column label="说明" prop="description" min-width="200" />
      <el-table-column label="数量" prop="quantity" width="70" />
      <el-table-column label="单价" width="100">
        <template #default="{ row }">{{ fmtMoney(row.unitPrice) }}</template>
      </el-table-column>
      <el-table-column label="金额" width="100">
        <template #default="{ row }">{{ fmtMoney(row.amount) }}</template>
      </el-table-column>
    </el-table>
  </el-dialog>
</template>

<script lang="ts" setup>
import { onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as PlatformApi from '@/api/moozu/platform'
import type { PlatformBillItemVO, PlatformBillVO } from '@/api/moozu/platform'
import { fmtMoney } from '@/views/moozu/common'
import { fmtTime, statusLabel, statusType } from '@/views/moozu/backoffice/labels'

defineOptions({ name: 'PlatformBill' })

const route = useRoute()
const brandTenantId = ref(route.query.brandTenantId ? String(route.query.brandTenantId) : '')
const tenants = ref<{ id: string; name: string }[]>([])
const bills = ref<PlatformBillVO[]>([])
const items = ref<PlatformBillItemVO[]>([])
const itemsVisible = ref(false)
const running = ref(false)

const tenantName = (id: string) =>
  tenants.value.find((t) => String(t.id) === String(id))?.name || id

const load = async () => {
  bills.value = await PlatformApi.listPlatformBills(brandTenantId.value)
}
onMounted(async () => {
  tenants.value = await PlatformApi.getTenantList()
  await load()
})

const viewItems = async (b: PlatformBillVO) => {
  items.value = await PlatformApi.listPlatformBillItems(b.id)
  itemsVisible.value = true
}

const doPay = async (b: PlatformBillVO) => {
  const { value } = await ElMessageBox.prompt(
    `登记 ${b.billNo} 已付款 ${fmtMoney(b.amount, b.currency)}，付款凭证号`,
    '登记付款'
  )
  await PlatformApi.payPlatformBill({ billId: b.id, payRef: value || undefined })
  ElMessage.success('已登记付款，订阅已顺延')
  await load()
}

const doRunCycle = async () => {
  running.value = true
  try {
    const r = await PlatformApi.runBillingCycle()
    ElMessage.success(
      `订阅 ${r.subscriptions}，出账 ${r.billsGenerated}，状态变化 ${r.statusChanged}`
    )
    await load()
  } finally {
    running.value = false
  }
}
</script>
