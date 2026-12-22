<template>
  <view class="container page">
    <view class="lang-row"><LangSwitch /></view>
    <view v-if="error" class="error" data-testid="reserve-error">{{ error }}</view>

    <view v-if="state === 'noBrand'" class="card muted">{{ t('reserve.noBrand') }}</view>
    <view v-else-if="state === 'noLogin'" class="card muted">{{ t('reserve.useMiniProgram') }}</view>
    <view v-else-if="state === 'loading'" class="card muted">{{ t('common.loading') }}</view>
    <view v-else-if="state === 'failed'" class="card">
      <view class="btn btn-ghost" @click="init">{{ t('reserve.retry') }}</view>
    </view>
    <view v-else-if="!stores.length" class="card muted" data-testid="reserve-empty">{{ t('reserve.noStore') }}</view>

    <!-- 第一步：门店、日期、人数、时间、房型 -->
    <template v-else-if="step === 1">
      <view class="card">
        <text class="card-title">{{ t('reserve.store') }}</text>
        <view
          v-for="s in stores"
          :key="s.storeId"
          :class="['store', { active: s.storeId === storeId }]"
          data-testid="reserve-store"
          @click="pickStore(s.storeId)"
        >
          <text class="store-name">{{ s.name }}</text>
          <text v-if="s.address" class="muted store-addr">{{ s.address }}</text>
        </view>
      </view>

      <view class="card">
        <text class="card-title">{{ t('reserve.date') }}</text>
        <scroll-view scroll-x class="dates" :show-scrollbar="false">
          <view class="dates-inner">
            <view
              v-for="d in dates"
              :key="d"
              :class="['date', { active: d === date }]"
              :data-testid="'reserve-date-' + d"
              @click="pickDate(d)"
            >
              <text class="date-week">{{ weekLabel(d) }}</text>
              <text class="date-day">{{ d.slice(5).replace('-', '/') }}</text>
            </view>
          </view>
        </scroll-view>
        <view class="row">
          <text>{{ t('reserve.guests') }}</text>
          <view class="stepper">
            <text :class="['step-btn', { off: guests <= 1 }]" data-testid="reserve-guests-minus" @click="changeGuests(-1)">−</text>
            <text class="step-num" data-testid="reserve-guests">{{ guests }}</text>
            <text :class="['step-btn', { off: guests >= 50 }]" data-testid="reserve-guests-plus" @click="changeGuests(1)">+</text>
          </view>
        </view>
      </view>

      <view class="card">
        <text class="card-title">{{ t('reserve.time') }}</text>
        <view v-if="loading && !avail" class="muted">{{ t('common.loading') }}</view>
        <view v-else-if="avail && !avail.types.length" class="muted" data-testid="reserve-no-type">{{ t('reserve.tooMany') }}</view>
        <view v-else-if="avail && !avail.slots.length" class="muted" data-testid="reserve-no-slot">{{ t('reserve.noSlot') }}</view>
        <view v-else-if="avail" class="slots">
          <view
            v-for="s in avail.slots"
            :key="s.startLocal"
            :class="['slot', { active: s.startLocal === start, full: slotFull(s) }]"
            data-testid="reserve-slot"
            @click="pickSlot(s)"
          >
            <text>{{ timeLabel(s.startLocal) }}</text>
            <text v-if="slotFull(s)" class="slot-note">{{ t('reserve.level.FULL') }}</text>
            <text v-else-if="nextDay(s.startLocal)" class="slot-note">{{ t('reserve.nextDay') }}</text>
          </view>
        </view>
      </view>

      <view v-if="slot && avail" class="card">
        <text class="card-title">{{ t('reserve.roomType') }}</text>
        <view
          v-for="ty in avail.types"
          :key="ty.roomType"
          :class="['type', { active: ty.roomType === roomType, full: slot.levels[ty.roomType] === 'FULL' }]"
          :data-testid="'reserve-type-' + ty.roomType"
          @click="pickType(ty.roomType)"
        >
          <view class="type-main">
            <text class="type-name">{{ t('reserve.type.' + ty.roomType) }}</text>
            <text class="muted">
              {{ ty.maxGuests ? t('reserve.maxGuests', { n: ty.maxGuests }) + ' · ' : ''
              }}{{ ty.depositAmount > 0 ? t('reserve.depositOf', { amount: money(ty.depositAmount, currency) }) : t('reserve.noDeposit') }}
            </text>
          </view>
          <text :class="['tag', 'lv-' + slot.levels[ty.roomType]]">{{ t('reserve.level.' + slot.levels[ty.roomType]) }}</text>
        </view>
      </view>

      <view class="bar">
        <view :class="['btn', 'bar-btn', { 'btn-disabled': !canNext }]" data-testid="reserve-next" @click="toConfirm">
          {{ t('reserve.nextStep') }}
        </view>
      </view>
    </template>

    <!-- 第二步：确认 -->
    <template v-else-if="avail && slot && type">
      <view class="card" data-testid="reserve-summary">
        <text class="card-title">{{ t('reserve.confirmTitle') }}</text>
        <view class="kv"><text class="k">{{ t('reserve.store') }}</text><text class="v">{{ avail.store.name }}</text></view>
        <view v-if="avail.store.address" class="kv">
          <text class="k">{{ t('reserve.address') }}</text><text class="v">{{ avail.store.address }}</text>
        </view>
        <view class="kv">
          <text class="k">{{ t('reserve.time') }}</text>
          <text class="v strong">{{ dateTimeLabel(slot.startLocal) }} – {{ timeLabel(slot.endLocal) }}</text>
        </view>
        <view class="kv"><text class="k">{{ t('reserve.roomType') }}</text><text class="v">{{ t('reserve.type.' + roomType) }}</text></view>
        <view class="kv"><text class="k">{{ t('reserve.guests') }}</text><text class="v">{{ t('reserve.people', { n: guests }) }}</text></view>
        <view class="kv">
          <text class="k">{{ t('reserve.deposit') }}</text>
          <text class="v strong" data-testid="reserve-deposit">{{ type.depositAmount > 0 ? money(type.depositAmount, currency) : t('reserve.noDeposit') }}</text>
        </view>
      </view>

      <view class="card" data-testid="reserve-rules">
        <text class="card-title">{{ t('reserve.rules') }}</text>
        <text v-for="(r, i) in rules" :key="i" class="rule">· {{ r }}</text>
      </view>

      <view class="card">
        <input v-model="guestName" class="input" maxlength="32" :placeholder="t('reserve.name')" data-testid="reserve-name" />
        <input v-model="remark" class="input" maxlength="100" :placeholder="t('reserve.remark')" data-testid="reserve-remark" />
      </view>

      <!-- 下单才需要手机号：门店联系、到店核对 -->
      <view v-if="needPhone" class="card" data-testid="reserve-phone">
        <text class="card-title">{{ t('reserve.phoneTitle') }}</text>
        <text class="muted hint">{{ t('reserve.phoneHint') }}</text>
        <!-- #ifdef MP-WEIXIN -->
        <button class="btn" open-type="getPhoneNumber" @getphonenumber="onPhone">{{ t('member.phoneAuth') }}</button>
        <!-- #endif -->
        <!-- #ifndef MP-WEIXIN -->
        <view class="demo-banner">{{ t('member.mockPhone') }}</view>
        <input v-model="mobile" class="input" type="number" :placeholder="t('member.mobile')" data-testid="reserve-mobile" />
        <view class="btn" data-testid="reserve-phone-ok" @click="mockPhone">{{ t('member.phoneAuth') }}</view>
        <!-- #endif -->
      </view>

      <view class="bar bar-two">
        <view class="btn btn-ghost bar-back" data-testid="reserve-back" @click="step = 1">{{ t('reserve.back') }}</view>
        <view :class="['btn', 'bar-btn', { 'btn-disabled': submitting || needPhone }]" data-testid="reserve-submit" @click="submit">
          {{ submitting ? t('common.loading') : type.depositAmount > 0 ? t('reserve.submitPay', { amount: money(type.depositAmount, currency) }) : t('reserve.submit') }}
        </view>
      </view>
    </template>
  </view>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { onLoad, onShow } from '@dcloudio/uni-app'
