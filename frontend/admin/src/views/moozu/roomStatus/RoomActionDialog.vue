<template>
  <el-dialog
    v-model="visible"
    :title="room ? `${room.roomNo} · ${statusLabel}` : ''"
    width="560px"
    data-testid="room-action-dialog"
    @closed="mode = ''"
  >
    <template v-if="room">
      <el-descriptions :column="2" size="small" border class="mb-12px">
        <el-descriptions-item label="房型">{{ ROOM_TYPES[room.roomType] || room.roomType }}</el-descriptions-item>
        <el-descriptions-item label="楼层">{{ room.floorName || '-' }}</el-descriptions-item>
        <template v-if="room.sessionId">
          <el-descriptions-item label="会话">{{ room.sessionId }}</el-descriptions-item>
          <el-descriptions-item label="人数">{{ room.guestCount }}</el-descriptions-item>
          <el-descriptions-item label="开台时长">{{ fmtMinutes(room.openMinutes) }}</el-descriptions-item>
          <el-descriptions-item label="应收预估">
            {{ fmtMoney(room.estimatedDue, room.currency) }}
          </el-descriptions-item>
        </template>
      </el-descriptions>
      <div v-if="room.overlays.length" class="mb-12px">
        <el-tag v-for="o in room.overlays" :key="o" :type="OVERLAYS[o]?.type" class="mr-4px">
          {{ OVERLAYS[o]?.label || o }}
        </el-tag>
      </div>

      <!-- 操作按钮 -->
      <div class="flex flex-wrap gap-8px">
        <template v-if="!room.sessionId && room.baseStatus !== 'MAINTENANCE'">
          <el-button type="primary" data-testid="action-open" @click="mode = 'open'">开台</el-button>
        </template>
        <template v-if="room.sessionId && room.sessionStatus === 'OPEN'">
          <el-button type="primary" data-testid="action-add-item" @click="openAddItem">加单</el-button>
          <el-button data-testid="action-transfer" @click="mode = 'transfer'">转房</el-button>
          <el-button data-testid="action-merge" @click="mode = 'merge'">并房</el-button>
          <el-button type="success" data-testid="action-settle" @click="goCashier(true)">结账</el-button>
          <el-button type="danger" plain data-testid="action-cancel" @click="mode = 'cancel'">误开台取消</el-button>
        </template>
        <template v-if="room.sessionId && room.sessionStatus === 'SETTLING'">
          <el-button type="success" data-testid="action-pay" @click="goCashier(false)">收款</el-button>
          <el-button data-testid="action-cancel-settle" @click="doCancelSettle">取消结账</el-button>
        </template>
        <el-button v-if="room.sessionId" link type="primary" @click="goCashier(false)">查看账单</el-button>
      </div>

      <!-- 开台 -->
      <el-form v-if="mode === 'open'" class="mt-16px" label-width="80px" @submit.prevent>
        <el-form-item label="人数">
          <el-input-number v-model="guestCount" :min="1" :max="50" data-testid="open-guest-count" />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="busy" data-testid="open-confirm" @click="doOpen">确认开台</el-button>
        </el-form-item>
      </el-form>

      <!-- 加单 -->
      <el-form v-if="mode === 'addItem'" class="mt-16px" label-width="80px" @submit.prevent>
        <el-form-item label="类型">
          <el-radio-group v-model="item.itemType">
            <el-radio value="PRODUCT">商品</el-radio>
            <el-radio value="SERVICE">服务/技师钟</el-radio>
            <el-radio value="ADJUST">调整</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="名称">
          <el-input v-model="item.name" placeholder="如：啤酒" data-testid="item-name" />
        </el-form-item>
        <el-form-item label="数量">
          <el-input-number v-model="item.quantity" :min="1" :max="999" data-testid="item-qty" />
        </el-form-item>
        <el-form-item label="单价（元）">
          <el-input v-model="item.unitPrice" placeholder="如 25 或 25.50" data-testid="item-price" />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="busy" data-testid="item-confirm" @click="doAddItem">确认加单</el-button>
        </el-form-item>
      </el-form>

      <!-- 转房 -->
      <el-form v-if="mode === 'transfer'" class="mt-16px" label-width="80px" @submit.prevent>
        <el-form-item label="转到">
          <el-select v-model="toRoomId" filterable placeholder="选择空闲包房" style="width: 240px">
            <el-option v-for="r in idleRooms" :key="r.roomId" :label="r.roomNo" :value="r.roomId" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="busy" :disabled="!toRoomId" @click="doTransfer">确认转房</el-button>
        </el-form-item>
      </el-form>

      <!-- 并房 -->
      <el-form v-if="mode === 'merge'" class="mt-16px" label-width="100px" @submit.prevent>
        <el-form-item label="并入到">
          <el-select v-model="mergeTarget" placeholder="选择目标包房（统一结账）" style="width: 240px">
            <el-option
              v-for="r in mergeCandidates"
              :key="r.roomId"
              :label="`${r.roomNo}（会话 ${r.sessionId}）`"
              :value="r.sessionId!"
            />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="busy" :disabled="!mergeTarget" @click="doMerge">确认并房</el-button>
        </el-form-item>
      </el-form>

      <!-- 误开台取消 -->
      <el-form v-if="mode === 'cancel'" class="mt-16px" label-width="80px" @submit.prevent>
        <el-alert
          type="warning"
          :closable="false"
          show-icon
          class="mb-12px"
          title="开台后宽限期内且没有明细可直接取消；否则需要店长授权并填写原因（防飞单审计）"
        />
        <el-form-item label="原因">
          <el-input v-model="cancelReason" maxlength="255" placeholder="授权取消必填" />
        </el-form-item>
        <el-form-item>
          <el-button type="danger" :loading="busy" @click="doCancel">确认取消</el-button>
        </el-form-item>
      </el-form>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import * as Api from '@/api/moozu'
