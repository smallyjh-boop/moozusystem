<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <el-tabs v-else v-model="tab">
      <el-tab-pane label="出品单" name="ticket">
        <el-form inline @submit.prevent>
          <el-form-item label="档口">
            <el-radio-group v-model="station" @change="loadTickets">
              <el-radio-button value="">全部</el-radio-button>
              <el-radio-button value="BAR">吧台</el-radio-button>
              <el-radio-button value="KITCHEN">厨房</el-radio-button>
            </el-radio-group>
          </el-form-item>
          <el-form-item>
            <el-checkbox v-model="includeDone" @change="loadTickets">含已完成</el-checkbox>
          </el-form-item>
          <el-form-item>
            <el-button @click="loadTickets">刷新</el-button>
            <span class="ml-8px text-12px text-gray-400">每 10 秒自动刷新</span>
          </el-form-item>
        </el-form>
        <el-table :data="tickets" size="small" data-testid="ticket-table">
          <el-table-column label="包房" width="90">
            <template #default="{ row }">{{ roomNo(row.roomId) }}</template>
          </el-table-column>
          <el-table-column label="档口" width="70">
            <template #default="{ row }">{{ STATIONS[row.station] || row.station }}</template>
          </el-table-column>
          <el-table-column label="内容" min-width="240">
            <template #default="{ row }"
              ><span class="whitespace-pre-wrap">{{ row.content }}</span></template
            >
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <el-tag size="small" :type="statusType(row.status)">{{
                statusLabel(row.status)
              }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="下单时间" width="160">
            <template #default="{ row }">{{ fmtTime(row.createdAtUtc) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="140">
            <template #default="{ row }">
              <el-button
                v-if="row.status === 'PENDING'"
                link
                type="primary"
                @click="doPrinted(row.id)"
                >已打印</el-button
              >
              <el-button v-if="row.status !== 'DONE'" link type="success" @click="doDone(row.id)"
                >出品完成</el-button
              >
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="员工点单" name="order">
        <el-form inline @submit.prevent>
          <el-form-item label="在台会话">
            <el-select
              v-model="sessionId"
              style="width: 200px"
              placeholder="选包房"
              data-testid="order-session"
              @change="loadOrders"
            >
              <el-option
                v-for="s in sessions"
                :key="s.sessionId"
                :value="String(s.sessionId)"
                :label="s.roomNo"
              />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button @click="loadSessions">刷新包房</el-button>
          </el-form-item>
        </el-form>
        <el-row v-if="sessionId" :gutter="12">
          <el-col :span="14">
            <el-table :data="menuItems" size="small" max-height="460" data-testid="order-menu">
              <el-table-column label="分类" prop="categoryName" width="90" />
              <el-table-column label="商品" min-width="140">
                <template #default="{ row }">{{ row.productName }} · {{ row.specName }}</template>
              </el-table-column>
              <el-table-column label="价格" width="90">
                <template #default="{ row }">{{ fmtMoney(row.price, row.currency) }}</template>
              </el-table-column>
              <el-table-column label="数量" width="150">
                <template #default="{ row }">
                  <el-tag v-if="row.soldOut" size="small" type="danger">售罄</el-tag>
                  <el-input-number
                    v-else
                    v-model="qty[String(row.skuId)]"
                    :min="0"
                    :max="99"
                    size="small"
                    :data-testid="'qty-' + row.productName"
                  />
                </template>
              </el-table-column>
            </el-table>
          </el-col>
          <el-col :span="10">
            <div class="font-bold mb-8px">本次点单</div>
            <div v-for="l in cartLines" :key="l.skuId" class="flex justify-between text-13px">
              <span>{{ l.name }} × {{ l.quantity }}</span>
              <span>{{ fmtMoney(l.amount) }}</span>
            </div>
            <div class="font-bold mt-4px">合计 {{ fmtMoney(cartTotal) }}</div>
            <el-input v-model="remark" placeholder="备注（少冰、加热…）" class="my-8px" />
            <el-button
              type="primary"
              :disabled="!cartLines.length"
              :loading="busy"
              data-testid="order-place"
              @click="doPlace"
            >
              下单（写入账单 + 出品单）
            </el-button>
            <div class="font-bold mt-16px mb-8px">本会话点单记录</div>
            <el-table :data="orders" size="small">
              <el-table-column label="时间" width="150">
                <template #default="{ row }">{{ fmtTime(row.order.placedAtUtc) }}</template>
              </el-table-column>
              <el-table-column label="来源" width="60">
                <template #default="{ row }">{{
                  row.order.channel === 'GUEST' ? '顾客' : '员工'
                }}</template>
              </el-table-column>
              <el-table-column label="内容" min-width="140">
                <template #default="{ row }">
                  {{ row.lines.map((l: any) => `${l.productName}×${l.quantity}`).join('、') }}
                </template>
              </el-table-column>
              <el-table-column label="金额" width="90">
                <template #default="{ row }">{{
                  fmtMoney(row.order.totalAmount, row.order.currency)
                }}</template>
              </el-table-column>
            </el-table>
          </el-col>
        </el-row>
      </el-tab-pane>
    </el-tabs>
  </ContentWrap>
