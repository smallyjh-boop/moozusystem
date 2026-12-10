<template>
  <!-- 顾客版楼层地图：用普通 view 绝对定位渲染（H5 与小程序通用，不依赖 canvas）；按容器宽度等比缩放 -->
  <view class="fm" :style="{ height: canvasH * scale + 'px' }">
    <view
      v-for="el in rects"
      :key="el.id"
      :class="['fm-el', 'fm-' + el.type.toLowerCase(), { 'fm-mine': isMine(el), 'fm-target': isTarget(el) }]"
      :data-room-no="el.roomNo || ''"
      :style="{
        left: el.x * scale + 'px',
        top: el.y * scale + 'px',
        width: (el.width || 40) * scale + 'px',
        height: (el.height || 40) * scale + 'px',
        transform: el.rotation ? 'rotate(' + el.rotation + 'deg)' : '',
        transformOrigin: 'left top'
      }"
      @click="$emit('select', el)"
    >
      <text class="fm-label">{{ el.roomNo || el.label || typeName(el.type) }}</text>
      <text v-if="isMine(el)" class="fm-badge">{{ t('map.myRoom') }}</text>
    </view>
    <view
      v-if="here"
      class="fm-here"
      :style="{ left: here.x * scale - 10 + 'px', top: here.y * scale - 10 + 'px' }"
    >
      <view class="fm-arrow" :style="{ transform: 'rotate(' + (here.headingDeg || 0) + 'deg)' }">▲</view>
      <text class="fm-here-text">{{ t('map.youAreHere') }}</text>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, getCurrentInstance, onMounted, ref } from 'vue'
import type { CustomerFloorMap, MapElement, MapLocator } from '@/api/customer'
import { t } from '@/locale'

const props = defineProps<{
  map: CustomerFloorMap
  myRoomId?: string | number
  targetRoomNo?: string
  here?: MapLocator | null
}>()
defineEmits<{ (e: 'select', el: MapElement): void }>()

const width = ref(340)
const canvasW = computed(() => props.map.canvas?.width || 800)
const canvasH = computed(() => props.map.canvas?.height || 500)
const scale = computed(() => width.value / canvasW.value)
// 多边形元素先按外接矩形显示（顾客版够用）
const rects = computed(() =>
  props.map.elements.map((e) => {
    if (e.shape === 'POLYGON' && !e.width) {
      return { ...e, width: 40, height: 40 }
    }
    return e
  })
)

const isMine = (el: MapElement) =>
  el.type === 'ROOM' && props.myRoomId !== undefined && String(el.roomId) === String(props.myRoomId)
const isTarget = (el: MapElement) =>
  !!props.targetRoomNo && el.type === 'ROOM' && (el.roomNo || el.label) === props.targetRoomNo
const typeName = (type: string) => t('map.type.' + type)

onMounted(() => {
  const inst = getCurrentInstance()
  uni
    .createSelectorQuery()
    .in(inst?.proxy)
    .select('.fm')
    .boundingClientRect((r) => {
      const rect = r as UniApp.NodeInfo | null
      if (rect && rect.width) width.value = rect.width
    })
    .exec()
})
</script>

<style scoped>
.fm {
  position: relative;
  width: 100%;
  background: #fbfaff;
  border: 1px solid #e3e0ee;
  border-radius: 8px;
  overflow: hidden;
}
.fm-el {
  position: absolute;
  box-sizing: border-box;
  border: 1px solid #c9c3dc;
  border-radius: 4px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  overflow: hidden;
}
.fm-room {
  background: #ece8f7;
}
.fm-corridor {
  background: #f4f4f4;
  border-style: dashed;
}
.fm-restroom,
.fm-exit,
.fm-elevator,
.fm-stairs,
.fm-front_desk,
.fm-bar,
.fm-landmark {
  background: #e7f4ee;
}
.fm-mine {
  background: #6b4fbb;
  border-color: #3b2a63;
}
.fm-mine .fm-label,
.fm-mine .fm-badge {
  color: #fff;
}
.fm-target {
  background: #ffcf5c;
  border: 2px solid #e09b00;
}
.fm-label {
  font-size: 11px;
  color: #3b2a63;
}
.fm-badge {
  font-size: 9px;
}
.fm-here {
  position: absolute;
  width: 20px;
  height: 20px;
  display: flex;
  flex-direction: column;
  align-items: center;
}
.fm-arrow {
  color: #e5484d;
  font-size: 16px;
  line-height: 20px;
}
.fm-here-text {
  font-size: 10px;
  color: #e5484d;
  white-space: nowrap;
  background: rgba(255, 255, 255, 0.85);
  padding: 0 2px;
}
</style>
