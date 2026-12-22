<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <template v-else>
      <div class="flex flex-wrap items-center gap-8px mb-12px">
        <span class="font-bold">营业日</span>
        <el-date-picker
          v-model="date"
          type="date"
          value-format="YYYY-MM-DD"
          :clearable="false"
          style="width: 150px"
          @change="load"
        />
        <el-select
          v-model="statusFilter"
          clearable
          placeholder="全部状态"
          style="width: 120px"
          @change="load"
        >
          <el-option
            v-for="s in ['BOOKED', 'ARRIVED', 'COMPLETED', 'CANCELLED', 'NO_SHOW']"
            :key="s"
            :value="s"
            :label="statusLabel(s)"
          />
        </el-select>
        <el-button @click="load">刷新</el-button>
        <el-button class="ml-auto" data-testid="rsv-link" @click="copyLink"
          >复制线上预订链接</el-button
        >
        <el-button type="primary" data-testid="rsv-create-open" @click="openCreate()"
          >新建预订</el-button
        >
      </div>

      <!-- 时间轴：每间包房一行，预订按时段画条（只订房型的单独一行） -->
      <div class="timeline" data-testid="rsv-timeline">
        <div class="tl-row tl-head">
          <div class="tl-label">包房</div>
          <div class="tl-track">
            <span
              v-for="h in hours"
              :key="h"
              class="tl-hour"
              :style="{ left: pct((h - axisStart) * 60) }"
              >{{ h % 24 }}:00</span
            >
          </div>
        </div>
        <div v-for="row in timelineRows" :key="row.key" class="tl-row">
          <div class="tl-label">{{ row.label }}</div>
          <div class="tl-track" @dblclick="row.roomId && openCreate(row.roomId)">
            <div
              v-for="r in row.items"
              :key="r.reservation.id"
              class="tl-bar"
              :class="'st-' + r.reservation.status"
              :style="barStyle(r)"
              :title="`${r.reservation.guestName} ${r.startLocal.slice(11, 16)}–${r.endLocal.slice(11, 16)} ${statusLabel(r.reservation.status)}`"
              @click="current = r"
            >
              {{ r.reservation.guestName }} {{ r.startLocal.slice(11, 16) }}
            </div>
          </div>
        </div>
        <div class="text-12px text-gray-400 mt-4px">双击包房行快速建预订；点色块看详情</div>
      </div>

      <el-table :data="list" size="small" class="mt-12px" data-testid="rsv-table">
        <el-table-column label="预订号" prop="reservation.reservationNo" width="170" />
        <el-table-column label="来源" width="80">
          <template #default="{ row }">
            <el-tag
              size="small"
              :type="row.reservation.source === 'MINI_APP' ? 'success' : 'info'"
              data-testid="rsv-source"
              >{{ sourceLabel(row.reservation.source) }}</el-tag
            >
          </template>
        </el-table-column>
        <el-table-column label="包房 / 房型" width="140">
          <template #default="{ row }"
            >{{ row.roomNo || ROOM_TYPES[row.reservation.roomType] || row.reservation.roomType
            }}<span v-if="row.reservation.roomAutoAssigned" class="text-gray-400"
              >（自动分）</span
            ></template
          >
        </el-table-column>
        <el-table-column label="时段" width="150">
          <template #default="{ row }"
            >{{ row.startLocal.slice(11, 16) }} – {{ row.endLocal.slice(11, 16) }}</template
          >
        </el-table-column>
        <el-table-column label="顾客" min-width="140">
          <template #default="{ row }"
            >{{ row.reservation.guestName }} {{ row.mobileMasked || '' }} ·
            {{ row.reservation.guestCount }} 人</template
          >
        </el-table-column>
        <el-table-column label="定金" width="140">
          <template #default="{ row }">
            <template v-if="row.reservation.depositAmount > 0">
              {{ fmtMoney(row.reservation.depositAmount, row.reservation.currency) }} ·
              {{ statusLabel(row.reservation.depositStatus) }}
            </template>
            <span v-else>无</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="statusType(row.reservation.status)">{{
              statusLabel(row.reservation.status)
            }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="340" fixed="right">
          <template #default="{ row }">
            <template v-if="row.reservation.status === 'BOOKED'">
              <el-button
                v-if="
                  row.reservation.depositAmount > 0 && row.reservation.depositStatus === 'PENDING'
                "
                link
                type="primary"
                @click="doCollect(row)"
              >
                收定金
              </el-button>
              <el-button
                link
                type="success"
                :data-testid="'rsv-arrive-' + row.reservation.guestName"
                @click="doArrive(row)"
              >
                到店开台
              </el-button>
              <el-button link type="danger" @click="doCancel(row)">取消</el-button>
              <el-button
                link
                type="warning"
                :data-testid="'rsv-noshow-' + row.reservation.guestName"
                @click="openNoShow(row)"
              >
                标记爽约
              </el-button>
            </template>
            <el-button
              v-if="row.reservation.sessionId"
              link
              @click="goCashier(row.reservation.sessionId)"
              >去收银</el-button
            >
            <el-button
              link
              :data-testid="'rsv-detail-' + row.reservation.guestName"
              @click="current = row"
              >详情</el-button
            >
          </template>
        </el-table-column>
      </el-table>
      <el-alert
        type="info"
        :closable="false"
        class="mt-8px"
        title="超过保留时间未到店的预订会自动标为爽约，也可手动「标记爽约」（必填原因；还没过保留时间要经理强制）；定金按门店配置没收或退回。取消时可选择是否退定金。到店开台后，开始结账时自动抵扣定金。只订房型的到店前自动分好包房。"
      />
    </template>
  </ContentWrap>

  <el-drawer v-model="detailVisible" title="预订详情" size="420px">
    <el-descriptions v-if="current" :column="1" border size="small">
      <el-descriptions-item label="预订号">{{
        current.reservation.reservationNo
      }}</el-descriptions-item>
      <el-descriptions-item label="来源">{{
        sourceLabel(current.reservation.source)
      }}</el-descriptions-item>
      <el-descriptions-item label="包房">{{
        current.roomNo || ROOM_TYPES[current.reservation.roomType || ''] || '-'
      }}</el-descriptions-item>
      <el-descriptions-item label="时段"
        >{{ current.startLocal }} – {{ current.endLocal }}</el-descriptions-item
      >
      <el-descriptions-item label="顾客"
        >{{ current.reservation.guestName }} {{ current.mobileMasked }}</el-descriptions-item
      >
      <el-descriptions-item label="状态">{{
        statusLabel(current.reservation.status)
      }}</el-descriptions-item>
      <el-descriptions-item label="保留至">{{
        fmtTime(current.reservation.holdUntilUtc)
      }}</el-descriptions-item>
      <el-descriptions-item label="定金">
        {{ fmtMoney(current.reservation.depositAmount, current.reservation.currency) }} ·
        {{ statusLabel(current.reservation.depositStatus) }}
      </el-descriptions-item>
      <el-descriptions-item label="会话">{{
        current.reservation.sessionId || '-'
      }}</el-descriptions-item>
      <el-descriptions-item label="释放原因">{{
        current.reservation.releaseReason || '-'
      }}</el-descriptions-item>
      <el-descriptions-item label="备注">{{
        current.reservation.remark || '-'
      }}</el-descriptions-item>
    </el-descriptions>
    <template v-if="audits.length">
      <div class="font-bold my-8px">操作审计</div>
      <el-table :data="audits" size="small" data-testid="rsv-audit-table">
        <el-table-column label="时间" width="150">
          <template #default="{ row }">{{ fmtTime(row.occurredAtUtc) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="110">
          <template #default="{ row }">{{ row.forced ? '强制标记爽约' : '标记爽约' }}</template>
        </el-table-column>
        <el-table-column label="定金">
          <template #default="{ row }"
            >{{ statusLabel(row.depositStatusBefore) }} →
            {{ statusLabel(row.depositStatusAfter) }}</template
          >
        </el-table-column>
        <el-table-column label="原因" prop="reason" show-overflow-tooltip />
      </el-table>
    </template>
  </el-drawer>

  <el-dialog v-model="noShowDlg.visible" title="标记爽约" width="460px">
    <el-form label-width="90px" @submit.prevent>
      <el-form-item label="预订">
        {{ noShowDlg.row?.reservation.guestName }} · {{ noShowDlg.row?.roomNo || '只订房型' }} ·
        {{ noShowDlg.row?.startLocal?.slice(0, 16).replace('T', ' ') }}
      </el-form-item>
      <el-form-item label="保留至">
        {{ fmtTime(noShowDlg.row?.reservation.holdUntilUtc) }}
        <el-tag v-if="!noShowDlg.due" size="small" type="warning" class="ml-8px"
          >未过保留时间</el-tag
        >
      </el-form-item>
      <el-form-item label="定金">
        <span v-if="noShowDlg.row?.reservation.depositStatus === 'PAID'">
          {{
            fmtMoney(noShowDlg.row?.reservation.depositAmount, noShowDlg.row?.reservation.currency)
          }}
          已收，按门店配置没收或退回
        </span>
        <span v-else
          >{{ statusLabel(noShowDlg.row?.reservation.depositStatus) }}（未收的作废）</span
        >
      </el-form-item>
      <el-form-item label="原因" required>
        <el-input
          v-model="noShowDlg.reason"
          type="textarea"
          :rows="2"
          maxlength="200"
          data-testid="rsv-noshow-reason"
        />
      </el-form-item>
      <el-form-item v-if="!noShowDlg.due" label="经理强制">
        <el-checkbox v-model="noShowDlg.force" data-testid="rsv-noshow-force"
          >还没过保留时间，确认强制标记（需经理权限）</el-checkbox
        >
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="noShowDlg.visible = false">取消</el-button>
      <el-button type="warning" data-testid="rsv-noshow-confirm" @click="doNoShow"
        >确认标记爽约</el-button
      >
    </template>
  </el-dialog>

  <el-dialog v-model="form.visible" title="新建预订" width="520px">
    <el-form label-width="90px" @submit.prevent>
      <el-form-item label="预订方式">
        <el-radio-group v-model="form.byType">
          <el-radio :value="false">指定包房</el-radio>
          <el-radio :value="true">只订房型</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="!form.byType" label="包房">
        <el-select v-model="form.roomId" filterable data-testid="rsv-room">
          <el-option
            v-for="r in rooms"
            :key="r.roomId"
            :value="String(r.roomId)"
            :label="`${r.roomNo} ${ROOM_TYPES[r.roomType] || r.roomType}`"
          />
        </el-select>
      </el-form-item>
      <el-form-item v-else label="房型">
        <el-select v-model="form.roomType">
          <el-option v-for="(v, k) in ROOM_TYPES" :key="k" :value="k" :label="v" />
        </el-select>
      </el-form-item>
      <el-form-item label="开始">
        <el-date-picker
          v-model="form.start"
          type="datetime"
          value-format="YYYY-MM-DDTHH:mm:00"
          format="YYYY-MM-DD HH:mm"
          data-testid="rsv-start"
        />
      </el-form-item>
      <el-form-item label="结束">
        <el-date-picker
          v-model="form.end"
          type="datetime"
          value-format="YYYY-MM-DDTHH:mm:00"
          format="YYYY-MM-DD HH:mm"
          data-testid="rsv-end"
        />
      </el-form-item>
      <el-form-item label="顾客称呼">
        <el-input v-model="form.guestName" data-testid="rsv-guest" />
      </el-form-item>
      <el-form-item label="人数">
        <el-input-number v-model="form.guestCount" :min="1" />
      </el-form-item>
      <el-form-item label="手机号">
        <el-input v-model="form.mobile" data-testid="rsv-mobile" @change="checkNoShow" />
        <span v-if="noShow.brandCount > 0" class="text-red-500 text-12px"
          >历史爽约：本店 {{ noShow.storeCount }} 次 / 本品牌 {{ noShow.brandCount }} 次</span
        >
      </el-form-item>
      <el-form-item label="定金（元）">
        <el-input v-model="form.deposit" placeholder="0 = 不收定金" />
      </el-form-item>
      <el-form-item label="备注">
        <el-input v-model="form.remark" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="form.visible = false">取消</el-button>
      <el-button type="primary" data-testid="rsv-create" @click="doCreate">保存预订</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as Api from '@/api/moozu'
import type { RoomStatusVO } from '@/api/moozu'
import * as SvcApi from '@/api/moozu/service'
import type { ReservationAuditVO, ReservationViewVO } from '@/api/moozu/service'
import { ROOM_TYPES, fmtMoney, toMinorUnits, IdempotentAction } from '@/views/moozu/common'
import {
  fmtTime,
  statusLabel,
  statusType,
  storeWallClock,
  wallClockStr,
  useStoreDay
} from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'SvcReservation' })

