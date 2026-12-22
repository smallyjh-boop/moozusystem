<template>
  <view class="container">
    <view class="lang-row"><LangSwitch /></view>
    <view v-if="error" class="error" data-testid="mine-error">{{ error }}</view>
    <view v-if="notice" class="card notice" data-testid="mine-notice">{{ notice }}</view>

    <view v-if="state === 'noBrand'" class="card muted">{{ t('reserve.noBrand') }}</view>
    <view v-else-if="state === 'noLogin'" class="card muted">{{ t('reserve.useMiniProgram') }}</view>
    <view v-else-if="state === 'loading'" class="card muted">{{ t('common.loading') }}</view>
    <view v-else-if="state === 'failed'" class="card">
      <view class="btn btn-ghost" @click="load">{{ t('reserve.retry') }}</view>
    </view>
    <template v-else>
      <view v-if="success" class="card success" data-testid="reserve-success">
        <text class="success-title">{{ t('reserve.successTitle') }}</text>
        <text class="muted">{{ t('reserve.successHint', { time: timeLabel(success.holdUntilLocal) }) }}</text>
      </view>
      <view v-if="!list.length" class="card empty" data-testid="mine-empty">
        <text class="muted">{{ t('reserve.mineEmpty') }}</text>
      </view>

      <view v-for="r in list" :key="r.id" class="card" :data-testid="'rsv-' + r.id">
        <view class="head">
          <text class="store-name">{{ r.store.name }}</text>
          <text :class="['tag', needPay(r) ? 'st-WAIT' : 'st-' + r.status]" data-testid="rsv-status">{{ statusText(r) }}</text>
        </view>
        <text class="when">{{ dateTimeLabel(r.startLocal) }} – {{ timeLabel(r.endLocal) }}</text>
        <view class="kv">
          <text class="k">{{ t('reserve.roomType') }}</text>
          <text class="v">{{ t('reserve.type.' + r.roomType) }} · {{ t('reserve.people', { n: r.guestCount }) }}{{ r.roomNo ? ' · ' + r.roomNo : '' }}</text>
        </view>
        <view v-if="r.status === 'BOOKED'" class="kv">
          <text class="k">{{ t('reserve.holdUntil') }}</text><text class="v">{{ timeLabel(r.holdUntilLocal) }}</text>
        </view>
        <view v-if="r.depositAmount > 0" class="kv">
          <text class="k">{{ t('reserve.deposit') }}</text>
          <text class="v" data-testid="rsv-deposit">{{ money(r.depositAmount, r.currency) }} · {{ depositText(r) }}</text>
        </view>
        <view v-if="r.remark" class="kv"><text class="k">{{ t('reserve.remarkLabel') }}</text><text class="v">{{ r.remark }}</text></view>
        <view class="kv"><text class="k">{{ t('reserve.no') }}</text><text class="v">{{ r.reservationNo }}</text></view>

        <view v-if="upcoming(r) && r.store.address" class="addr" data-testid="rsv-address" @click="copyAddress(r)">
          <text class="v">{{ r.store.address }}</text><text class="link">{{ t('reserve.copy') }}</text>
        </view>

        <view v-if="needPay(r)" class="btn" :class="{ 'btn-disabled': !!busy }" :data-testid="'rsv-pay-' + r.id" @click="pay(r)">
          {{ t('reserve.payNow', { amount: money(r.depositAmount, r.currency) }) }}{{ countdown(r) }}
        </view>
        <view v-if="upcoming(r)" class="actions">
          <view v-if="r.store.phone" class="btn btn-ghost act" @click="phone(r)">{{ t('reserve.callStore') }}</view>
          <view v-if="r.cancellable" class="btn btn-ghost act" :class="{ 'btn-disabled': !!busy }" :data-testid="'rsv-cancel-' + r.id" @click="cancel(r)">
            {{ t('reserve.cancel') }}
          </view>
        </view>
      </view>
      <view class="btn" data-testid="mine-new" @click="goReserve">{{ t('reserve.title') }}</view>
    </template>
  </view>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { onHide, onLoad, onPullDownRefresh, onShow, onUnload } from '@dcloudio/uni-app'
