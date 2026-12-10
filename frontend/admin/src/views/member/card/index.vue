<template>
  <ContentWrap>
    <div class="flex flex-wrap items-center gap-8px mb-12px">
      <span class="font-bold">会员次卡</span>
      <MemberPicker v-model="memberId" data-testid="card-member" @change="(m) => (member = m)" />
      <el-button :disabled="!memberId" @click="load">刷新</el-button>
      <span v-if="!storeId" class="text-12px text-orange-500">售卡 / 退卡需要先在顶栏选择门店</span>
      <el-button
        class="ml-auto"
        type="primary"
        :disabled="!memberId || !storeId"
        v-hasPermi="['member:card:sell']"
        data-testid="card-sell-open"
        @click="openSell"
      >
        售卡
      </el-button>
    </div>
    <el-empty v-if="!memberId" description="先选择会员" />
    <el-table v-else v-loading="loading" :data="cards" data-testid="card-table">
      <el-table-column label="卡" min-width="140">
        <template #default="{ row }">{{ row.card.cardName }}</template>
      </el-table-column>
      <el-table-column label="剩余 / 总次数" min-width="200">
        <template #default="{ row }">
          <div v-for="b in row.balances" :key="b.id" class="text-13px">
            {{ itemsOf(b.items) }}：{{ b.remainingTimes }} / {{ b.totalTimes }}
          </div>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <el-tag size="small" :type="row.card.status === 'ACTIVE' ? 'success' : 'info'">{{ CARD_STATUS[row.card.status] || row.card.status }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="来源" width="80">
        <template #default="{ row }">{{ row.card.source === 'IMPORT' ? '导入' : '购买' }}</template>
      </el-table-column>
      <el-table-column label="实收" width="100">
        <template #default="{ row }">{{ fmtMoney(row.card.pricePaid, row.card.currency) }}</template>
      </el-table-column>
      <el-table-column label="付款" width="80">
        <template #default="{ row }">{{ PAY[row.card.payMethod] || row.card.payMethod || '-' }}</template>
      </el-table-column>
      <el-table-column label="到期" width="140">
        <template #default="{ row }">{{ fmtTime(row.card.expiresAtUtc) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="140">
        <template #default="{ row }">
          <el-button link type="primary" @click="showLedger(row)">流水</el-button>
          <el-button
            v-if="row.card.status === 'ACTIVE'"
            link
            type="danger"
            :disabled="!storeId"
            v-hasPermi="['member:card:refund']"
            @click="openRefund(row)"
          >
            退卡
          </el-button>
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <!-- 售卡 -->
  <el-dialog v-model="sellVisible" title="售卡" width="480px">
    <el-form :model="sell" label-width="80px">
      <el-form-item label="会员">{{ member ? (member.nickname || '') + ' ' + member.mobileMasked : memberId }}</el-form-item>
      <el-form-item label="卡种" required>
        <el-select v-model="sell.cardTypeId" data-testid="sell-type">
          <el-option
            v-for="t in types.filter((x) => x.status === 0)"
            :key="t.id"
            :label="`${t.name}（${fmtMoney(t.price, t.currency)}）`"
            :value="String(t.id)"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="收款方式">
        <el-radio-group v-model="sell.payMethod" data-testid="sell-pay">
          <el-radio value="CASH">现金登记</el-radio>
          <el-radio value="STORED_VALUE">储值扣款</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="sell.payMethod === 'STORED_VALUE'" label="储值账户">
        <span v-if="svAccount">余额 {{ fmtMoney((svAccount.principalBalance || 0) + (svAccount.bonusBalance || 0)) }}</span>
        <span v-else class="text-red-500">该会员没有储值账户</span>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="sellVisible = false">取消</el-button>
      <el-button type="primary" :loading="busy" data-testid="sell-confirm" @click="doSell">确认收款并开卡</el-button>
    </template>
  </el-dialog>

  <!-- 退卡 -->
  <el-dialog v-model="refundVisible" title="退卡" width="460px">
    <template v-if="refundCard">
      <div class="text-13px mb-12px">
        {{ refundCard.card.cardName }}：剩余 {{ refundCard.remainingTimes }} / {{ refundCard.totalTimes }} 次，实收
        {{ fmtMoney(refundCard.card.pricePaid, refundCard.card.currency) }}，建议退
        <b>{{ fmtMoney(refundCard.suggestedRefund, refundCard.card.currency) }}</b>
      </div>
      <el-form label-width="80px">
        <el-form-item label="退款（元）"><el-input v-model="refund.amount" style="width: 140px" /></el-form-item>
        <el-form-item label="退款方式">
          <el-radio-group v-model="refund.method">
            <el-radio value="CASH">现金</el-radio>
            <el-radio value="STORED_VALUE">退回储值本金</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="原因"><el-input v-model="refund.reason" /></el-form-item>
      </el-form>
    </template>
    <template #footer>
      <el-button @click="refundVisible = false">取消</el-button>
      <el-button type="danger" :loading="busy" @click="doRefund">确认退卡</el-button>
    </template>
  </el-dialog>

  <!-- 流水 -->
  <el-drawer v-model="ledgerVisible" :title="'次数流水 · ' + (ledgerCardName || '')" size="560px">
    <el-table :data="ledger" size="small" data-testid="card-ledger">
      <el-table-column label="时间" width="140"><template #default="{ row }">{{ fmtTime(row.createdAtUtc) }}</template></el-table-column>
      <el-table-column label="类型" width="80"><template #default="{ row }">{{ CARD_LEDGER_TYPES[row.entryType] || row.entryType }}</template></el-table-column>
      <el-table-column label="次数" prop="timesDelta" width="60" />
      <el-table-column label="剩余" prop="remainingAfter" width="60" />
      <el-table-column label="金额" width="90"><template #default="{ row }">{{ row.amount != null ? fmtMoney(row.amount) : '-' }}</template></el-table-column>
      <el-table-column label="备注" prop="note" min-width="120" />
    </el-table>
  </el-drawer>
</template>

<script lang="ts" setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import * as MemberApi from '@/api/moozu/member'
import { CARD_LEDGER_TYPES, CARD_STATUS } from '@/api/moozu/member'
import type { CardDetailVO, CardTypeVO, MemberVO } from '@/api/moozu/member'
import { getSvAccount } from '@/api/moozu'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { FormError, IdempotentAction, fmtMoney, fmtTime, money, parseJson, runSafe } from '@/views/moozu/adminHelpers'
import MemberPicker from '../components/MemberPicker.vue'

defineOptions({ name: 'MemberCard' })

const PAY: Record<string, string> = { CASH: '现金', STORED_VALUE: '储值' }

const route = useRoute()
const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const actions = new IdempotentAction()
const memberId = ref<string | undefined>(route.query.memberId ? String(route.query.memberId) : undefined)
const itemsOf = (v: any) => parseJson<string[]>(v, []).join(' / ')
const member = ref<MemberVO>()
const loading = ref(false)
const busy = ref(false)
const cards = ref<CardDetailVO[]>([])
const types = ref<CardTypeVO[]>([])

const load = async () => {
  if (!memberId.value) {
    cards.value = []
    return
  }
  loading.value = true
  try {
    cards.value = await MemberApi.getMemberCards(memberId.value!)
  } catch {
    cards.value = []
  } finally {
    loading.value = false
  }
}
watch(memberId, load)

// ==================== 售卡 ====================
const sellVisible = ref(false)
const sell = reactive({ cardTypeId: '', payMethod: 'CASH' })
const svAccount = ref<any>()
const openSell = async () => {
  try {
    types.value = await MemberApi.getCardTypeList()
  } catch {
    types.value = []
  }
  sell.cardTypeId = String(types.value.find((t) => t.status === 0)?.id || '')
  sell.payMethod = 'CASH'
  actions.reset('sell')
  svAccount.value = undefined
  sellVisible.value = true
}
watch(
  () => [sell.cardTypeId, sell.payMethod],
  async () => {
    actions.reset('sell')
    // 选储值扣款时才查储值账户（没有账户时后端会提示）
    if (sell.payMethod === 'STORED_VALUE' && !svAccount.value) {
      svAccount.value = await runSafe(() => getSvAccount(memberId.value!))
    }
  }
)
const doSell = async () => {
  busy.value = true
  const r = await runSafe(async () => {
    if (!sell.cardTypeId) throw new FormError('请选择卡种')
    if (sell.payMethod === 'STORED_VALUE' && !svAccount.value) throw new FormError('该会员没有储值账户')
    return actions.run('sell', (k) =>
      MemberApi.sellCard({
        memberId: memberId.value!,
        cardTypeId: sell.cardTypeId,
        payMethod: sell.payMethod,
        payRef: sell.payMethod === 'STORED_VALUE' ? String(svAccount.value.id) : undefined,
        idempotencyKey: k
      })
    )
  }, '售卡成功')
  busy.value = false
  if (r) {
    sellVisible.value = false
    await load()
  }
}

// ==================== 退卡 ====================
const refundVisible = ref(false)
const refundCard = ref<CardDetailVO>()
const refund = reactive({ amount: '', method: 'CASH', reason: '' })
const openRefund = (row: CardDetailVO) => {
  refundCard.value = row
  refund.amount = String(row.suggestedRefund / 100)
  refund.method = row.card.payMethod === 'STORED_VALUE' ? 'STORED_VALUE' : 'CASH'
  refund.reason = ''
  actions.reset('refund')
  refundVisible.value = true
}
const doRefund = async () => {
  busy.value = true
  const r = await runSafe(
    () =>
      actions.run('refund', (k) =>
        MemberApi.refundCard({
          cardId: refundCard.value!.card.id,
          refundAmount: money(refund.amount, '退款金额'),
          refundMethod: refund.method,
          reason: refund.reason || undefined,
          idempotencyKey: k
        })
      ),
    '已退卡'
  )
  busy.value = false
  if (r) {
    refundVisible.value = false
    await load()
  }
}

// ==================== 流水 ====================
const ledgerVisible = ref(false)
const ledger = ref<any[]>([])
const ledgerCardName = ref('')
const showLedger = async (row: CardDetailVO) => {
  ledgerCardName.value = row.card.cardName
  ledger.value = (await runSafe(() => MemberApi.getCardLedger(row.card.id))) || []
  ledgerVisible.value = true
}

onMounted(load)
</script>