const router = useRouter()
const actions = new IdempotentAction()
const date = useStoreDay()
const statusFilter = ref('')
const rooms = ref<RoomStatusVO[]>([])
const list = ref<ReservationViewVO[]>([])
const current = ref<ReservationViewVO>()
const detailVisible = ref(false)
const noShow = ref<SvcApi.NoShowStatsVO>({ storeCount: 0, brandCount: 0 })
const audits = ref<ReservationAuditVO[]>([])
watch(current, async (v) => {
  detailVisible.value = !!v
  audits.value = v ? await SvcApi.listReservationAudits({ reservationId: v.reservation.id }) : []
})
watch(detailVisible, (v) => !v && (current.value = undefined))

// ==================== 时间轴 ====================
// startLocal / endLocal 是门店当地时间字符串，按"墙上时间"相减（都当 UTC 解析，与浏览器时区无关）
const minutesOf = (local: string) =>
  Math.round((Date.parse(local.slice(0, 19) + 'Z') - Date.parse(date.value + 'T00:00:00Z')) / 60000)
const axisStart = computed(() => {
  const starts = list.value.map((r) => Math.floor(minutesOf(r.startLocal) / 60))
  return Math.max(0, Math.min(10, ...starts))
})
const axisEnd = computed(() => {
  const ends = list.value.map((r) => Math.ceil(minutesOf(r.endLocal) / 60))
  return Math.max(30, ...ends)
})
const hours = computed(() =>
  Array.from({ length: axisEnd.value - axisStart.value }, (_, i) => axisStart.value + i)
)
const pct = (minutesFromAxis: number) =>
  (minutesFromAxis / ((axisEnd.value - axisStart.value) * 60)) * 100 + '%'
