<template>
  <ContentWrap>
    <el-form inline @submit.prevent>
      <el-form-item label="查询方式">
        <el-radio-group v-model="mode" data-testid="order-mode" @change="load">
          <el-radio-button value="day">按营业日</el-radio-button>
          <el-radio-button value="bill">按账单</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <template v-if="mode === 'day'">
        <el-form-item label="营业日">
          <el-date-picker
            v-model="day"
            type="date"
            value-format="YYYY-MM-DD"
            :clearable="false"
            style="width: 150px"
            data-testid="order-day"
            @change="loadDay(1)"
          />
        </el-form-item>
        <el-form-item label="状态">
          <el-select
            v-model="dayStatus"
            clearable
            placeholder="全部"
            style="width: 110px"
            @change="loadDay(1)"
          >
            <el-option label="支付中" value="PAYING" />
            <el-option label="成功" value="SUCCESS" />
            <el-option label="已关闭" value="CLOSED" />
            <el-option label="失败" value="FAILED" />
          </el-select>
        </el-form-item>
        <el-form-item label="通道">
          <el-select
            v-model="dayChannel"
            clearable
            placeholder="全部"
            style="width: 100px"
            @change="loadDay(1)"
          >
            <el-option label="微信" value="WECHAT" />
            <el-option label="支付宝" value="ALIPAY" />
          </el-select>
        </el-form-item>
      </template>
      <el-form-item v-else label="账单">
        <BillPicker v-model="billId" />
      </el-form-item>
      <el-form-item>
        <el-button
          type="primary"
          :disabled="mode === 'bill' && !billId"
          data-testid="order-query"
          @click="load"
          >查询</el-button
        >
      </el-form-item>
      <el-form-item label="支付单号">
        <el-input
          v-model="orderNo"
          clearable
          style="width: 240px"
          @keyup.enter="openDetail(orderNo)"
        />
      </el-form-item>
      <el-form-item>
        <el-button :disabled="!orderNo" @click="openDetail(orderNo)">看详情</el-button>
        <el-button
          type="warning"
          :loading="syncing"
          data-testid="sync-pending"
          @click="doSyncPending"
        >
          同步待支付
        </el-button>
      </el-form-item>
    </el-form>
    <el-alert
      type="info"
      :closable="false"
      class="mb-12px"
      title="同步待支付：主动向通道查询本店所有支付中的支付单、处理中的退款与团购（回调丢失时补单）。收款请在收银台操作。"
    />
    <el-table :data="orders" size="small" data-testid="order-table" empty-text="没有支付单">
      <el-table-column label="支付单号" prop="orderNo" min-width="200" />
      <el-table-column label="账单" min-width="170">
        <template #default="{ row }">{{ row.billId || bizLabel(row) }}</template>
      </el-table-column>
      <el-table-column label="通道" width="80">
        <template #default="{ row }">{{ CHANNEL_LABELS[row.channel] || row.channel }}</template>
      </el-table-column>
      <el-table-column label="方式" width="90">
        <template #default="{ row }">{{ PAY_MODES[row.payMode] || row.payMode }}</template>
      </el-table-column>
      <el-table-column label="金额" width="110">
        <template #default="{ row }">{{ fmtMoney(row.amount, row.currency) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag size="small" :type="statusType(row.status)">{{ statusLabel(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="入账" width="90">
        <template #default="{ row }">{{ statusLabel(row.applyStatus) }}</template>
      </el-table-column>
      <el-table-column label="子商户" prop="subMchId" width="130" />
      <el-table-column label="失败原因" prop="failReason" min-width="140" show-overflow-tooltip />
      <el-table-column label="下单时间" width="160">
        <template #default="{ row }">{{ fmtTime(row.createdAtUtc) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="180" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openDetail(row.orderNo)">详情</el-button>
          <el-button v-if="row.status === 'PAYING'" link type="warning" @click="doSync(row.orderNo)"
            >查询补单</el-button
          >
          <el-button v-if="row.status === 'PAYING'" link type="danger" @click="doClose(row.orderNo)"
            >关单</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <el-pagination
      v-if="mode === 'day' && total > pageSize"
      class="mt-8px"
      layout="total, prev, pager, next"
      :total="total"
      :page-size="pageSize"
      :current-page="pageNo"
      @current-change="loadDay"
    />
  </ContentWrap>

  <el-dialog v-model="detailVisible" title="支付单详情" width="760px">
    <template v-if="detail">
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item label="支付单号">{{ detail.order.orderNo }}</el-descriptions-item>
        <el-descriptions-item label="账单">{{
          detail.order.billId || bizLabel(detail.order)
        }}</el-descriptions-item>
        <el-descriptions-item label="通道 / 方式">
          {{ CHANNEL_LABELS[detail.order.channel] }} /
          {{ PAY_MODES[detail.order.payMode] || detail.order.payMode }}
        </el-descriptions-item>
        <el-descriptions-item label="金额">{{
          fmtMoney(detail.order.amount, detail.order.currency)
        }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{
          statusLabel(detail.order.status)
        }}</el-descriptions-item>
        <el-descriptions-item label="入账">{{
          statusLabel(detail.order.applyStatus)
        }}</el-descriptions-item>
        <el-descriptions-item label="通道流水号">{{
          detail.order.channelTradeNo || '-'
        }}</el-descriptions-item>
        <el-descriptions-item label="成功时间">{{
          fmtTime(detail.order.successAtUtc)
        }}</el-descriptions-item>
        <el-descriptions-item label="回调次数">{{
          detail.order.notifyCount ?? 0
        }}</el-descriptions-item>
        <el-descriptions-item label="自动退款单">{{
          detail.order.autoRefundNo || '-'
        }}</el-descriptions-item>
      </el-descriptions>
      <div class="font-bold my-8px">回调记录</div>
      <el-table :data="detail.notifyLogs" size="small">
        <el-table-column label="时间" width="160">
          <template #default="{ row }">{{ fmtTime(row.receivedAtUtc) }}</template>
        </el-table-column>
        <el-table-column label="验签" width="70">
          <template #default="{ row }">{{ row.verified ? '通过' : '失败' }}</template>
        </el-table-column>
        <el-table-column label="处理结果" prop="result" />
        <el-table-column label="报文摘要" prop="bodySha256" show-overflow-tooltip />
      </el-table>
      <div class="font-bold my-8px">分账</div>
      <el-table :data="detail.profitShares" size="small">
        <el-table-column label="分账单号" prop="shareNo" />
        <el-table-column label="接收方" prop="receiver" />
        <el-table-column label="金额">
          <template #default="{ row }">{{ fmtMoney(row.amount, detail!.order.currency) }}</template>
        </el-table-column>
        <el-table-column label="状态">
          <template #default="{ row }">{{ statusLabel(row.status) }}</template>
        </el-table-column>
      </el-table>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as PayApi from '@/api/moozu/pay'