</template>

<script lang="ts" setup>
import { computed, onUnmounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import * as Api from '@/api/moozu'
import type { RoomStatusVO } from '@/api/moozu'
import * as SvcApi from '@/api/moozu/service'
import type { MenuCategoryVO, SvcOrderViewVO, SvcTicketVO } from '@/api/moozu/service'
import { fmtMoney, IdempotentAction } from '@/views/moozu/common'
import { fmtTime, statusLabel, statusType } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'SvcOrder' })

const STATIONS: Record<string, string> = { BAR: '吧台', KITCHEN: '厨房', NONE: '无需出品' }

const actions = new IdempotentAction()
const tab = ref('ticket')
const station = ref('')
const includeDone = ref(false)
const tickets = ref<SvcTicketVO[]>([])
const rooms = ref<RoomStatusVO[]>([])
const sessionId = ref('')
const menu = ref<MenuCategoryVO[]>([])
const qty = reactive<Record<string, number>>({})
const remark = ref('')
const orders = ref<SvcOrderViewVO[]>([])
const busy = ref(false)

const sessions = computed(() =>
  rooms.value.filter((r) => r.sessionId && String(r.sessionId) === String(r.occupyingSessionId))
)
const roomNo = (id: string) =>
  rooms.value.find((r) => String(r.roomId) === String(id))?.roomNo || id
const menuItems = computed(() =>
  menu.value.flatMap((c) => c.items.map((i) => ({ ...i, categoryName: c.name })))
)
const cartLines = computed(() =>
  menuItems.value
    .filter((i) => (qty[String(i.skuId)] || 0) > 0)
    .map((i) => ({
      skuId: String(i.skuId),
      name: `${i.productName}·${i.specName}`,
      quantity: qty[String(i.skuId)],
      amount: i.price * qty[String(i.skuId)]
    }))
)
const cartTotal = computed(() => cartLines.value.reduce((s, l) => s + l.amount, 0))

const loadTickets = async () => {
  tickets.value = await SvcApi.listSvcTickets(station.value, includeDone.value)
}
const loadSessions = async () => {
  rooms.value = (await Api.getRoomStatus()).rooms
}
const loadOrders = async () => {
  orders.value = sessionId.value ? await SvcApi.listSvcOrdersBySession(sessionId.value) : []
}

const { storeId } = useStorePage(async () => {
  await Promise.all([loadTickets(), loadSessions()])
  menu.value = await SvcApi.getStoreMenu()
})

const timer = setInterval(() => {
  if (storeId.value && tab.value === 'ticket') loadTickets().catch(() => undefined)
}, 10000)
onUnmounted(() => clearInterval(timer))

const doPrinted = async (id: string) => {
  await SvcApi.markTicketPrinted(id)
  await loadTickets()
}
const doDone = async (id: string) => {
  await SvcApi.markTicketDone(id)
  ElMessage.success('已出品')
  await loadTickets()
}

const doPlace = async () => {
  busy.value = true
  try {
    const lines = cartLines.value.map((l) => ({ skuId: l.skuId, quantity: l.quantity }))
    const slot = `order:${sessionId.value}:${JSON.stringify(lines)}`
    await actions.run(slot, (idempotencyKey) =>
      SvcApi.placeSvcOrder({
        sessionId: sessionId.value,
        lines,
        remark: remark.value || undefined,
        idempotencyKey
      })
    )
    ElMessage.success(`已下单 ${fmtMoney(cartTotal.value)}`)
    for (const k of Object.keys(qty)) delete qty[k]
    remark.value = ''
    await Promise.all([loadOrders(), loadTickets()])
  } finally {
    busy.value = false
  }
}
</script>
