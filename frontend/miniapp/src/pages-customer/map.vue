<template>
  <view class="container">
    <view v-if="error" class="error">{{ error }}</view>
    <view v-if="demo" class="demo-banner">{{ t('common.demoData') }}</view>

    <view class="card">
      <text class="card-title">{{ t('map.findRoom') }}</text>
      <view class="find">
        <input v-model="keyword" class="input find-input" :placeholder="t('map.findPlaceholder')" data-testid="find-input" />
        <view class="btn btn-small" data-testid="find-btn" @click="find">{{ t('map.find') }}</view>
      </view>
      <view class="find">
        <input v-model="locCode" class="input find-input" :placeholder="t('map.locatorPlaceholder')" />
        <view class="btn btn-small btn-ghost" @click="locate">{{ t('map.locate') }}</view>
      </view>
      <view v-if="guide" class="guide" data-testid="map-guide">{{ guide }}</view>
    </view>

    <view v-if="maps.length > 1" class="tabs">
      <view
        v-for="(m, i) in maps"
        :key="m.floorId"
        :class="['tab', { active: i === active }]"
        @click="active = i"
      >
        {{ m.floorName || m.floorNo + 'F' }}
      </view>
    </view>

    <view v-if="current" class="card" data-testid="floor-map">
      <FloorMap
        :key="current.floorId"
        :map="current"
        :my-room-id="room?.roomId"
        :target-room-no="target"
        :here="hereOnCurrent"
        @select="onSelect"
      />
      <view class="legend muted">
        <text class="lg lg-mine"></text>{{ t('map.myRoom') }}
        <text class="lg lg-target"></text>{{ t('map.target') }}
      </view>
    </view>
    <view v-else-if="!loading" class="muted">{{ t('map.notPublished') }}</view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import FloorMap from '@/components/FloorMap.vue'
import {
  listCustomerFloorMaps,
  resolveLocator,
  type CustomerFloorMap,
  type MapElement,
  type MapLocator,
  type RoomInfo
} from '@/api/customer'
import { getCustomer } from '@/api/context'
import { t } from '@/locale'
import { currentRoom } from './room-cache'

const maps = ref<CustomerFloorMap[]>([])
const active = ref(0)
const room = ref<RoomInfo | null>(null)
const keyword = ref('')
const locCode = ref('')
const target = ref('')
const guide = ref('')
const here = ref<(MapLocator & { floorId: string | number }) | null>(null)
const error = ref('')
const loading = ref(true)
const demo = ref(false)

const current = computed(() => maps.value[active.value])
const hereOnCurrent = computed(() =>
  here.value && current.value && String(here.value.floorId) === String(current.value.floorId) ? here.value : null
)

onLoad(async () => {
  try {
    room.value = await currentRoom()
    demo.value = !!room.value.demo
    maps.value = await listCustomerFloorMaps()
    const idx = maps.value.findIndex((m) => String(m.floorId) === String(room.value?.floorId))
    active.value = idx >= 0 ? idx : 0
    const mine = findElement((e) => String(e.roomId) === String(room.value?.roomId))
    if (mine) guide.value = mine.el.guide || ''
    const loc = getCustomer()?.locator
    if (loc) {
      locCode.value = loc
      await locate()
    }
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    loading.value = false
  }
})

function findElement(pred: (e: MapElement) => boolean): { idx: number; el: MapElement } | null {
  for (let i = 0; i < maps.value.length; i++) {
    const el = maps.value[i].elements.find((e) => e.type === 'ROOM' && pred(e))
    if (el) return { idx: i, el }
  }
  return null
}

function find() {
  const k = keyword.value.trim().toUpperCase()
  if (!k) return
  const hit = findElement((e) => (e.roomNo || e.label || '').toUpperCase() === k)
  if (!hit) {
    guide.value = t('map.notFound', { room: k })
    target.value = ''
    return
  }
  active.value = hit.idx
  target.value = hit.el.roomNo || hit.el.label || ''
  guide.value = hit.el.guide || t('map.onFloor', { floor: maps.value[hit.idx].floorName || '' })
}

async function locate() {
  const code = locCode.value.trim()
  if (!code) return
  try {
    const r = await resolveLocator(code)
    here.value = { ...r.locator, floorId: r.locator.floorId }
    const idx = maps.value.findIndex((m) => String(m.floorId) === String(r.locator.floorId))
    if (idx >= 0) active.value = idx
  } catch (e) {
    error.value = (e as Error).message
  }
}

function onSelect(el: MapElement) {
  if (el.type === 'ROOM') {
    target.value = el.roomNo || el.label || ''
    guide.value = el.guide || ''
  }
}
</script>

<style scoped>
.find {
  display: flex;
  align-items: center;
}
.find-input {
  flex: 1;
}
.guide {
  margin-top: 6px;
  color: #3b2a63;
  background: #f1edfb;
  padding: 8px;
  border-radius: 6px;
}
.legend {
  margin-top: 8px;
  display: flex;
  align-items: center;
  gap: 4px;
}
.lg {
  display: inline-block;
  width: 12px;
  height: 12px;
  border-radius: 2px;
  margin-left: 8px;
}
.lg-mine {
  background: #6b4fbb;
}
.lg-target {
  background: #ffcf5c;
}
</style>