const barStyle = (r: ReservationViewVO) => {
  const s = minutesOf(r.startLocal) - axisStart.value * 60
  const e = minutesOf(r.endLocal) - axisStart.value * 60
  return { left: pct(s), width: pct(Math.max(15, e - s)) }
}
const timelineRows = computed(() => {
  const rows = rooms.value.map((r) => ({
    key: String(r.roomId),
    roomId: String(r.roomId),
    label: r.roomNo,
    items: list.value.filter((x) => String(x.reservation.roomId) === String(r.roomId))
  }))
  const typeOnly = list.value.filter((x) => !x.reservation.roomId)
  if (typeOnly.length)
    rows.push({ key: 'type-only', roomId: '', label: '只订房型', items: typeOnly })
  return rows
})

const load = async () => {
  list.value = await SvcApi.listReservations({
    businessDate: date.value,
    status: statusFilter.value || undefined
  })
}
const { storeId, moozuStore } = useStorePage(async () => {
  rooms.value = (await Api.getRoomStatus()).rooms
  await load()
})

// ==================== 新建 ====================
const form = reactive({
  visible: false,
  byType: false,
  roomId: '',
  roomType: 'KTV_MEDIUM',
  start: '',
  end: '',
  guestName: '',
  guestCount: 2,
  mobile: '',
  deposit: '0',
  remark: ''
})
const openCreate = (roomId?: string) => {
  // 默认：门店当地时间半小时后（取整到 15 分）开始，2 小时
  const wall = storeWallClock(moozuStore.currentStore?.timezone)
  const s = new Date(Math.ceil((wall.getTime() + 30 * 60000) / (15 * 60000)) * 15 * 60000)
  Object.assign(form, {
    visible: true,
    byType: false,
    roomId: roomId || '',
    start: wallClockStr(s),
    end: wallClockStr(new Date(s.getTime() + 2 * 3600000)),
    guestName: '',
    guestCount: 2,
    mobile: '',
    deposit: '0',
    remark: ''
  })
  noShow.value = { storeCount: 0, brandCount: 0 }
}
const checkNoShow = async () => {
  noShow.value = form.mobile.trim()
    ? await SvcApi.getNoShowStats(form.mobile.trim())
    : { storeCount: 0, brandCount: 0 }
}
const doCreate = async () => {
  if (!form.guestName.trim() || !form.start || !form.end)
    return ElMessage.error('请填写顾客称呼与时段')
  if (!form.byType && !form.roomId) return ElMessage.error('请选择包房')
  let deposit: number
  try {
    deposit = toMinorUnits(form.deposit || '0')
  } catch (e: any) {
    return ElMessage.error(e.message)
  }
  const body = {
    roomId: form.byType ? undefined : form.roomId,
    roomType: form.byType ? form.roomType : undefined,
    startLocal: form.start,
    endLocal: form.end,
    guestName: form.guestName.trim(),
    guestCount: form.guestCount,
    mobile: form.mobile.trim() || undefined,
    depositAmount: deposit,
    remark: form.remark || undefined
  }
  const r = await actions.run('rsv:' + JSON.stringify(body), (idempotencyKey) =>
    SvcApi.createReservation({ ...body, idempotencyKey })
  )
  form.visible = false
  ElMessage.success('已预订 ' + r.reservation.reservationNo)
  date.value = r.reservation.businessDate || date.value
  await load()
}