import LangSwitch from '@/components/LangSwitch.vue'
import { getBrand, getMember } from '@/api/context'
import { ApiError, newIdempotencyKey, type Id } from '@/api/request'
import {
  createReservation,
  isoDate,
  notifyReservation,
  reservationAvailability,
  reservationStores,
  type Availability,
  type ReservationStore
} from '@/api/reservation'
import { bindPhone, ensureLogin, subscribe, wxConfig } from '@/api/wx'
import { locale, money, t } from '@/locale'
import { errorText } from '@/utils/errors'
import { dateTimeLabel, loginGone, payDeposit, relogin, RESERVATION_TEMPLATES, timeLabel, weekLabel } from './reservation-util'

type State = 'loading' | 'failed' | 'noBrand' | 'noLogin' | 'ready'
const state = ref<State>('loading')
const step = ref(1)
const error = ref('')
const stores = ref<ReservationStore[]>([])
const storeId = ref<Id>('')
const date = ref('')
const dates = ref<string[]>([])
const guests = ref(2)
const avail = ref<Availability | null>(null)
const loading = ref(false)
const start = ref('')
const roomType = ref('')
const guestName = ref('')
const remark = ref('')
const mobile = ref('')
const needPhone = ref(false)
const submitting = ref(false)
/** 同一次下单（含失败重试、重复点）复用同一幂等键；换了时间 / 房型 / 人数才换新 */
let submitKey = ''
let submitFor = ''

