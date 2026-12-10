<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <template v-else>
      <el-form inline @submit.prevent>
        <el-form-item label="营业日">
          <el-date-picker
            v-model="date"
            type="date"
            value-format="YYYY-MM-DD"
            :clearable="false"
            style="width: 150px"
            @change="load"
          />
        </el-form-item>
        <el-form-item label="包房">
          <el-select
            v-model="roomId"
            clearable
            placeholder="全部"
            style="width: 120px"
            @change="load"
          >
            <el-option
              v-for="r in rooms"
              :key="r.roomId"
              :value="String(r.roomId)"
              :label="r.roomNo"
            />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button @click="load">查询</el-button>
        </el-form-item>
        <el-form-item label="核对会话">
          <el-input v-model="sessionId" placeholder="会话编号" style="width: 200px" />
          <el-button
            class="ml-4px"
            :disabled="!sessionId"
            data-testid="power-check"
            @click="doCheck"
            >开台 vs 通电</el-button
          >
        </el-form-item>
      </el-form>
      <el-table
        :data="intervals"
        size="small"
        data-testid="power-table"
        empty-text="没有通电记录（只有装了继电器的包房才有）"
      >
        <el-table-column label="包房" width="90">
          <template #default="{ row }">{{ roomNo(row.roomId) }}</template>
        </el-table-column>
        <el-table-column label="通电" width="160">
          <template #default="{ row }">{{ fmtTime(row.onAtUtc) }}</template>
        </el-table-column>
        <el-table-column label="断电" width="160">
          <template #default="{ row }">{{
            row.offAtUtc ? fmtTime(row.offAtUtc) : '通电中'
          }}</template>
        </el-table-column>
        <el-table-column label="时长" width="100">
          <template #default="{ row }">{{
            row.durationSeconds != null ? fmtMinutes(Math.round(row.durationSeconds / 60)) : '-'
          }}</template>
        </el-table-column>
        <el-table-column label="期望" width="90">
          <template #default="{ row }">{{ row.onDesired ? '开台期望' : '非期望' }}</template>
        </el-table-column>
        <el-table-column label="会话" min-width="170">
          <template #default="{ row }">
            <el-button v-if="row.sessionId" link type="primary" @click="checkOf(row.sessionId)">{{
              row.sessionId
            }}</el-button>
            <el-tag v-else size="small" type="danger">无开台</el-tag>
          </template>
        </el-table-column>
      </el-table>

      <el-card v-if="check" class="mt-12px" shadow="never" data-testid="power-check-result">
        <template #header>会话 {{ check.sessionId }} 开台与通电核对（{{ check.status }}）</template>
        <el-descriptions :column="3" border size="small">
          <el-descriptions-item label="开台">{{ fmtTime(check.openedAtUtc) }}</el-descriptions-item>
          <el-descriptions-item label="关台">{{ fmtTime(check.closedAtUtc) }}</el-descriptions-item>
          <el-descriptions-item label="开台时长">{{
            fmtMinutes(Math.round(check.openSeconds / 60))
          }}</el-descriptions-item>
          <el-descriptions-item label="会话内通电">{{
            fmtMinutes(Math.round(check.poweredSecondsInSession / 60))
          }}</el-descriptions-item>
          <el-descriptions-item label="会话内未通电">
            <span :class="{ 'text-orange-500': check.unpoweredSecondsInSession > 600 }">
              {{ fmtMinutes(Math.round(check.unpoweredSecondsInSession / 60)) }}
            </span>
          </el-descriptions-item>
          <el-descriptions-item label="会话外通电（可疑）">
            <span :class="{ 'text-red-500 font-bold': check.poweredSecondsOutsideSession > 300 }">
              {{ fmtMinutes(Math.round(check.poweredSecondsOutsideSession / 60)) }}
            </span>
          </el-descriptions-item>
        </el-descriptions>
      </el-card>
    </template>
  </ContentWrap>
</template>

<script lang="ts" setup>
import { ref } from 'vue'
import * as Api from '@/api/moozu'
import type { RoomStatusVO } from '@/api/moozu'
import * as DeviceApi from '@/api/moozu/device'
import type { PowerIntervalVO, SessionPowerCheckVO } from '@/api/moozu/device'
import { fmtMinutes } from '@/views/moozu/common'
import { fmtTime, useStoreDay } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'MoozuDevicePower' })

const date = useStoreDay()
const roomId = ref('')
const sessionId = ref('')
const rooms = ref<RoomStatusVO[]>([])
const intervals = ref<PowerIntervalVO[]>([])
const check = ref<SessionPowerCheckVO>()

const roomNo = (id: string) =>
  rooms.value.find((r) => String(r.roomId) === String(id))?.roomNo || id

const load = async () => {
  intervals.value = await DeviceApi.listPowerIntervals(date.value, roomId.value)
}
const { storeId } = useStorePage(async () => {
  rooms.value = (await Api.getRoomStatus()).rooms
  await load()
})

const doCheck = async () => {
  check.value = await DeviceApi.checkSessionPower(sessionId.value.trim())
}
const checkOf = async (id: string) => {
  sessionId.value = String(id)
  await doCheck()
}
</script>