import LangSwitch from '@/components/LangSwitch.vue'
import { getBrand, setBrand } from '@/api/context'
import type { Id } from '@/api/request'
import { cancelReservation, myReservations, notifyReservation, type MyReservation } from '@/api/reservation'
import { ensureLogin } from '@/api/wx'
import { locale, money, t } from '@/locale'
import { errorText } from '@/utils/errors'
import { dateTimeLabel, loginGone, payDeposit, relogin, timeLabel } from './reservation-util'

const state = ref<'loading' | 'failed' | 'noBrand' | 'noLogin' | 'ready'>('loading')
const list = ref<MyReservation[]>([])
const error = ref('')
const notice = ref('')
const busy = ref<Id>('')
const justBooked = ref('')
/** 取到列表的时刻：倒计时 = 后端给的剩余秒数 − 之后过去的秒数（不依赖手机时间准不准） */
let fetchedAt = 0
const tick = ref(0)
let timer: ReturnType<typeof setInterval> | null = null

const confirmed = (r: MyReservation) => r.status === 'BOOKED' && r.depositStatus !== 'PENDING'
const success = computed(() => list.value.find((r) => String(r.id) === justBooked.value && confirmed(r)))
const upcoming = (r: MyReservation) => r.status === 'BOOKED' || r.status === 'ARRIVED'
const needPay = (r: MyReservation) => r.status === 'BOOKED' && r.depositStatus === 'PENDING'

onLoad((q) => {
  const query = (q || {}) as Record<string, string | undefined>
  if (query.brand && /^\d{1,20}$/.test(query.brand)) setBrand(query.brand) // 从订阅消息点进来
  if (query.new && query.id) justBooked.value = query.id
  uni.setNavigationBarTitle({ title: t('reserve.mine') })
})
watch(locale, () => uni.setNavigationBarTitle({ title: t('reserve.mine') }))

onShow(() => {
  load()
  timer = setInterval(() => {
    tick.value = Date.now()
    // 付款时限刚过：刷新成「已释放」
    if (!busy.value && list.value.some((r) => needPay(r) && r.payRemainingSeconds != null && remaining(r) === 0)) load()
  }, 1000)
})
const stop = () => {
  if (timer) clearInterval(timer)
  timer = null
}
onHide(stop)
onUnload(stop)
onPullDownRefresh(async () => {
  await load()
  uni.stopPullDownRefresh()
})

let loadingNow = false
async function load() {
  if (loadingNow) return
  loadingNow = true
  try {
    const brand = getBrand()
    if (!brand) {
      state.value = 'noBrand'
      return
    }
    if (!(await ensureLogin(brand))) {
      state.value = 'noLogin'
      return
    }
    const rows = await myReservations().catch(async (e) => {
      if (!loginGone(e)) throw e
      await relogin()
      return myReservations()
    })
    fetchedAt = tick.value = Date.now()
    // 还没到店的排前面（最近的在上），历史在后
    list.value = [...rows.filter(upcoming).reverse(), ...rows.filter((r) => !upcoming(r))]
    state.value = 'ready'
    error.value = ''
  } catch (e) {
    error.value = errorText(e)
    if (state.value === 'loading') state.value = 'failed'
  } finally {
    loadingNow = false
  }
}

function remaining(r: MyReservation): number {
  return Math.max(0, (r.payRemainingSeconds || 0) - Math.floor((tick.value - fetchedAt) / 1000))
}

function countdown(r: MyReservation): string {
  if (r.payRemainingSeconds == null) return ''
  const s = remaining(r)
  return t('reserve.left', { t: `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}` })
}

function statusText(r: MyReservation): string {
  if (needPay(r)) return t('reserve.status.WAIT_PAY')
  if (r.status === 'CANCELLED' && r.cancelType) return t('reserve.cancelType.' + r.cancelType)
  return t('reserve.status.' + r.status)
}