const slot = computed(() => avail.value?.slots.find((s) => s.startLocal === start.value))
const type = computed(() => avail.value?.types.find((x) => x.roomType === roomType.value))
const currency = computed(() => avail.value?.store.currency || 'CNY')
const canNext = computed(() => !!slot.value && !!type.value && slot.value.levels[roomType.value] !== 'FULL' && !loading.value)

const slotFull = (s: Availability['slots'][0]) => Object.values(s.levels).every((l) => l === 'FULL')
const nextDay = (local: string) => local.slice(0, 10) !== date.value

const rules = computed(() => {
  const a = avail.value
  const s = slot.value
  if (!a || !s || !type.value) return []
  const list = [t('reserve.ruleHold', { m: a.holdMinutes })]
  if (type.value.depositAmount > 0) {
    list.push(t('reserve.rulePay', { m: a.unpaidHoldMinutes }))
    list.push(t('reserve.ruleApply'))
    list.push(a.freeCancelMinutes > 0 ? t('reserve.ruleCancelLimit', { t: duration(a.freeCancelMinutes) }) : t('reserve.ruleCancelFree'))
    list.push(a.forfeitOnNoShow ? t('reserve.ruleForfeit') : t('reserve.ruleNoForfeit'))
  } else {
    list.push(t('reserve.ruleCancelNoDeposit'))
  }
  list.push(t('reserve.ruleRoom'))
  return list
})

function duration(m: number): string {
  return m % 60 === 0 ? t('reserve.hours', { n: m / 60 }) : t('reserve.minutes', { n: m })
}

onLoad(() => {
  uni.setNavigationBarTitle({ title: t('reserve.title') })
})
watch(locale, () => uni.setNavigationBarTitle({ title: t('reserve.title') }))
onShow(() => {
  if (state.value !== 'ready') init()
  else if (step.value === 1) load()
})

async function init() {
  error.value = ''
  const brand = getBrand()
  if (!brand) {
    state.value = 'noBrand'
    return
  }
  state.value = 'loading'
  try {
    if (!(await ensureLogin(brand))) {
      state.value = 'noLogin'
      return
    }
    // 提前取好配置：微信要求订阅授权弹窗在点击事件里直接调起，不能先等网络
    await wxConfig(brand)
    stores.value = await reservationStores().catch(async (e) => {
      if (!loginGone(e)) throw e
      await relogin()
      return reservationStores()
    })
    needPhone.value = !!getMember()?.needPhone
    state.value = 'ready'
    if (stores.value.length) {
      storeId.value = stores.value[0].storeId
      await load()
    }
  } catch (e) {
    error.value = errorText(e)
    state.value = 'failed'
  }
}

