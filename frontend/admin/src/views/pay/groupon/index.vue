<template>
  <ContentWrap>
    <el-form inline @submit.prevent>
      <el-form-item label="账单">
        <BillPicker v-model="billId" />
      </el-form-item>
      <el-form-item label="平台">
        <el-radio-group v-model="form.platform">
          <el-radio-button value="MEITUAN">美团</el-radio-button>
          <el-radio-button value="DOUYIN">抖音</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="券码">
        <el-input
          v-model="form.code"
          clearable
          style="width: 200px"
          data-testid="groupon-code"
          @change="coupon = undefined"
        />
      </el-form-item>
      <el-form-item>
        <el-button :disabled="!form.code" data-testid="groupon-prepare" @click="doPrepare"
          >校验</el-button
        >
        <el-button
          type="primary"
          :disabled="!billId || !coupon || coupon.status !== 'VALID'"
          :loading="busy"
          data-testid="groupon-redeem"
          @click="doRedeem"
        >
          核销入账
        </el-button>
      </el-form-item>
    </el-form>
    <el-alert
      v-if="coupon"
      :type="coupon.status === 'VALID' ? 'success' : 'warning'"
      :closable="false"
      class="mb-12px"
      :title="`${coupon.dealName || '团购券'}：${fmtMoney(coupon.amount)}（${coupon.status === 'VALID' ? '可用' : coupon.status}）`"
    />
    <el-alert
      type="info"
      :closable="false"
      class="mb-12px"
      title="核销需要账单在结账中。结账中撤销 = 撤销这笔收款；已结账后撤销 = 退款（原路）。撤销必须填原因。"
    />
    <div class="flex items-center justify-between mb-8px">
      <span class="font-bold">本账单核销记录</span>
      <el-button link type="primary" :disabled="!billId" @click="load">刷新</el-button>
    </div>
    <el-table :data="list" size="small" data-testid="groupon-table" empty-text="选择账单后显示">
      <el-table-column label="平台" width="80">
        <template #default="{ row }">{{ CHANNEL_LABELS[row.platform] || row.platform }}</template>
      </el-table-column>
      <el-table-column label="券码" prop="couponCode" width="160" />
      <el-table-column label="套餐" prop="dealName" min-width="140" />
      <el-table-column label="面值" width="110">
        <template #default="{ row }">{{ fmtMoney(row.amount) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag size="small" :type="statusType(row.status)">{{ statusLabel(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="营业日" prop="businessDate" width="110" />
      <el-table-column label="核销时间" width="160">
        <template #default="{ row }">{{ fmtTime(row.redeemedAtUtc) }}</template>
      </el-table-column>
      <el-table-column label="失败原因" prop="failReason" min-width="120" show-overflow-tooltip />
      <el-table-column label="操作" width="90">
        <template #default="{ row }">
          <el-button v-if="row.status === 'REDEEMED'" link type="danger" @click="doRevoke(row)"
            >撤销</el-button
          >
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <ContentWrap>
    <el-form inline @submit.prevent>
      <el-form-item label="营业日">
        <el-date-picker
          v-model="dayList.date"
          type="date"
          value-format="YYYY-MM-DD"
          :clearable="false"
          style="width: 150px"
          data-testid="groupon-day"
          @change="loadDay(1)"
        />
      </el-form-item>
      <el-form-item label="状态">
        <el-select
          v-model="dayList.status"
          clearable
          placeholder="全部"
          style="width: 110px"
          @change="loadDay(1)"
        >
          <el-option label="核销中" value="REDEEMING" />
          <el-option label="已核销" value="REDEEMED" />
          <el-option label="已撤销" value="REVOKED" />
          <el-option label="失败" value="FAILED" />
        </el-select>
      </el-form-item>
      <el-form-item label="平台">
        <el-select
          v-model="dayList.platform"
          clearable
          placeholder="全部"
          style="width: 100px"
          @change="loadDay(1)"
        >
          <el-option label="美团" value="MEITUAN" />
          <el-option label="抖音" value="DOUYIN" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button data-testid="groupon-day-query" @click="loadDay(1)">查询当日核销</el-button>
      </el-form-item>
    </el-form>
    <el-table
      :data="dayList.rows"
      size="small"
      data-testid="groupon-day-table"
      empty-text="当日没有核销"
    >
      <el-table-column label="账单" min-width="170">
        <template #default="{ row }">
          <el-button link type="primary" @click="billId = String(row.billId)">{{
            row.billId
          }}</el-button>
        </template>
      </el-table-column>
      <el-table-column label="平台" width="80">
        <template #default="{ row }">{{ CHANNEL_LABELS[row.platform] || row.platform }}</template>
      </el-table-column>
      <el-table-column label="券码" prop="couponCode" width="160" />
      <el-table-column label="套餐" prop="dealName" min-width="140" />
      <el-table-column label="面值" width="110">
        <template #default="{ row }">{{ fmtMoney(row.amount) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag size="small" :type="statusType(row.status)">{{ statusLabel(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="核销时间" width="160">
        <template #default="{ row }">{{ fmtTime(row.redeemedAtUtc || row.createdAtUtc) }}</template>
      </el-table-column>
    </el-table>
    <el-pagination
      v-if="dayList.total > dayList.pageSize"
      class="mt-8px"
      layout="total, prev, pager, next"
      :total="dayList.total"
      :page-size="dayList.pageSize"
      :current-page="dayList.pageNo"
      @current-change="loadDay"
    />
  </ContentWrap>