// ==================== 线上预订入口 ====================
const sourceLabel = (s?: string) => (s === 'MINI_APP' ? '小程序' : '店员')
/** 顾客自助预订入口：H5 链接（可做成海报二维码 / 公众号菜单）；小程序内页面路径带同样的参数 */
const copyLink = async () => {
  const entry = await SvcApi.getReservationEntry()
  await ElMessageBox.alert(
    `H5 链接：${entry.h5Url || '（未配置 H5 地址 moozu.app.h5-entry-url）'}\n小程序路径：${entry.miniPath}\n\n要先在「规则确认单」打开“线上预订”，顾客才看得到本店。`,
    '线上预订入口',
    {
      customStyle: { whiteSpace: 'pre-line', wordBreak: 'break-all', maxWidth: '560px' },
      confirmButtonText: entry.h5Url ? '复制 H5 链接' : '知道了'
    }
  )
  if (entry.h5Url && navigator.clipboard) {
    await navigator.clipboard.writeText(entry.h5Url)
    ElMessage.success('已复制')
  }
}

// ==================== 操作 ====================
const doCollect = async (row: ReservationViewVO) => {
  await ElMessageBox.confirm(
    `收取定金 ${fmtMoney(row.reservation.depositAmount)}（现金）？`,
    '收定金'
  )
  await SvcApi.collectReservationDeposit({ reservationId: row.reservation.id, method: 'CASH' })
  ElMessage.success('已收定金')
  await load()
}

