<template>
  <view
    :class="['hold', 'hold-' + kind, { 'hold-busy': disabled }]"
    :data-testid="testid"
    @touchstart="onTouchStart"
    @touchend="cancel"
    @touchcancel="cancel"
    @mousedown="onMouseDown"
    @mouseup="cancel"
    @mouseleave="cancel"
  >
    <view class="hold-fill" :style="{ width: Math.round(progress * 100) + '%' }" />
    <text class="hold-label">{{ label }}</text>
    <text class="hold-hint">{{ hint }}</text>
  </view>
</template>

<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue'

/**
 * 长按确认按钮（手表版）：按住 duration 毫秒才触发 done，按住期间底色从左往右填满作为进度提示，中途松手取消。
 * 同时支持触摸和鼠标（H5 触摸后浏览器会补发鼠标事件，触摸后 800 毫秒内的鼠标按下忽略）。
 */
const props = withDefaults(
  defineProps<{ label: string; hint?: string; kind?: 'primary' | 'danger'; testid?: string; disabled?: boolean; duration?: number }>(),
  { hint: '', kind: 'primary', testid: undefined, disabled: false, duration: 1000 }
)
const emit = defineEmits<{ (e: 'done'): void }>()

const progress = ref(0)
let timer: ReturnType<typeof setInterval> | null = null
let startedAt = 0
let lastTouch = 0

function begin() {
  if (props.disabled || timer) return
  startedAt = Date.now()
  progress.value = 0.01
  timer = setInterval(() => {
    const p = (Date.now() - startedAt) / props.duration
    if (p >= 1) {
      stop()
      emit('done')
    } else {
      progress.value = p
    }
  }, 40)
}

function stop() {
  if (timer) clearInterval(timer)
  timer = null
  progress.value = 0
}

function onTouchStart() {
  lastTouch = Date.now()
  begin()
}

function onMouseDown() {
  if (Date.now() - lastTouch < 800) return
  begin()
}

function cancel() {
  if (timer) stop()
}

onBeforeUnmount(stop)
</script>

<style scoped>
.hold {
  position: relative;
  overflow: hidden;
  border-radius: calc(var(--u, 1vmin) * 4);
  color: #fff;
  text-align: center;
  display: flex;
  flex-direction: column;
  justify-content: center;
  user-select: none;
  -webkit-user-select: none;
  -webkit-touch-callout: none;
}
.hold-primary {
  background: #2f7d4f;
}
.hold-danger {
  background: #b3363b;
}
.hold-busy {
  opacity: 0.45;
}
.hold-fill {
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  background: rgba(255, 255, 255, 0.35);
}
.hold-label {
  position: relative;
  font-size: calc(var(--u, 1vmin) * 9);
  font-weight: 700;
  line-height: 1.1;
}
.hold-hint {
  position: relative;
  font-size: calc(var(--u, 1vmin) * 4);
  opacity: 0.8;
}
</style>