</template>

<script lang="ts" setup>
import { reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as PayApi from '@/api/moozu/pay'
import type { GrouponCouponInfo, GrouponVO } from '@/api/moozu/pay'
import { fmtMoney, IdempotentAction } from '@/views/moozu/common'
import BillPicker from '@/views/moozu/backoffice/BillPicker.vue'
import {
  CHANNEL_LABELS,
  fmtTime,
  statusLabel,
  statusType,
  useStoreDay
} from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'MoozuPayGroupon' })

const actions = new IdempotentAction()
const billId = ref('')
const form = reactive({ platform: 'MEITUAN', code: '' })
const coupon = ref<GrouponCouponInfo>()
const list = ref<GrouponVO[]>([])
const busy = ref(false)

const load = async () => {
  list.value = billId.value ? await PayApi.listGrouponsByBill(billId.value) : []
}
watch(billId, load)

// 当日核销记录（按营业日分页）
const dayList = reactive({
  date: useStoreDay(),
  status: '',
  platform: '',
  rows: [] as GrouponVO[],
  total: 0,
  pageNo: 1,
  pageSize: 20
})
const loadDay = async (pageNo = dayList.pageNo) => {
  dayList.pageNo = pageNo
  const page = await PayApi.pageGroupons({
    businessDate: dayList.date,
    status: dayList.status || undefined,
    platform: dayList.platform || undefined,
    pageNo,
    pageSize: dayList.pageSize
  })
  dayList.rows = page.list
  dayList.total = page.total
}
useStorePage(() => loadDay(1))

const doPrepare = async () => {
  coupon.value = await PayApi.prepareGroupon({ platform: form.platform, code: form.code.trim() })
}

const doRedeem = async () => {
  busy.value = true
  try {
    const slot = `redeem:${billId.value}:${form.platform}:${form.code}`
    const g = await actions.run(slot, (idempotencyKey) =>
      PayApi.redeemGroupon({
        billId: billId.value,
        platform: form.platform,
        code: form.code.trim(),
        idempotencyKey
      })
    )
    ElMessage.success(`已核销 ${fmtMoney(g.amount)}`)
    form.code = ''
    coupon.value = undefined
    await load()
    await loadDay()
  } finally {
    busy.value = false
  }
}

const doRevoke = async (row: GrouponVO) => {
  const { value } = await ElMessageBox.prompt('撤销原因（必填）', `撤销券 ${row.couponCode}`, {
    inputValidator: (v) => !!v && v.trim().length > 0,
    inputErrorMessage: '请填写原因'
  })
  await actions.run('revoke:' + row.id, (idempotencyKey) =>
    PayApi.revokeGroupon({ grouponId: row.id, reason: value.trim(), idempotencyKey })
  )
  ElMessage.success('已撤销')
  await load()
  await loadDay()
}
</script>
