<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <el-tabs v-else v-model="tab">
      <!-- ==================== 看板 ==================== -->
      <el-tab-pane label="钟房看板" name="board">
        <div class="flex flex-wrap items-center gap-8px mb-12px">
          <el-tag v-for="(s, k) in WORK_STATUS" :key="k" :type="s.type">{{ s.label }} {{ counts[k] || 0 }}</el-tag>
          <span class="text-12px text-gray-500">每 5 秒刷新 · {{ lastLoaded ? '更新于 ' + lastLoaded : '' }}</span>
          <div class="ml-auto flex gap-8px items-center">
            <el-select
              v-model="checkInTech"
              filterable
              placeholder="技师签到上班"
              style="width: 180px"
              data-testid="board-checkin-select"
            >
              <el-option v-for="t in offBoardTechs" :key="t.technician.id" :label="`${t.technician.techNo} ${t.technician.name}`" :value="String(t.technician.id)" />
            </el-select>
            <el-button
              type="primary"
              :disabled="!checkInTech"
              v-hasPermi="['clock:rotation:manage']"
              data-testid="board-checkin"
              @click="setStatus(checkInTech!, 'IDLE')"
            >
              签到上班
            </el-button>
            <el-button @click="loadBoard">刷新</el-button>
          </div>
        </div>
        <div class="moozu-board" data-testid="board">
          <div
            v-for="e in board"
            :key="e.technicianId"
            class="moozu-tech"
            :class="'ws-' + e.workStatus"
            :data-testid="'board-tech-' + e.techNo"
          >
            <div class="flex items-center justify-between">
              <span class="font-bold text-16px">{{ e.techNo }} {{ e.name }}</span>
              <el-tag size="small" :type="WORK_STATUS[e.workStatus]?.type">{{ WORK_STATUS[e.workStatus]?.label || e.workStatus }}</el-tag>
            </div>
            <div class="text-12px text-gray-500">
              {{ e.level }}
              <template v-if="e.queuePosition"> · 排队第 <b class="text-primary">{{ e.queuePosition }}</b> 位</template>
            </div>
            <div v-if="e.currentClock" class="moozu-clock">
              <div>
                {{ e.currentClock.roomNo || '包房' }} · {{ e.currentClock.itemName }}
                <el-tag size="small" type="info">{{ DISPATCH_TYPES[e.currentClock.dispatchType] || e.currentClock.dispatchType }}</el-tag>
                <el-tag v-if="e.currentClock.extensionUnits" size="small" type="success">加钟 {{ e.currentClock.extensionUnits }}</el-tag>
                <el-tag v-if="e.currentClock.pendingExtension" size="small" type="warning">加钟待确认</el-tag>
              </div>
              <div class="text-13px">
                <template v-if="e.currentClock.status === 'DISPATCHED'">已派钟，待上钟</template>
                <template v-else>
                  剩余
                  <b :class="remaining(e) !== null && remaining(e)! < 0 ? 'text-red-500' : ''" data-testid="board-remaining">
                    {{ fmtSeconds(remaining(e)) }}
                  </b>
                </template>
              </div>
              <div class="flex flex-wrap gap-4px mt-4px">
                <el-button
                  v-if="e.currentClock.status === 'DISPATCHED'"
                  size="small"
                  type="primary"
                  v-hasPermi="['clock:order:operate']"
                  @click="orderAction('start', e.currentClock.orderId)"
                >
                  上钟
                </el-button>
                <el-button
                  size="small"
                  type="success"
                  v-hasPermi="['clock:order:operate']"
                  :data-testid="'board-finish-' + e.techNo"
                  @click="orderAction('finish', e.currentClock.orderId)"
                >
                  下钟
                </el-button>
                <el-button
                  v-if="e.currentClock.status === 'IN_SERVICE'"
                  size="small"
                  v-hasPermi="['clock:extension:request']"
                  @click="openExtension(e.currentClock.orderId)"
                >
                  加钟
                </el-button>
                <el-button size="small" type="danger" plain @click="cancelOrder(e.currentClock.orderId)">退钟</el-button>
              </div>
            </div>
            <div class="flex gap-4px mt-6px">
              <el-button v-if="e.workStatus !== 'IDLE' && e.workStatus !== 'BUSY'" size="small" link type="primary" @click="setStatus(e.technicianId, 'IDLE')">上班</el-button>
              <el-button v-if="e.workStatus === 'IDLE'" size="small" link type="warning" @click="setStatus(e.technicianId, 'RESTING')">休息</el-button>
              <el-button v-if="e.workStatus !== 'OFF' && e.workStatus !== 'BUSY'" size="small" link type="info" @click="setStatus(e.technicianId, 'OFF')">下班</el-button>
            </div>
          </div>
          <el-empty v-if="board.length === 0" description="还没有技师在本店签到" />
        </div>
      </el-tab-pane>

      <!-- ==================== 钟单 ==================== -->
      <el-tab-pane label="钟单" name="order">
        <div class="flex flex-wrap items-center gap-8px mb-12px">
          <span>在台会话</span>
          <el-select v-model="sessionId" placeholder="选择包房" style="width: 200px" data-testid="order-session">
            <el-option v-for="s in sessions" :key="s.sessionId" :label="`${s.roomNo} · ${s.roomName || ''}`" :value="String(s.sessionId)" />
          </el-select>
          <el-button @click="loadSessions">刷新</el-button>
          <el-button
            type="primary"
            class="ml-auto"
            :disabled="!sessionId"
            v-hasPermi="['clock:order:operate']"
            data-testid="order-dispatch-open"
            @click="openDispatch"
          >
            派钟
          </el-button>
        </div>
        <el-empty v-if="sessions.length === 0" description="没有在台会话：先在「前台 → 房态」开台" />
        <el-table v-else :data="orders" data-testid="order-table">
          <el-table-column label="技师" width="110">
            <template #default="{ row }">{{ techLabel(row.technicianId) }}</template>
          </el-table-column>
          <el-table-column label="项目" prop="itemName" min-width="130" />
          <el-table-column label="客位" width="80">
            <template #default="{ row }">{{ seatLabel(row.seatId) }}</template>
          </el-table-column>
          <el-table-column label="方式" width="70">
            <template #default="{ row }">{{ DISPATCH_TYPES[row.dispatchType] || row.dispatchType }}</template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <el-tag size="small" :type="row.status === 'FINISHED' ? 'success' : row.status === 'CANCELLED' ? 'info' : 'primary'">
                {{ ORDER_STATUS[row.status] || row.status }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="加钟" prop="extensionUnits" width="60" />
          <el-table-column label="上钟" width="140">
            <template #default="{ row }">{{ fmtTime(row.startedAtUtc) }}</template>
          </el-table-column>
          <el-table-column label="计费" width="110">
            <template #default="{ row }">{{ row.billAmount != null ? fmtMoney(row.billAmount, row.currency) : '-' }}</template>
          </el-table-column>
          <el-table-column label="操作" min-width="240">
            <template #default="{ row }">
              <template v-if="row.status === 'DISPATCHED' || row.status === 'IN_SERVICE'">
                <el-button v-if="row.status === 'DISPATCHED'" link type="primary" @click="orderAction('start', row.id)">上钟</el-button>
                <el-button link type="success" :data-testid="'order-finish-' + row.id" @click="orderAction('finish', row.id)">下钟</el-button>
                <el-button v-if="row.status === 'IN_SERVICE'" link type="primary" @click="openExtension(row.id)">加钟</el-button>
                <el-button link type="danger" @click="cancelOrder(row.id)">退钟</el-button>
              </template>
              <el-button link @click="showDetail(row.id)">详情</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
      <!-- ==================== 钟单按营业日查询 ==================== -->
      <el-tab-pane label="按营业日查询" name="orderQuery">
        <div class="flex flex-wrap items-center gap-8px mb-12px">
          <span>营业日</span>
          <el-date-picker
            v-model="oq.dates"
            type="daterange"
            value-format="YYYY-MM-DD"
            range-separator="至"
            start-placeholder="开始"
            end-placeholder="结束"
            style="width: 260px"
            data-testid="oq-dates"
          />
          <el-select v-model="oq.technicianId" clearable filterable placeholder="全部技师" style="width: 150px" data-testid="oq-tech">
            <el-option
              v-for="t in techs"
              :key="t.technician.id"
              :label="`${t.technician.techNo} ${t.technician.name}`"
              :value="String(t.technician.id)"
            />
          </el-select>
          <el-select v-model="oq.status" clearable placeholder="全部状态" style="width: 120px" data-testid="oq-status">
            <el-option label="进行中" value="ACTIVE" />
            <el-option v-for="(l, v) in ORDER_STATUS" :key="v" :label="l" :value="v" />
          </el-select>
          <el-button type="primary" data-testid="oq-search" @click="searchOrders(1)">查询</el-button>
          <span class="text-12px text-gray-500">只查当前门店；时间按本机时区显示</span>
        </div>
        <el-table v-loading="oq.loading" :data="oq.list" data-testid="oq-table">
          <el-table-column label="营业日" width="100">
            <template #default="{ row }">{{ fmtDate(row.businessDate) }}</template>
          </el-table-column>
          <el-table-column label="包房" prop="roomNo" width="80" />
          <el-table-column label="技师" width="110">
            <template #default="{ row }">{{ row.techNo ? `${row.techNo} ${row.technicianName || ''}` : techLabel(row.technicianId) }}</template>
          </el-table-column>
          <el-table-column label="项目" prop="itemName" min-width="120" />
          <el-table-column label="方式" width="70">
            <template #default="{ row }">{{ DISPATCH_TYPES[row.dispatchType] || row.dispatchType }}</template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <el-tag size="small" :type="row.status === 'FINISHED' ? 'success' : row.status === 'CANCELLED' ? 'info' : 'primary'">
                {{ ORDER_STATUS[row.status] || row.status }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="加钟" prop="extensionUnits" width="60" />
          <el-table-column label="派钟" width="140">
            <template #default="{ row }">{{ fmtTime(row.dispatchedAtUtc) }}</template>
          </el-table-column>
          <el-table-column label="计费" width="110">
            <template #default="{ row }">{{ row.billAmount != null ? fmtMoney(row.billAmount, row.currency) : '-' }}</template>
          </el-table-column>
          <el-table-column label="退钟原因" prop="cancelReason" min-width="120" />
          <el-table-column label="操作" width="70">
            <template #default="{ row }"><el-button link @click="showDetail(row.id)">详情</el-button></template>
          </el-table-column>
        </el-table>
        <el-pagination
          v-model:current-page="oq.pageNo"
          :page-size="oq.pageSize"
          :total="oq.total"
          layout="total, prev, pager, next"
          class="mt-12px"
          @current-change="searchOrders"
        />
      </el-tab-pane>
    </el-tabs>
  </ContentWrap>

  <!-- 派钟 -->
  <el-dialog v-model="dispatchVisible" title="派钟" width="480px">
    <el-form :model="dispatch" label-width="80px">
      <el-form-item label="客位" required>
        <el-select v-model="dispatch.seatId" data-testid="dispatch-seat">
          <el-option v-for="s in seats" :key="s.id" :label="s.name || s.seatNo + '号床'" :value="String(s.id)" />
        </el-select>
        <span v-if="seats.length === 0" class="ml-8px text-12px text-red-500">该包房没有客位</span>
      </el-form-item>
      <el-form-item label="项目" required>
        <el-select v-model="dispatch.itemId" data-testid="dispatch-item">
          <el-option v-for="i in items.filter((x) => x.status === 0)" :key="i.id" :label="`${i.name}（${i.durationMinutes} 分）`" :value="String(i.id)" />
        </el-select>
      </el-form-item>
      <el-form-item label="方式">
        <el-radio-group v-model="dispatch.mode" data-testid="dispatch-mode">
          <el-radio value="ROTATION">轮钟（按队列）</el-radio>
          <el-radio value="REQUESTED">点钟</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="dispatch.mode === 'REQUESTED'" label="技师" required>
        <el-select v-model="dispatch.technicianId" data-testid="dispatch-tech">
          <el-option
            v-for="e in board.filter((b) => b.workStatus === 'IDLE')"
            :key="e.technicianId"
            :label="`${e.techNo} ${e.name}`"
            :value="String(e.technicianId)"
          />
        </el-select>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dispatchVisible = false">取消</el-button>
      <el-button type="primary" :loading="busy" data-testid="dispatch-confirm" @click="doDispatch">派钟</el-button>
    </template>
  </el-dialog>

  <!-- 加钟 -->
  <el-dialog v-model="extVisible" title="发起加钟" width="460px">
    <template v-if="!extResult">
      <el-form label-width="80px">
        <el-form-item label="加钟数"><el-input-number v-model="extUnits" :min="1" :max="10" /></el-form-item>
      </el-form>
      <div class="text-12px text-gray-500">顾客扫码确认后才计费；超时未确认自动作废</div>
    </template>
    <template v-else>
      <el-result :icon="extResult.applied ? 'success' : 'info'" :title="extResult.applied ? '已生效（品牌关闭了顾客确认）' : '等待顾客确认'">
        <template #sub-title>
          <div v-if="extResult.token" class="text-12px break-all">一次性确认令牌：{{ extResult.token }}</div>
          <div class="text-12px">顾客在包房小程序「确认加钟」或扫技师端出示的确认码</div>
        </template>
      </el-result>
    </template>
    <template #footer>
      <el-button @click="extVisible = false">关闭</el-button>
      <el-button v-if="!extResult" type="primary" :loading="busy" @click="doExtension">发起</el-button>
    </template>
  </el-dialog>

  <!-- 钟单详情 -->
  <el-drawer v-model="detailVisible" title="钟单详情" size="520px">
    <template v-if="detail">
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item label="项目">{{ detail.order.itemName }}</el-descriptions-item>
        <el-descriptions-item label="技师">{{ techLabel(detail.order.technicianId) }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ ORDER_STATUS[detail.order.status] }}</el-descriptions-item>
        <el-descriptions-item label="营业日">{{ fmtDate(detail.order.businessDate) }}</el-descriptions-item>
        <el-descriptions-item label="派钟">{{ fmtTime(detail.order.dispatchedAtUtc) }}</el-descriptions-item>
        <el-descriptions-item label="上钟">{{ fmtTime(detail.order.startedAtUtc) }}</el-descriptions-item>
        <el-descriptions-item label="下钟">{{ fmtTime(detail.order.finishedAtUtc) }}</el-descriptions-item>
        <el-descriptions-item label="实际分钟">{{ detail.order.actualMinutes ?? '-' }}</el-descriptions-item>
        <el-descriptions-item label="计费钟数">{{ detail.order.billedUnits ?? '-' }}</el-descriptions-item>
        <el-descriptions-item label="计费">{{ fmtMoney(detail.order.billAmount, detail.order.currency) }}</el-descriptions-item>
        <el-descriptions-item label="提成">{{ detail.commission?.commissionAmount != null ? fmtMoney(detail.commission.commissionAmount, detail.commission.currency) : '-' }}</el-descriptions-item>
        <el-descriptions-item label="退钟原因">{{ detail.order.cancelReason || '-' }}</el-descriptions-item>
      </el-descriptions>
      <div class="font-bold mt-12px mb-4px">加钟</div>
      <el-table :data="detail.extensions" size="small">
        <el-table-column label="钟数" prop="units" width="60" />
        <el-table-column label="金额" width="100"><template #default="{ row }">{{ fmtMoney(row.amount) }}</template></el-table-column>
        <el-table-column label="状态" prop="status" width="100" />
        <el-table-column label="发起" width="140"><template #default="{ row }">{{ fmtTime(row.requestedAtUtc) }}</template></el-table-column>
        <el-table-column label="操作">
          <template #default="{ row }">
            <el-button v-if="row.status === 'PENDING'" link type="danger" @click="revokeExtension(row.id)">撤回</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="font-bold mt-12px mb-4px">审计</div>
      <el-table :data="detail.audits" size="small">
        <el-table-column label="事件" width="120"><template #default="{ row }">{{ CLOCK_AUDIT_EVENTS[row.eventType] || row.eventType }}</template></el-table-column>
        <el-table-column label="时间" width="140"><template #default="{ row }">{{ fmtTime(row.occurredAtUtc) }}</template></el-table-column>
        <el-table-column label="说明" prop="detail" />
      </el-table>
    </template>
  </el-drawer>
</template>

<script lang="ts" setup>
import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as ClockApi from '@/api/moozu/clock'
import { CLOCK_AUDIT_EVENTS, DISPATCH_TYPES, ORDER_STATUS, WORK_STATUS } from '@/api/moozu/clock'
import type { BoardEntryVO, ClockOrderPageItemVO, ClockOrderVO, SeatVO, ServiceItemVO, TechnicianView } from '@/api/moozu/clock'
import { getRoomStatus } from '@/api/moozu'
import type { RoomStatusVO } from '@/api/moozu'
import { useMoozuStore } from '@/store/modules/moozuStore'
import {
  FormError,
  IdempotentAction,
  fmtDate,
  fmtMoney,
  fmtSeconds,
  fmtTime,
  runSafe,
  sameId,
  storeBusinessDate
} from '@/views/moozu/adminHelpers'

defineOptions({ name: 'ClockBoard' })

const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const actions = new IdempotentAction()
const tab = ref('board')
const busy = ref(false)

// ==================== 看板（5 秒轮询 + 每秒本地倒计时） ====================
const board = ref<BoardEntryVO[]>([])
const techs = ref<TechnicianView[]>([])
const items = ref<ServiceItemVO[]>([])
const loadedAt = ref(Date.now())
const now = ref(Date.now())
const lastLoaded = ref('')
const checkInTech = ref<string>()
const counts = computed(() => {
  const c: Record<string, number> = {}
  for (const e of board.value) c[e.workStatus] = (c[e.workStatus] || 0) + 1
  return c
})
const offBoardTechs = computed(() =>
  techs.value.filter(
    (t) =>
      t.technician.status === 0 &&
      !board.value.some((e) => sameId(e.technicianId, t.technician.id) && e.workStatus !== 'OFF')
  )
)
const remaining = (e: BoardEntryVO) => {
  const r = e.currentClock?.remainingSeconds
  if (r === undefined || r === null) return null
  return r - Math.floor((now.value - loadedAt.value) / 1000)
}
const techLabel = (id: any) => {
  const t = techs.value.find((x) => sameId(x.technician.id, id))
  return t ? `${t.technician.techNo} ${t.technician.name}` : String(id)
}

const loadBoard = async () => {
  if (!storeId.value) return
  try {
    board.value = await ClockApi.getBoard()
    loadedAt.value = Date.now()
    now.value = loadedAt.value
    lastLoaded.value = new Date().toLocaleTimeString()
  } catch {
    // 轮询失败下次再试
  }
}
const loadCatalog = async () => {
  try {
    const [t, i] = await Promise.all([ClockApi.getTechnicianList(), ClockApi.getItemList()])
    techs.value = t
    items.value = i
  } catch {
    // 无权限时看板仍可用
  }
}

const setStatus = async (technicianId: any, workStatus: string) => {
  const ok = await runSafe(
    () => ClockApi.setWorkStatus({ technicianId: String(technicianId), workStatus }),
    WORK_STATUS[workStatus]?.label === '空闲排队' ? '已签到' : '已更新'
  )
  if (ok !== undefined) {
    checkInTech.value = undefined
    await loadBoard()
  }
}

// ==================== 钟单 ====================
const rooms = ref<RoomStatusVO[]>([])
const sessionId = ref<string>()
const orders = ref<ClockOrderVO[]>([])
const seats = ref<SeatVO[]>([])
const sessions = computed(() => rooms.value.filter((r) => r.sessionId && sameId(r.sessionId, r.occupyingSessionId)))
const seatLabel = (id: any) => {
  const s = seats.value.find((x) => sameId(x.id, id))
  return s ? s.name || s.seatNo + '号床' : '-'
}

const loadSessions = async () => {
  try {
    rooms.value = (await getRoomStatus()).rooms
  } catch {
    rooms.value = []
  }
  if (sessionId.value && !sessions.value.some((s) => sameId(s.sessionId, sessionId.value))) sessionId.value = undefined
  if (!sessionId.value && sessions.value.length) sessionId.value = String(sessions.value[0].sessionId)
}
const loadOrders = async () => {
  if (!sessionId.value) {
    orders.value = []
    seats.value = []
    return
  }
  try {
    const [o, s] = await Promise.all([ClockApi.getOrderList(sessionId.value), ClockApi.getSessionSeats(sessionId.value)])
    orders.value = o
    seats.value = s
  } catch {
    orders.value = []
  }
}
watch(sessionId, loadOrders)
watch(tab, (t) => {
  if (t === 'order') loadSessions()
  if (t === 'orderQuery' && !oq.searched) searchOrders(1)
})

// ==================== 钟单查询（按营业日 / 技师 / 状态分页） ====================
const oq = reactive({
  dates: [] as string[],
  technicianId: '' as string | undefined,
  status: '' as string | undefined,
  list: [] as ClockOrderPageItemVO[],
  total: 0,
  pageNo: 1,
  pageSize: 20,
  loading: false,
  searched: false
})
const searchOrders = async (page?: number) => {
  if (!storeId.value) return
  if (!oq.dates || oq.dates.length !== 2) {
    const d = storeBusinessDate(moozuStore.currentStore as any)
    oq.dates = [d, d]
  }
  if (page) oq.pageNo = page
  oq.loading = true
  oq.searched = true
  try {
    const r = await ClockApi.getOrderPage({
      pageNo: oq.pageNo,
      pageSize: oq.pageSize,
      businessDateFrom: oq.dates[0],
      businessDateTo: oq.dates[1],
      technicianId: oq.technicianId || undefined,
      status: oq.status || undefined
    })
    oq.list = r.list
    oq.total = r.total
  } catch {
    oq.list = []
    oq.total = 0
  } finally {
    oq.loading = false
  }
}

const dispatchVisible = ref(false)
const dispatch = reactive({ seatId: '', itemId: '', mode: 'ROTATION', technicianId: '' })
const openDispatch = async () => {
  await loadOrders()
  const busySeats = new Set(orders.value.filter((o) => ['DISPATCHED', 'IN_SERVICE'].includes(o.status)).map((o) => String(o.seatId)))
  dispatch.seatId = String(seats.value.find((s) => !busySeats.has(String(s.id)))?.id || seats.value[0]?.id || '')
  dispatch.itemId = dispatch.itemId || String(items.value.find((i) => i.status === 0)?.id || '')
  dispatch.technicianId = ''
  actions.reset('dispatch')
  dispatchVisible.value = true
}
const doDispatch = async () => {
  busy.value = true
  const r = await runSafe(async () => {
    if (!dispatch.seatId || !dispatch.itemId) throw new FormError('请选择客位和项目')
    if (dispatch.mode === 'REQUESTED' && !dispatch.technicianId) throw new FormError('点钟请选择技师')
    return actions.run('dispatch', (k) =>
      ClockApi.dispatchOrder({
        sessionId: sessionId.value!,
        seatId: dispatch.seatId,
        itemId: dispatch.itemId,
        technicianId: dispatch.mode === 'REQUESTED' ? dispatch.technicianId : undefined,
        idempotencyKey: k
      })
    )
  })
  busy.value = false
  if (!r) return
  ElMessage.success(`已派钟给 ${techLabel(r.technicianId)}`)
  dispatchVisible.value = false
  await Promise.all([loadOrders(), loadBoard()])
}

const orderAction = async (action: 'start' | 'finish', orderId: any) => {
  const r = await runSafe(
    () => (action === 'start' ? ClockApi.startOrder(String(orderId)) : ClockApi.finishOrder(String(orderId))),
    action === 'start' ? '已上钟' : '已下钟，已写入账单'
  )
  if (r !== undefined) await Promise.all([loadBoard(), loadOrders()])
}

const cancelOrder = async (orderId: any) => {
  const r = await runSafe(async () => {
    const { value } = await ElMessageBox.prompt('退钟不计费并写审计；超过宽限期需要授权权限', '退钟', {
      inputPlaceholder: '退钟原因',
      inputValidator: (v: string) => !!v && v.trim().length > 0 || '请填写原因'
    })
    return ClockApi.cancelOrder({ orderId: String(orderId), reason: value })
  }, '已退钟')
  if (r !== undefined) await Promise.all([loadBoard(), loadOrders()])
}

const extVisible = ref(false)
const extOrder = ref<string>()
const extUnits = ref(1)
const extResult = ref<{ token?: string; applied: boolean }>()
const openExtension = (orderId: any) => {
  extOrder.value = String(orderId)
  extUnits.value = 1
  extResult.value = undefined
  actions.reset('ext')
  extVisible.value = true
}
const doExtension = async () => {
  busy.value = true
  const r = await runSafe(() =>
    actions.run('ext', (k) => ClockApi.requestExtension({ orderId: extOrder.value!, units: extUnits.value, idempotencyKey: k }))
  )
  busy.value = false
  if (!r) return
  extResult.value = r
  await Promise.all([loadBoard(), loadOrders()])
}

const detailVisible = ref(false)
const detail = ref<any>()
const showDetail = async (id: any) => {
  const d = await runSafe(() => ClockApi.getOrder(String(id)))
  if (!d) return
  detail.value = d
  detailVisible.value = true
}
const revokeExtension = async (extensionId: any) => {
  const r = await runSafe(() => ClockApi.cancelExtension(String(extensionId)), '已撤回')
  if (r !== undefined && detail.value) await showDetail(detail.value.order.id)
}

// ==================== 定时器 ====================
let pollTimer: ReturnType<typeof setInterval> | undefined
let tickTimer: ReturnType<typeof setInterval> | undefined
const startTimers = () => {
  stopTimers()
  pollTimer = setInterval(() => {
    loadBoard()
    if (tab.value === 'order') loadOrders()
  }, 5000)
  tickTimer = setInterval(() => (now.value = Date.now()), 1000)
}
const stopTimers = () => {
  if (pollTimer) clearInterval(pollTimer)
  if (tickTimer) clearInterval(tickTimer)
  pollTimer = tickTimer = undefined
}
onMounted(async () => {
  await Promise.all([loadBoard(), loadCatalog(), loadSessions()])
  startTimers()
})
// 菜单开启了页面缓存（keep-alive）：离开页面时停轮询，回来时立即刷新再继续
onActivated(() => {
  if (!pollTimer) {
    loadBoard()
    startTimers()
  }
})
onDeactivated(stopTimers)
onBeforeUnmount(stopTimers)
</script>

<style scoped>
.moozu-board {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(240px, 1fr));
  gap: 10px;
}

.moozu-tech {
  padding: 10px;
  border: 1px solid var(--el-border-color);
  border-left-width: 4px;
  border-radius: 6px;
}

.moozu-tech.ws-IDLE {
  border-left-color: var(--el-color-success);
}

.moozu-tech.ws-BUSY {
  border-left-color: var(--el-color-primary);
}

.moozu-tech.ws-RESTING {
  border-left-color: var(--el-color-warning);
}

.moozu-tech.ws-OFF {
  border-left-color: var(--el-color-info);
  opacity: 0.7;
}

.moozu-clock {
  padding: 6px;
  margin-top: 6px;
  background: var(--el-fill-color-light);
  border-radius: 4px;
}
</style>