const doArrive = async (row: ReservationViewVO) => {
  let roomId: string | undefined
  if (!row.reservation.roomId) {
    const { value } = await ElMessageBox.prompt(
      '直接确定，系统自动分一间同房型空房；要指定就输入包房号',
      '到店开台',
      { inputPlaceholder: '包房号（可不填）' }
    )
    if (value?.trim()) {
      roomId = rooms.value.find((r) => r.roomNo === value.trim())?.roomId as string | undefined
      if (!roomId) return ElMessage.error('没有这个包房号')
    }
  } else {
    await ElMessageBox.confirm(
      `${row.reservation.guestName} 到店，开台 ${row.roomNo}？`,
      '到店开台'
    )
  }
  const r = await SvcApi.arriveReservation({ reservationId: row.reservation.id, roomId })
  ElMessage.success('已到店开台')
  await load()
  if (r.reservation.sessionId) current.value = r
}

const doCancel = async (row: ReservationViewVO) => {
  const { value } = await ElMessageBox.prompt('取消原因（必填）', '取消预订', {
    inputValidator: (v) => !!v && v.trim().length > 0,
    inputErrorMessage: '请填写原因'
  })
  let refund = false
  if (row.reservation.depositStatus === 'PAID') {
    refund = await ElMessageBox.confirm('是否退还定金？', '定金', {
      confirmButtonText: '退定金',
      cancelButtonText: '没收定金',
      distinguishCancelAndClose: true
    })
      .then(() => true)
      .catch(() => false)
  }
  await SvcApi.cancelReservation({
    reservationId: row.reservation.id,
    reason: value.trim(),
    refundDeposit: refund
  })
  ElMessage.success('已取消')
  await load()
}