import type { PayOrderDetailVO, PayOrderVO } from '@/api/moozu/pay'
import { fmtMoney } from '@/views/moozu/common'
import BillPicker from '@/views/moozu/backoffice/BillPicker.vue'
import {
  CHANNEL_LABELS,
  fmtTime,
  statusLabel,
  statusType,
  useStoreDay
} from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'MoozuPayOrder' })

const PAY_MODES: Record<string, string> = { NATIVE: '主扫', MICROPAY: '被扫', JSAPI: '小程序' }

/** 没有账单的收款（预订定金）及其退款状态 */
const bizLabel = (o: PayApi.PayOrderVO) =>
  (o.bizType === 'RSV_DEPOSIT' ? '预订定金' : o.bizType || '-') +
  (o.refundStatus === 'SUCCESS'
    ? '（已退款）'
    : o.refundStatus === 'PROCESSING'
      ? '（退款中）'
      : '')
const billId = ref('')
const orderNo = ref('')
const orders = ref<PayOrderVO[]>([])
const detail = ref<PayOrderDetailVO>()
const detailVisible = ref(false)
const syncing = ref(false)

const mode = ref<'day' | 'bill'>('day')
const day = useStoreDay()
const dayStatus = ref('')
const dayChannel = ref('')
const total = ref(0)
const pageNo = ref(1)
const pageSize = 20

/** 按营业日分页（默认当前营业日） */
const loadDay = async (p = pageNo.value) => {
  pageNo.value = p
  const page = await PayApi.pageOrders({
    businessDate: day.value,
    status: dayStatus.value || undefined,
    channel: dayChannel.value || undefined,
    pageNo: p,
    pageSize
  })
  orders.value = page.list
  total.value = page.total
}

const load = async () => {
  if (mode.value === 'day') {
    await loadDay()
  } else if (billId.value) {
    orders.value = await PayApi.listPayOrdersByBill(billId.value)
  } else {
    orders.value = []
  }
}
watch(billId, () => mode.value === 'bill' && load())
useStorePage(() => mode.value === 'day' && loadDay(1))

const openDetail = async (no: string) => {
  if (!no) return
  detail.value = await PayApi.getPayOrder(no.trim())
  detailVisible.value = true
}

const doSync = async (no: string) => {
  const o = await PayApi.syncPayOrder(no)
  ElMessage.success(`查询结果：${statusLabel(o.status)}`)
  await load()
}

const doClose = async (no: string) => {
  await ElMessageBox.confirm('关闭该支付单？顾客将无法再付款', '关单确认')
  await PayApi.closePayOrder(no)
  ElMessage.success('已关单')
  await load()
}

const doSyncPending = async () => {
  syncing.value = true
  try {
    const r = await PayApi.syncPendingPay()
    ElMessage.success(`已同步：支付单 ${r.orders}、退款 ${r.refunds}、团购 ${r.groupons}`)
    await load()
  } finally {
    syncing.value = false
  }
}
</script>
