<template>
  <image class="qr" :src="src" mode="aspectFit" :style="{ width: size + 'px', height: size + 'px' }" />
</template>

<script setup lang="ts">
import { computed } from 'vue'
import qrcode from 'qrcode-generator'

// 纯 JS 生成二维码 GIF data URL（不依赖 DOM / canvas，H5 与小程序 <image> 都能显示）
const props = withDefaults(defineProps<{ text: string; size?: number }>(), { size: 200 })

const src = computed(() => {
  const qr = qrcode(0, 'M')
  qr.addData(props.text)
  qr.make()
  const cell = Math.max(2, Math.floor(props.size / (qr.getModuleCount() + 8)))
  return qr.createDataURL(cell, cell * 4)
})
</script>

<style scoped>
.qr {
  display: block;
  margin: 0 auto;
  background: #fff;
}
</style>