// ==================== 标记爽约 ====================
const noShowDlg = reactive<{
  visible: boolean
  row?: ReservationViewVO
  due: boolean
  reason: string
  force: boolean
}>({ visible: false, due: true, reason: '', force: false })

const openNoShow = (row: ReservationViewVO) => {
  noShowDlg.row = row
  noShowDlg.due = Number(row.reservation.holdUntilUtc) <= Date.now()
  noShowDlg.reason = ''
  noShowDlg.force = false
  noShowDlg.visible = true
}

const doNoShow = async () => {
  if (!noShowDlg.row) return
  if (!noShowDlg.reason.trim()) {
    ElMessage.error('请填写爽约原因')
    return
  }
  if (!noShowDlg.due && !noShowDlg.force) {
    ElMessage.error('还没过保留时间，需勾选「经理强制」')
    return
  }
  const r = await SvcApi.markReservationNoShow({
    reservationId: noShowDlg.row.reservation.id,
    reason: noShowDlg.reason.trim(),
    force: !noShowDlg.due && noShowDlg.force
  })
  ElMessage.success(`已标记爽约，定金：${statusLabel(r.reservation.depositStatus)}`)
  noShowDlg.visible = false
  await load()
}

const goCashier = (sessionId: string) =>
  router.push({ path: '/moozu-front/cashier', query: { sessionId: String(sessionId) } })
</script>

<style scoped>
.timeline {
  overflow-x: auto;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
}

.tl-row {
  display: flex;
  min-width: 900px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.tl-head {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.tl-label {
  width: 90px;
  padding: 4px 8px;
  font-size: 13px;
  flex-shrink: 0;
  border-right: 1px solid var(--el-border-color-lighter);
}

.tl-track {
  position: relative;
  height: 28px;
  flex: 1;
}

.tl-hour {
  position: absolute;
  top: 6px;
  transform: translateX(-50%);
}

.tl-bar {
  position: absolute;
  top: 3px;
  height: 22px;
  padding: 0 4px;
  overflow: hidden;
  font-size: 12px;
  line-height: 22px;
  color: #fff;
  white-space: nowrap;
  cursor: pointer;
  background: var(--el-color-warning);
  border-radius: 3px;
}

.tl-bar.st-ARRIVED,
.tl-bar.st-COMPLETED {
  background: var(--el-color-success);
}

.tl-bar.st-CANCELLED,
.tl-bar.st-NO_SHOW {
  background: var(--el-color-info);
  opacity: 0.6;
}
</style>
