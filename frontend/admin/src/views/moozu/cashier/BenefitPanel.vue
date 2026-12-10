<template>
  <div class="benefit" data-testid="benefit-panel">
    <div class="flex items-center gap-8px mb-8px">
      <span class="font-bold">会员权益抵扣</span>
      <el-text type="info" size="small">收款前使用；抵扣后应收相应减少，取消结账会自动归还</el-text>
      <el-button link type="primary" class="ml-auto" @click="load">刷新</el-button>
    </div>
    <el-empty
      v-if="!options?.memberId"
      :image-size="40"
      description="本单未绑定会员（开台或消费中在房态绑定会员后可用次卡 / 券 / 积分）"
    />
    <template v-else>
      <el-form inline @submit.prevent>
        <el-form-item label="次卡">
          <el-select v-model="card.cardId" style="width: 180px" placeholder="选次卡" clearable>
            <el-option
              v-for="c in options.cards || []"
              :key="c.card.id"
              :value="String(c.card.id)"
              :label="`${c.card.cardName}（剩 ${c.remainingTimes} 次）`"
            />
          </el-select>
          <el-select
            v-model="card.billItemId"
            style="width: 180px"
            placeholder="抵扣哪条明细"
            class="ml-4px"
            clearable
          >
            <el-option
              v-for="i in deductibleItems"
              :key="i.id"
              :value="String(i.id)"
              :label="`${i.name} ${fmtMoney(i.amount)}`"
            />
          </el-select>
          <el-button class="ml-4px" :disabled="!card.cardId || !card.billItemId" @click="doCard"
            >用次卡</el-button
          >
        </el-form-item>
        <el-form-item label="优惠券">
          <el-select v-model="couponId" style="width: 200px" placeholder="选券" clearable>
            <el-option
              v-for="c in options.coupons || []"
              :key="c.id"
              :value="String(c.id)"
              :label="c.couponNo"
            />
          </el-select>
          <el-button class="ml-4px" :disabled="!couponId" @click="doCoupon">用券</el-button>
        </el-form-item>
        <el-form-item :label="`积分（可用 ${options.points?.available ?? 0}）`">
          <el-input-number
            v-model="points"
            :min="1"
            :max="Math.max(1, options.points?.available || 1)"
          />
          <el-button class="ml-4px" :disabled="!options.points?.available" @click="doPoints"
            >抵扣</el-button
          >
        </el-form-item>
      </el-form>
    </template>
  </div>
</template>

<script lang="ts" setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import * as BenefitApi from '@/api/moozu/benefit'
import type { BenefitOptionsVO } from '@/api/moozu/benefit'
import type { BillItemVO } from '@/api/moozu'
import { fmtMoney, IdempotentAction } from '../common'

defineOptions({ name: 'MoozuCashierBenefitPanel' })

/** 结账中、未收款时：次卡（抵扣某条商品 / 服务明细）、优惠券、积分抵扣（marketing 模块 /member/benefit） */
const props = defineProps<{ sessionId: string; items: BillItemVO[]; voidedIds: Set<string> }>()
const emit = defineEmits<{ (e: 'changed'): void }>()

const actions = new IdempotentAction()
const options = ref<BenefitOptionsVO>()
const card = reactive({ cardId: '', billItemId: '' })
const couponId = ref('')
const points = ref(100)

const deductibleItems = computed(() =>
  props.items.filter(
    (i) =>
      ['PRODUCT', 'SERVICE'].includes(i.itemType) &&
      i.amount > 0 &&
      !props.voidedIds.has(String(i.id))
  )
)

const load = async () => {
  options.value = await BenefitApi.getBenefitOptions(props.sessionId)
}

const done = async (msg: string) => {
  ElMessage.success(msg)
  await load()
  emit('changed')
}

const doCard = async () => {
  await actions.run(`card:${card.cardId}:${card.billItemId}`, (idempotencyKey) =>
    BenefitApi.redeemCard({
      sessionId: props.sessionId,
      cardId: card.cardId,
      billItemId: card.billItemId,
      idempotencyKey
    })
  )
  Object.assign(card, { cardId: '', billItemId: '' })
  await done('已用次卡抵扣')
}

const doCoupon = async () => {
  await actions.run('coupon:' + couponId.value, (idempotencyKey) =>
    BenefitApi.redeemCoupon({
      sessionId: props.sessionId,
      couponId: couponId.value,
      idempotencyKey
    })
  )
  couponId.value = ''
  await done('已用券抵扣')
}

const doPoints = async () => {
  await actions.run(`points:${props.sessionId}:${points.value}`, (idempotencyKey) =>
    BenefitApi.redeemPoints({ sessionId: props.sessionId, points: points.value, idempotencyKey })
  )
  await done(`已用 ${points.value} 积分抵扣`)
}

watch(() => props.sessionId, load)
onMounted(load)
</script>

<style scoped>
.benefit {
  padding: 10px 12px;
  margin-bottom: 12px;
  background: var(--el-fill-color-lighter);
  border-radius: 6px;
}
</style>