const depositText = (r: MyReservation) => t('reserve.depositStatus.' + r.depositStatus)

async function pay(r: MyReservation) {
  if (busy.value) return
  busy.value = r.id
  error.value = ''
  notice.value = ''
  let message = ''
  try {
    const result = await payDeposit(r.id)
    if (result === 'PAID') {
      justBooked.value = String(r.id)
      notifyReservation(r.id).catch(() => undefined)
    } else {
      notice.value = t('reserve.payResult.' + result)
    }
  } catch (e) {
    message = errorText(e)
  }
  busy.value = ''
  await load()
  if (message) error.value = message
}

async function cancel(r: MyReservation) {
  if (busy.value) return
  const content =
    r.depositStatus === 'PAID'
      ? t(r.refundIfCancel ? 'reserve.cancelRefund' : 'reserve.cancelForfeit', { amount: money(r.depositAmount, r.currency) })
      : t('reserve.cancelConfirm')
  const ok = await new Promise<boolean>((resolve) =>
    uni.showModal({ title: t('reserve.cancel'), content, cancelText: t('reserve.keep'), confirmText: t('reserve.confirmText'),
      success: (x) => resolve(!!x.confirm), fail: () => resolve(false) })
  )
  if (!ok) return
  busy.value = r.id
  error.value = ''
  notice.value = ''
  let message = ''
  try {
    const after = await cancelReservation(r.id)
    if (justBooked.value === String(r.id)) justBooked.value = ''
    notice.value = after.depositStatus === 'REFUNDED' ? t('reserve.cancelledRefund') : t('reserve.cancelled')
  } catch (e) {
    message = errorText(e)
  }
  busy.value = ''
  await load()
  if (message) error.value = message
}

function copyAddress(r: MyReservation) {
  uni.setClipboardData({ data: r.store.address || '', success: () => uni.showToast({ title: t('reserve.copied'), icon: 'none' }) })
}

function phone(r: MyReservation) {
  uni.makePhoneCall({ phoneNumber: r.store.phone || '', fail: () => undefined })
}

function goReserve() {
  uni.navigateTo({ url: '/pages-customer/reserve' })
}
</script>

<style scoped>
.lang-row {
  margin-bottom: 10px;
}
.head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}
.store-name {
  flex: 1;
  min-width: 0;
  font-size: 15px;
  font-weight: 600;
  word-break: break-all;
}
.when {
  display: block;
  font-size: 17px;
  font-weight: 700;
  color: #3b2a63;
  margin: 8px 0 4px;
}
.kv {
  display: flex;
  gap: 12px;
  padding: 3px 0;
  font-size: 13px;
}
.k {
  flex: none;
  width: 72px;
  color: #6b6780;
}
.v {
  flex: 1;
  min-width: 0;
  word-break: break-word;
}
.tag {
  flex: none;
  line-height: 20px;
  max-width: 50%;
}
.st-BOOKED,
.st-ARRIVED {
  background: #e6f6ec;
  color: #1d7a45;
}
.st-WAIT {
  background: #fff3dc;
  color: #946200;
}
.st-CANCELLED,
.st-COMPLETED {
  background: #eee;
  color: #666;
}
.st-NO_SHOW {
  background: #fdecec;
  color: #c93b40;
}
.addr {
  display: flex;
  gap: 10px;
  align-items: center;
  background: #f7f5fc;
  border-radius: 8px;
  padding: 8px 10px;
  margin-top: 8px;
  font-size: 13px;
}
.link {
  flex: none;
  color: #6b4fbb;
}
.actions {
  display: flex;
  gap: 10px;
}
.act {
  flex: 1;
  min-width: 0;
}
.success {
  background: #e6f6ec;
  text-align: center;
}
.success-title {
  display: block;
  font-size: 20px;
  font-weight: 700;
  color: #1d7a45;
  margin-bottom: 4px;
}
.notice {
  background: #fff7e0;
  color: #7a5200;
  font-size: 13px;
}
.empty {
  text-align: center;
  padding: 30px 12px;
}
</style>