let loadSeq = 0
async function load() {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const a = await reservationAvailability(storeId.value, date.value || undefined, guests.value)
    if (seq !== loadSeq) return // 又改了条件：只用最后一次的结果
    avail.value = a
    date.value = isoDate(a.date)
    dates.value = dateRange(isoDate(a.firstDate), isoDate(a.lastDate))
    // 选过的时间 / 房型在新结果里没有或已满就清掉
    if (!slot.value || slotFull(slot.value)) start.value = ''
    if (!type.value || (slot.value && slot.value.levels[roomType.value] === 'FULL')) roomType.value = ''
  } catch (e) {
    if (seq === loadSeq) {
      avail.value = null
      error.value = errorText(e)
    }
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function dateRange(from: string, to: string): string[] {
  const out: string[] = []
  for (let ms = Date.parse(from + 'T00:00:00Z'); ms <= Date.parse(to + 'T00:00:00Z') && out.length < 100; ms += 86400000) {
    out.push(new Date(ms).toISOString().slice(0, 10))
  }
  return out
}

function pickStore(id: Id) {
  if (id === storeId.value) return
  storeId.value = id
  date.value = ''
  start.value = ''
  avail.value = null
  load()
}

function pickDate(d: string) {
  if (d === date.value) return
  date.value = d
  start.value = ''
  load()
}

function changeGuests(n: number) {
  const v = guests.value + n
  if (v < 1 || v > 50) return
  guests.value = v
  load()
}

function pickSlot(s: Availability['slots'][0]) {
  if (slotFull(s)) return
  start.value = s.startLocal
  if (roomType.value && s.levels[roomType.value] === 'FULL') roomType.value = ''
}

function pickType(ty: string) {
  if (slot.value && slot.value.levels[ty] !== 'FULL') roomType.value = ty
}

function toConfirm() {
  if (!canNext.value) return
  error.value = ''
  step.value = 2
  uni.pageScrollTo({ scrollTop: 0, duration: 0 })
}

function onPhone(e: { detail: { code?: string } }) {
  if (!e.detail.code) {
    error.value = t('member.phoneDenied')
    return
  }
  doBind(e.detail.code)
}

function mockPhone() {
  if (!/^\d{6,15}$/.test(mobile.value)) {
    error.value = t('member.mobileInvalid')
    return
  }
  doBind('phone:' + mobile.value)
}

async function doBind(code: string) {
  error.value = ''
  try {
    await bindPhone(code, getBrand())
    needPhone.value = false
    // 认出是谁之后可能要付定金（爽约过的顾客）：重新取一次，金额变了页面上会更新
    await load()
    if (!slot.value || !type.value) step.value = 1
  } catch (e) {
    error.value = errorText(e)
  }
}

async function submit() {
  if (submitting.value || needPhone.value || !slot.value || !type.value) return
  submitting.value = true
  error.value = ''
  const what = [storeId.value, start.value, roomType.value, guests.value].join('|')
  if (submitFor !== what) {
    submitFor = what
    submitKey = newIdempotencyKey('rsv').slice(0, 40)
  }
  try {
    // 必须在点击里先弹订阅授权（成功 / 提醒 / 取消三种通知），拒绝或不支持不影响预订
    await subscribe(RESERVATION_TEMPLATES, getBrand()).catch(() => ({}))
    const r = await createReservation({
      storeId: storeId.value,
      roomType: roomType.value,
      startLocal: start.value,
      guestCount: guests.value,
      guestName: guestName.value.trim() || undefined,
      remark: remark.value.trim() || undefined,
      idempotencyKey: submitKey
    })
    submitFor = ''
    let paid = ''
    if (r.depositStatus === 'PENDING') {
      // 没付成也已经占上房了：到「我的预订」里继续付
      paid = await payDeposit(r.id).catch(() => 'FAILED')
    }
    if (r.depositStatus !== 'PENDING' || paid === 'PAID') notifyReservation(r.id).catch(() => undefined)
    uni.redirectTo({ url: `/pages-customer/my-reservations?id=${r.id}&new=1` })
  } catch (e) {
    error.value = errorText(e)
    uni.pageScrollTo({ scrollTop: 0, duration: 0 })
    if (loginGone(e)) {
      await relogin().catch(() => undefined)
      needPhone.value = !!getMember()?.needPhone
    } else if (e instanceof ApiError && e.code === 1_114_006_000) {
      needPhone.value = true
    } else if (e instanceof ApiError && [1_110_005_021, 1_110_005_022].includes(e.code)) {
      // 刚被别人订走 / 时间过了：回到选择，刷新可订情况，保留提示
      const msg = error.value
      step.value = 1
      start.value = ''
      await load()
      error.value = msg
    }
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped>
.lang-row {
  margin-bottom: 10px;
}
.page {
  padding-bottom: 90px;
}
.store,
.type {
  border: 1px solid #e4e0ef;
  border-radius: 8px;
  padding: 10px 12px;
  margin-top: 8px;
}
.store.active,
.type.active {
  border-color: #6b4fbb;
  background: #f6f3fd;
}
.store-name,
.type-name {
  display: block;
  font-size: 15px;
  word-break: break-all;
}
.store-addr {
  display: block;
  margin-top: 2px;
  word-break: break-all;
}
.type {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.type-main {
  flex: 1;
  min-width: 0;
}
.type.full,
.slot.full {
  opacity: 0.45;
}
.dates {
  width: 100%;
  white-space: nowrap;
}
.dates-inner {
  display: inline-flex;
  gap: 8px;
  padding-bottom: 6px;
}
.date {
  flex: none;
  width: 58px;
  padding: 8px 0;
  text-align: center;
  border: 1px solid #e4e0ef;
  border-radius: 8px;
}
.date.active,
.slot.active {
  background: #6b4fbb;
  border-color: #6b4fbb;
  color: #fff;
}
.date-week {
  display: block;
  font-size: 11px;
  opacity: 0.75;
}
.date-day {
  display: block;
  font-size: 14px;
  margin-top: 2px;
}
.stepper {
  display: flex;
  align-items: center;
}
.step-btn {
  width: 36px;
  height: 36px;
  line-height: 34px;
  text-align: center;
  font-size: 20px;
  border-radius: 18px;
  color: #6b4fbb;
  border: 1px solid #6b4fbb;
  box-sizing: border-box;
}
.step-btn.off {
  opacity: 0.35;
}
.step-num {
  min-width: 44px;
  text-align: center;
  font-size: 17px;
}
.slots {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.slot {
  width: calc((100% - 24px) / 4);
  height: 46px;
  box-sizing: border-box;
  border: 1px solid #e4e0ef;
  border-radius: 8px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  font-size: 14px;
}
.slot-note {
  font-size: 10px;
  opacity: 0.8;
}
.lv-AVAILABLE {
  background: #e6f6ec;
  color: #1d7a45;
}
.lv-FEW {
  background: #fff3dc;
  color: #946200;
}
.lv-FULL {
  background: #eee;
  color: #777;
}
.tag {
  flex: none;
}
.kv {
  display: flex;
  gap: 12px;
  padding: 5px 0;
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
.strong {
  font-weight: 600;
  color: #3b2a63;
}
.rule {
  display: block;
  line-height: 1.6;
  font-size: 13px;
  color: #4a4560;
}
.hint {
  display: block;
}
.bar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 10;
  background: #fff;
  padding: 8px 12px calc(8px + env(safe-area-inset-bottom));
  box-shadow: 0 -2px 8px rgba(59, 42, 99, 0.08);
}
.bar .btn {
  margin: 0;
}
.bar-two {
  display: flex;
  gap: 10px;
}
.bar-back {
  flex: none;
  width: 96px;
}
.bar-two .bar-btn {
  flex: 1;
  min-width: 0;
}
</style>
