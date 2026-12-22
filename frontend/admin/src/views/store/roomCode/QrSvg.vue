<template>
  <svg
    :viewBox="`0 0 ${qr.size} ${qr.size}`"
    shape-rendering="crispEdges"
    xmlns="http://www.w3.org/2000/svg"
  >
    <rect width="100%" height="100%" fill="#fff" />
    <path :d="qr.path" fill="#000" />
  </svg>
</template>

<script lang="ts" setup>
// 打印用二维码：与公共 Qrcode 组件同一个库（qrcode，离线生成），但输出矢量，按毫米打印不会糊
import QRCode from 'qrcode'
import { computed } from 'vue'

defineOptions({ name: 'QrSvg' })

const props = defineProps<{ text: string; level: 'M' | 'Q' }>()

/** 四周留白（静区）4 个模块，是二维码标准要求的最小值 */
const QUIET = 4

const qr = computed(() => {
  const { modules } = QRCode.create(props.text, { errorCorrectionLevel: props.level })
  let path = ''
  for (let y = 0; y < modules.size; y++) {
    for (let x = 0; x < modules.size; x++) {
      if (!modules.get(y, x)) continue
      const start = x
      while (x + 1 < modules.size && modules.get(y, x + 1)) x++
      path += `M${start + QUIET} ${y + QUIET}h${x - start + 1}v1h${start - x - 1}z`
    }
  }
  return { size: modules.size + QUIET * 2, path }
})
</script>