import type { RoomStatusVO } from '@/api/moozu'
import {
  BASE_STATUS,
  OVERLAYS,
  ROOM_TYPES,
  fmtMinutes,
  fmtMoney,
  toMinorUnits,
  IdempotentAction
} from '../common'

defineOptions({ name: 'RoomActionDialog' })

const props = defineProps<{ rooms: RoomStatusVO[] }>()
const emit = defineEmits<{ (e: 'changed'): void }>()

const router = useRouter()
const actions = new IdempotentAction()
const visible = ref(false)
const room = ref<RoomStatusVO>()
const mode = ref('')
const busy = ref(false)
const guestCount = ref(2)
const item = reactive({ itemType: 'PRODUCT', name: '', quantity: 1, unitPrice: '' })
const toRoomId = ref<string>()
const mergeTarget = ref<string>()
const cancelReason = ref('')

const statusLabel = computed(() => (room.value ? BASE_STATUS[room.value.baseStatus]?.label : ''))
const idleRooms = computed(() => props.rooms.filter((r) => r.baseStatus === 'IDLE'))
const mergeCandidates = computed(() =>
  props.rooms.filter(
    (r) =>
      r.sessionId &&
      r.sessionStatus === 'OPEN' &&
      r.sessionId === r.occupyingSessionId &&
      r.sessionId !== room.value?.sessionId
  )
)

const open = (r: RoomStatusVO) => {
  room.value = r
  mode.value = ''
  toRoomId.value = undefined
  mergeTarget.value = undefined
  cancelReason.value = ''
  visible.value = true
}
defineExpose({ open })

const done = (msg: string) => {
  ElMessage.success(msg)
  visible.value = false
  emit('changed')
}

const guard = async (fn: () => Promise<void>) => {
  busy.value = true
  try {
    await fn()
  } finally {
    busy.value = false
  }
}

const doOpen = () =>
  guard(async () => {
    const r = room.value!
    await actions.run('open:' + r.roomId, (idempotencyKey) =>
      Api.openSession({ roomId: r.roomId, guestCount: guestCount.value, idempotencyKey })
    )
    done(`${r.roomNo} 已开台`)
  })

const openAddItem = () => {
  actions.reset('addItem:' + room.value?.sessionId)
  Object.assign(item, { itemType: 'PRODUCT', name: '', quantity: 1, unitPrice: '' })
  mode.value = 'addItem'
}

const doAddItem = () =>
  guard(async () => {
    const r = room.value!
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
    await actions.run('addItem:' + r.sessionId, (idempotencyKey) =>
      Api.addBillItem({
        sessionId: r.sessionId!,
        itemType: item.itemType,
        name: item.name.trim(),
        quantity: item.quantity,
        unitPrice,
        idempotencyKey
      })
    )
    done(`已加单：${item.name} × ${item.quantity}`)
  })

const doTransfer = () =>
  guard(async () => {
    await Api.transferSession({ sessionId: room.value!.sessionId!, toRoomId: toRoomId.value! })
    done('转房成功')
  })

const doMerge = () =>
  guard(async () => {
    await Api.mergeSession({ targetSessionId: mergeTarget.value!, sourceSessionId: room.value!.sessionId! })
    done('并房成功，结账时由目标包房统一结')
  })

const doCancel = () =>
  guard(async () => {
    const r = room.value!
    await actions.run('cancel:' + r.sessionId, (idempotencyKey) =>
      Api.cancelSession({ sessionId: r.sessionId!, reason: cancelReason.value || undefined, idempotencyKey })
    )
    done('已取消开台')
  })

const doCancelSettle = () =>
  guard(async () => {
    await Api.cancelSettle(room.value!.billId!)
    done('已取消结账')
  })

const goCashier = (settle: boolean) => {
  const sessionId = room.value!.sessionId
  visible.value = false
  router.push({ path: '/moozu-front/cashier', query: { sessionId, settle: settle ? '1' : undefined } })
}
</script>
