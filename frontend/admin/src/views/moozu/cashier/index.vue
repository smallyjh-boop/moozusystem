<template>
  <el-row :gutter="12">
    <!-- 左：在台会话 -->
    <el-col :span="6">
      <ContentWrap>
        <div class="flex items-center justify-between mb-8px">
          <span class="font-bold">在台会话</span>
          <el-button link type="primary" @click="loadSessions">刷新</el-button>
        </div>
        <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
        <el-empty v-else-if="sessions.length === 0" description="没有在台会话" />
        <div
          v-for="s in sessions"
          :key="s.sessionId"
          class="moozu-session"
          :class="{ active: String(s.sessionId) === String(sessionId) }"
          :data-testid="'session-' + s.roomNo"
          @click="select(s.sessionId!)"
        >
          <div class="flex justify-between">
            <span class="font-bold"
              >{{ s.roomNo
              }}{{ s.mergedRooms.length ? ' + ' + s.mergedRooms.join('、') : '' }}</span
            >
            <el-tag size="small" :type="s.sessionStatus === 'SETTLING' ? 'warning' : 'primary'">
              {{ s.sessionStatus === 'SETTLING' ? '结账中' : '消费中' }}
            </el-tag>
          </div>
          <div class="text-12px text-gray-500">
            {{ fmtMinutes(s.openMinutes) }} · 预估 {{ fmtMoney(s.estimatedDue, s.currency) }}
          </div>
        </div>
      </ContentWrap>
    </el-col>

    <!-- 右：账单 -->
    <el-col :span="18">
      <ContentWrap>
        <el-empty v-if="!detail" description="从左侧选择会话" />
        <template v-else>
          <div class="flex flex-wrap items-center gap-12px mb-12px">
            <span class="text-18px font-bold">{{ roomNos }}</span>
            <el-tag :type="billStatusType" data-testid="bill-status">{{ billStatusLabel }}</el-tag>
            <span class="text-gray-500 text-13px"
              >会话 {{ detail.session.id }} · {{ detail.session.guestCount }} 人</span
            >
            <div class="ml-auto flex gap-8px">
              <el-button
                v-if="bill.status === 'OPEN'"
                type="primary"
                :loading="busy"
                data-testid="start-settle"
                @click="doStartSettle"
              >
                开始结账
              </el-button>
              <el-button
                v-if="bill.status === 'SETTLING' && nothingCollected"
                :loading="busy"
                data-testid="cancel-settle"
                @click="doCancelSettle"
              >
                取消结账
              </el-button>
            </div>
          </div>
          <el-alert
            v-if="route.query.settle && bill.status === 'OPEN'"
            type="info"
            :closable="false"
            class="mb-12px"
            title="核对明细后点「开始结账」：系统追加房费 / 折扣 / 低消补足并冻结应收，之后不能再加单"
          />

          <!-- 明细 -->
          <el-table :data="detail.items" size="small" data-testid="bill-items">
            <el-table-column label="#" prop="seq" width="50" />
            <el-table-column label="类型" width="110">
              <template #default="{ row }">{{ ITEM_TYPES[row.itemType] || row.itemType }}</template>
            </el-table-column>
            <el-table-column label="名称" min-width="200">
              <template #default="{ row }">
                <span :class="{ 'line-through text-gray-400': voidedIds.has(String(row.id)) }">{{
                  row.name
                }}</span>
              </template>
            </el-table-column>
            <el-table-column label="数量" prop="quantity" width="70" />
            <el-table-column label="单价" width="110">
              <template #default="{ row }">{{ fmtMoney(row.unitPrice, bill.currency) }}</template>
            </el-table-column>
            <el-table-column label="金额" width="120">
              <template #default="{ row }">
                <span :class="{ 'text-red-500': row.amount < 0 }">{{
                  fmtMoney(row.amount, bill.currency)
                }}</span>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="80">
              <template #default="{ row }">
                <el-button
                  v-if="canVoid(row)"
                  link
                  type="danger"
                  :data-testid="'void-' + row.seq"
                  @click="doVoid(row)"
                >
                  冲销
                </el-button>
                <el-button
                  v-if="canRevokeBenefit(row)"
                  link
                  type="warning"
                  :data-testid="'revoke-benefit-' + row.seq"
                  @click="doRevokeBenefit(row)"
                >
                  撤销
                </el-button>
              </template>
            </el-table-column>
          </el-table>

          <!-- 加单（消费中） -->
          <div v-if="bill.status === 'OPEN'" class="flex flex-wrap items-center gap-8px mt-12px">
            <el-select v-model="item.itemType" style="width: 130px">
              <el-option value="PRODUCT" label="商品" />
              <el-option value="SERVICE" label="服务/技师钟" />
              <el-option value="ADJUST" label="调整" />
            </el-select>
            <el-input
              v-model="item.name"
              placeholder="名称"
              style="width: 160px"
              data-testid="cashier-item-name"
            />
            <el-input-number v-model="item.quantity" :min="1" :max="999" />
            <el-input
              v-model="item.unitPrice"
              placeholder="单价（元）"
              style="width: 120px"
              data-testid="cashier-item-price"
            />
            <el-button :loading="busy" data-testid="cashier-add-item" @click="doAddItem"
              >加单</el-button
            >
          </div>

          <!-- 金额汇总 -->
          <el-descriptions :column="4" border class="mt-16px" data-testid="bill-summary">
            <el-descriptions-item label="明细合计">{{
              fmtMoney(itemsTotal, bill.currency)
            }}</el-descriptions-item>
            <el-descriptions-item label="应收">
              <span data-testid="amount-due">{{
                bill.status === 'OPEN' ? '结账时计算' : fmtMoney(bill.amountDue, bill.currency)
              }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="已收">{{
              fmtMoney(bill.paidAmount, bill.currency)
            }}</el-descriptions-item>
            <el-descriptions-item label="未收">
              <span class="text-red-500 font-bold" data-testid="amount-remaining">
                {{ bill.status === 'OPEN' ? '-' : fmtMoney(remaining, bill.currency) }}
              </span>
            </el-descriptions-item>
          </el-descriptions>

          <!-- 收款（结账中，可多笔） -->
          <div v-if="bill.status === 'SETTLING'" class="mt-16px">
            <BenefitPanel
              v-if="nothingCollected"
              :session-id="String(detail.session.id)"
              :items="detail.items"
              :voided-ids="voidedIds"
              @changed="reloadAll"
            />
            <div class="font-bold mb-8px">收款</div>
            <el-radio-group v-model="pay.method" class="mb-8px" data-testid="pay-method">
              <el-radio-button value="CASH">现金</el-radio-button>
              <el-radio-button value="STORED_VALUE">储值</el-radio-button>
              <el-radio-button value="WECHAT">微信</el-radio-button>
              <el-radio-button value="ALIPAY">支付宝</el-radio-button>
              <el-radio-button value="GROUPON">团购券</el-radio-button>
              <el-radio-button value="CORP">企业挂账</el-radio-button>
            </el-radio-group>
            <el-form
              v-if="pay.method === 'CASH' || pay.method === 'STORED_VALUE'"
              inline
              @submit.prevent
            >
              <el-form-item v-if="pay.method === 'STORED_VALUE'" label="会员编号">
                <el-input v-model="pay.memberId" style="width: 160px" @change="loadSvAccount" />
                <span v-if="svAccount" class="ml-8px text-13px text-gray-500">
                  余额
                  {{
                    fmtMoney(
                      svAccount.principalBalance + svAccount.bonusBalance,
                      svAccount.currency
                    )
                  }}
                </span>
              </el-form-item>
              <el-form-item label="金额（元）">
                <el-input v-model="pay.amount" style="width: 140px" data-testid="pay-amount" />
              </el-form-item>
              <el-form-item>
                <el-button type="success" :loading="busy" data-testid="pay-confirm" @click="doPay"
                  >确认收款</el-button
                >
              </el-form-item>
            </el-form>
            <ChannelPay
              v-else-if="pay.method === 'WECHAT' || pay.method === 'ALIPAY'"
              :key="pay.method + bill.id"
              :channel="pay.method"
              :bill-id="String(bill.id)"
              :remaining="remaining"
              @paid="reloadAll"
            />
            <GrouponPay
              v-else-if="pay.method === 'GROUPON'"
              :bill-id="String(bill.id)"
              :remaining="remaining"
              @paid="reloadAll"
            />
            <CorpPay
              v-else-if="pay.method === 'CORP'"
              :bill-id="String(bill.id)"
              :remaining="remaining"
              @paid="reloadAll"
            />
          </div>
          <el-result
            v-if="bill.status === 'PAID'"
            icon="success"
            title="已结清"
            :sub-title="`实收 ${fmtMoney(bill.paidAmount, bill.currency)}`"
            data-testid="bill-paid"
          >
            <template #extra>
              <el-button data-testid="go-refund" @click="goRefund">退款</el-button>
              <el-button @click="openReceipt">打印预览</el-button>
            </template>
          </el-result>

          <!-- 收款记录 -->
          <div v-if="detail.payments.length" class="mt-12px">
            <div class="font-bold mb-8px">收款记录</div>
            <el-table :data="detail.payments" size="small">
              <el-table-column label="方式" width="100">
                <template #default="{ row }">{{ PAY_METHODS[row.method] || row.method }}</template>
              </el-table-column>
              <el-table-column label="金额" width="140">
                <template #default="{ row }">{{ fmtMoney(row.amount, bill.currency) }}</template>
              </el-table-column>
              <el-table-column label="状态" prop="status" width="100" />
              <el-table-column label="时间" width="170">
                <template #default="{ row }">{{ fmtTime(row.paidAtUtc) }}</template>
              </el-table-column>
            </el-table>
          </div>
        </template>
      </ContentWrap>
    </el-col>
  </el-row>

  <el-dialog v-model="receipt.visible" :title="receipt.data?.title || '打印预览'" width="380px">
    <div class="moozu-receipt" data-testid="cashier-receipt">
      <div v-for="(l, i) in receipt.data?.lines || []" :key="i" class="whitespace-pre">{{
        l || ' '
      }}</div>
    </div>
    <template #footer>
      <el-button @click="receipt.visible = false">关闭</el-button>
      <el-button type="primary" @click="doPrintReceipt">打印</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as Api from '@/api/moozu'
import type { BillItemVO, RoomStatusVO, SessionDetailVO } from '@/api/moozu'
import * as BenefitApi from '@/api/moozu/benefit'
import * as PayApi from '@/api/moozu/pay'
import type { PrintRenderedVO } from '@/api/moozu/pay'
import { useMoozuStore } from '@/store/modules/moozuStore'
import {
  ITEM_TYPES,
  PAY_METHODS,
  fmtMinutes,
  fmtMoney,
  toMinorUnits,
  IdempotentAction
} from '../common'
import { fmtTime } from '../backoffice/labels'
import BenefitPanel from './BenefitPanel.vue'
import ChannelPay from './ChannelPay.vue'
import CorpPay from './CorpPay.vue'
import GrouponPay from './GrouponPay.vue'

defineOptions({ name: 'MoozuCashier' })

/**
 * 收银台：选会话 → 明细（冲销、房费、低消补足）→ 开始结账 →（会员次卡 / 券 / 积分抵扣）→ 多笔收款
 * （现金 / 储值 / 微信支付宝扫码 / 团购券 / 企业挂账）→ 结清；可取消结账；结清后可退款、打印预览。
 * 所有写请求都带幂等键：同一操作失败重试（含网络超时自动重试）复用同一个键，成功后才换新键，避免重复收款。
 */
const route = useRoute()
const router = useRouter()
const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const actions = new IdempotentAction()
const rooms = ref<RoomStatusVO[]>([])
const sessionId = ref<string>()
const detail = ref<SessionDetailVO>()
const busy = ref(false)
const item = reactive({ itemType: 'PRODUCT', name: '', quantity: 1, unitPrice: '' })
const pay = reactive({ method: 'CASH', amount: '', memberId: '' })
const svAccount = ref<any>()

/** 每个结账会话一行；并房的包房挂在目标会话下 */
const sessions = computed(() => {
  const list: (RoomStatusVO & { mergedRooms: string[] })[] = []
  for (const r of rooms.value) {
    if (r.sessionId && String(r.sessionId) === String(r.occupyingSessionId)) {
      list.push({ ...r, mergedRooms: [] })
    }
  }
  for (const r of rooms.value) {
    if (r.sessionId && String(r.sessionId) !== String(r.occupyingSessionId)) {
      list.find((s) => String(s.sessionId) === String(r.sessionId))?.mergedRooms.push(r.roomNo)
    }
  }
  return list
})
const bill = computed(() => detail.value!.bill)
const roomNos = computed(() => {
  const ids = new Set((detail.value?.occupancies || []).map((o) => String(o.roomId)))
  const names = rooms.value.filter((r) => ids.has(String(r.roomId))).map((r) => r.roomNo)
  const s = sessions.value.find((x) => String(x.sessionId) === String(sessionId.value))
  return [...new Set([...(s ? [s.roomNo, ...s.mergedRooms] : []), ...names])].join(' + ') || '会话'
})
const voidedIds = computed(
  () =>
    new Set(
      (detail.value?.items || [])
        .filter((i) => i.reversesItemId)
        .map((i) => String(i.reversesItemId))
    )
)
const itemsTotal = computed(() => (detail.value?.items || []).reduce((sum, i) => sum + i.amount, 0))
const remaining = computed(() => (detail.value ? bill.value.amountDue - bill.value.paidAmount : 0))
/** 还没真正收款：只有系统自动抵上的预订定金不算（用券、取消结账时后端会自动撤回再重抵） */
const nothingCollected = computed(
  () =>
    (detail.value?.payments || [])
      .filter((p) => p.method !== 'RSV_DEPOSIT')
      .reduce((sum, p) => sum + p.amount, 0) === 0
)
const billStatusLabel = computed(
  () =>
    ({ OPEN: '消费中', SETTLING: '结账中', PAID: '已结清', MERGED: '已并房', CANCELLED: '已取消' })[
      bill.value.status
    ] || bill.value.status
)
const billStatusType = computed(() =>
  bill.value.status === 'PAID'
    ? 'success'
    : bill.value.status === 'SETTLING'
      ? 'warning'
      : 'primary'
)

const BENEFIT_TYPES = ['CARD', 'COUPON', 'POINTS']
const canRevokeBenefit = (row: BillItemVO) =>
  bill.value.status === 'SETTLING' &&
  nothingCollected.value &&
  BENEFIT_TYPES.includes(row.itemType) &&
  !voidedIds.value.has(String(row.id))

const canVoid = (row: BillItemVO) =>
  bill.value.status === 'OPEN' &&
  ['PRODUCT', 'SERVICE', 'ADJUST'].includes(row.itemType) &&
  !voidedIds.value.has(String(row.id))

const loadSessions = async () => {
  if (!storeId.value) return
  rooms.value = (await Api.getRoomStatus()).rooms
}

const loadDetail = async () => {
  if (!sessionId.value) {
    detail.value = undefined
    return
  }
  detail.value = await Api.getSession(sessionId.value)
  if (detail.value?.bill?.status === 'SETTLING') {
    const left = detail.value.bill.amountDue - detail.value.bill.paidAmount
    pay.amount = fmtMoney(left, 'X').replace('X ', '')
  }
}

const select = async (id: string) => {
  sessionId.value = String(id)
  svAccount.value = undefined
  await loadDetail()
}

const guard = async (fn: () => Promise<void>) => {
  busy.value = true
  try {
    await fn()
  } finally {
    busy.value = false
  }
}

const reloadAll = async () => {
  await Promise.all([loadDetail(), loadSessions()])
}

const doAddItem = () =>
  guard(async () => {
    let unitPrice: number
    try {
      unitPrice = toMinorUnits(item.unitPrice)
    } catch (e: any) {
      ElMessage.error(e.message)
      return
    }
    if (!item.name.trim()) {
      ElMessage.error('请填写名称')
      return
    }
    await actions.run('addItem:' + sessionId.value, (idempotencyKey) =>
      Api.addBillItem({
        sessionId: sessionId.value!,
        itemType: item.itemType,
        name: item.name.trim(),
        quantity: item.quantity,
        unitPrice,
        idempotencyKey
      })
    )
    Object.assign(item, { name: '', quantity: 1, unitPrice: '' })
    ElMessage.success('已加单')
    await reloadAll()
  })

const doVoid = (row: BillItemVO) =>
  guard(async () => {
    await ElMessageBox.confirm(`冲销「${row.name}」？将追加一条负数明细`, '冲销确认')
    await actions.run('void:' + row.id, (idempotencyKey) =>
      Api.voidBillItem({ itemId: row.id, idempotencyKey })
    )
    ElMessage.success('已冲销')
    await reloadAll()
  })

const doStartSettle = () =>
  guard(async () => {
    const b = await Api.startSettle(sessionId.value!)
    ElMessage.success(
      b.status === 'PAID' ? '应收为 0，已直接结清' : `应收 ${fmtMoney(b.amountDue, b.currency)}`
    )
    await reloadAll()
  })

const doCancelSettle = () =>
  guard(async () => {
    await Api.cancelSettle(bill.value.id)
    ElMessage.success('已取消结账，房费明细已冲销，可继续消费')
    await reloadAll()
  })

const doRevokeBenefit = (row: BillItemVO) =>
  guard(async () => {
    await ElMessageBox.confirm(`撤销「${row.name}」？次卡次数 / 券 / 积分将归还`, '撤销抵扣')
    await BenefitApi.revokeBenefit(row.id)
    ElMessage.success('已撤销抵扣')
    await reloadAll()
  })

const goRefund = () =>
  router.push({
    path: '/moozu-pay/refund',
    query: { billId: String(bill.value.id), businessDate: bill.value.businessDate }
  })

const receipt = reactive<{ visible: boolean; data?: PrintRenderedVO }>({ visible: false })
const openReceipt = async () => {
  receipt.data = await PayApi.previewPrint('SETTLE_BILL', bill.value.id)
  receipt.visible = true
}
const doPrintReceipt = async () => {
  const job = await PayApi.printReceipt({ templateType: 'SETTLE_BILL', refId: bill.value.id })
  ElMessage.success(job.deviceId ? '已下发打印机' : '本店没有在线打印机，已生成预览任务')
  receipt.visible = false
}

const loadSvAccount = async () => {
  svAccount.value = pay.memberId ? await Api.getSvAccount(pay.memberId) : undefined
  if (pay.memberId && !svAccount.value) ElMessage.warning('该会员没有储值账户')
}

const doPay = () =>
  guard(async () => {
    let amount: number
    try {
      amount = toMinorUnits(pay.amount)
    } catch (e: any) {
      ElMessage.error(e.message)
      return
    }
    if (amount <= 0 || amount > remaining.value) {
      ElMessage.error('收款金额必须大于 0 且不超过未收金额')
      return
    }
    if (pay.method === 'STORED_VALUE' && !svAccount.value) {
      ElMessage.error('请先输入会员编号并查到储值账户')
      return
    }
    const billId = bill.value.id
    await actions.run('pay:' + billId, (idempotencyKey) =>
      Api.payBill({
        billId,
        method: pay.method,
        amount,
        svAccountId: pay.method === 'STORED_VALUE' ? svAccount.value.id : undefined,
        idempotencyKey
      })
    )
    ElMessage.success(`已收 ${fmtMoney(amount, bill.value.currency)}`)
    await reloadAll()
  })

watch(
  () => route.query.sessionId,
  (id) => {
    if (id) select(String(id))
  }
)
watch(storeId, async () => {
  sessionId.value = undefined
  detail.value = undefined
  await loadSessions()
})

onMounted(async () => {
  try {
    await moozuStore.load()
  } catch {
    /* 顶栏会提示 */
  }
  await loadSessions()
  if (route.query.sessionId) await select(String(route.query.sessionId))
})
</script>

<style scoped>
.moozu-session {
  padding: 8px 10px;
  margin-bottom: 8px;
  cursor: pointer;
  border: 1px solid var(--el-border-color);
  border-radius: 6px;
}

.moozu-receipt {
  padding: 8px 12px;
  font-family: monospace;
  font-size: 13px;
  line-height: 1.5;
  background: #fffef5;
  border: 1px dashed var(--el-border-color);
}

.moozu-session.active {
  background: var(--el-color-primary-light-9);
  border-color: var(--el-color-primary);
}
</style>
