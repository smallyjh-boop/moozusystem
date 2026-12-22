<template>
  <div
    v-for="(page, pi) in pages"
    :key="pi"
    class="sticker-page"
    :style="{ width: mm(size.page[0]), height: mm(size.page[1]) }"
  >
    <div
      v-for="(s, i) in page"
      :key="s.roomId"
      class="sticker"
      :class="['sticker--' + size.key, { 'sticker--cut': size.cut }]"
      :style="cellStyle(i)"
      :data-room="s.roomNo"
    >
      <div class="sticker__head">
        <span class="sticker__store">{{ sheet.storeName }}</span>
        <span class="sticker__room">{{ s.roomNo }}</span>
      </div>
      <div class="sticker__main">
        <img v-if="s.image" class="sticker__qr" :src="s.image" alt="" />
        <QrSvg v-else-if="s.text" class="sticker__qr" :text="s.text" level="Q" />
        <div class="sticker__main-text">
          <div class="sticker__zh">{{ s.image ? '微信扫码' : '扫码' }} 点歌 · 点单 · 看账单</div>
          <div class="sticker__en"
            >Scan {{ s.image ? 'with WeChat ' : '' }}for songs, orders &amp; bill</div
          >
        </div>
      </div>
      <div v-if="sheet.wifiText || s.offlineText" class="sticker__side">
        <div
          v-if="sheet.wifiText"
          class="sticker__small"
          :class="{ 'sticker__small--long': longWifi }"
        >
          <QrSvg class="sticker__small-qr" :text="sheet.wifiText" level="M" />
          <div class="sticker__small-text">
            <b>{{ s.offlineText ? '① ' : '' }}相机扫码连 Wi-Fi</b>
            <span class="sticker__wifi">{{ sheet.wifiSsid }}</span>
            <span v-if="passwordText" class="sticker__wifi">密码 {{ passwordText }}</span>
          </div>
        </div>
        <div v-if="s.offlineText" class="sticker__small">
          <QrSvg class="sticker__small-qr" :text="s.offlineText" level="M" />
          <div class="sticker__small-text">
            <b>{{ sheet.wifiText ? '② ' : '' }}没有手机信号时扫这个</b>
            <span>先连店内 Wi-Fi，再扫码点单</span>
            <span>No signal? Join Wi-Fi, scan here</span>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script lang="ts" setup>
import { computed } from 'vue'
import type { StickerSheetVO, StickerVO } from '@/api/moozu/roomCode'
import QrSvg from './QrSvg.vue'
import type { StickerSize } from './sizes'

defineOptions({ name: 'StickerPages' })

const props = defineProps<{ sheet: StickerSheetVO; size: StickerSize }>()

/** 太长的密码没人会手输，印出来还会挤掉别的内容：只留二维码 */
const passwordText = computed(() =>
  (props.sheet.wifiPassword || '').length <= 24 ? props.sheet.wifiPassword : ''
)

const longWifi = computed(
  () => (passwordText.value || '').length > 14 || (props.sheet.wifiSsid || '').length > 16
)

const mm = (n: number) => n + 'mm'

const pages = computed(() => {
  const per = props.size.cols * props.size.rows
  const out: StickerVO[][] = []
  for (let i = 0; i < props.sheet.stickers.length; i += per)
    out.push(props.sheet.stickers.slice(i, i + per))
  return out
})

const cellStyle = (i: number) => {
  const { cell, cols, offset, gapX } = props.size
  return {
    left: mm(offset[0] + (i % cols) * (cell[0] + gapX)),
    top: mm(offset[1] + Math.floor(i / cols) * cell[1]),
    width: mm(cell[0]),
    height: mm(cell[1])
  }
}
</script>

<style lang="scss" scoped>
.sticker-page {
  position: relative;
  overflow: hidden;
  color: #000;
  background: #fff;
}

.sticker {
  position: absolute;
  display: grid;
  padding: 4.5mm 5mm;
  overflow: hidden;
  font-family: 'PingFang SC', 'Microsoft YaHei', 'Noto Sans CJK SC', sans-serif;
  line-height: 1.25;
  box-sizing: border-box;

  &--cut {
    outline: 0.1mm dashed #999;
  }

  &__head {
    display: flex;
    min-width: 0;
    align-items: baseline;
    justify-content: space-between;
    gap: 2mm;
  }

  &__store {
    overflow: hidden;
    font-size: 3.6mm;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  &__room {
    font-size: 7mm;
    font-weight: 700;
    line-height: 1;
    white-space: nowrap;
  }

  &__main {
    display: flex;
    min-width: 0;
    min-height: 0;
    flex-direction: column;
    align-items: center;
  }

  &__qr {
    display: block;
    flex: none;
  }

  &__main-text {
    text-align: center;
  }

  &__zh {
    font-size: 3.4mm;
    font-weight: 700;
    white-space: nowrap;
  }

  &__en {
    font-size: 2.4mm;
    white-space: nowrap;
  }

  &__side {
    display: flex;
    min-width: 0;
    min-height: 0;
  }

  &__small {
    display: flex;
    min-width: 0;
  }

  &__small-qr {
    display: block;
    flex: none;
  }

  &__small-text {
    display: flex;
    min-width: 0;
    font-size: 2.4mm;
    flex-direction: column;
    overflow-wrap: anywhere;

    b {
      font-size: 2.7mm;
    }
  }

  &__wifi {
    font-size: 2.5mm;
  }

  // 名称或密码较长：缩小字号，保证放得下
  .sticker__small--long .sticker__wifi {
    font-size: 1.9mm;
    line-height: 1.1;
  }

  // 横版（A4 两种）：左边主码，右边 Wi-Fi + 断网码上下排
  &--a4-8,
  &--a4-label8 {
    grid-template-columns: 1fr;
    grid-template-rows: auto 1fr;
    gap: 1mm 2mm;

    &:has(.sticker__side) {
      grid-template-columns: 48mm 1fr;
    }

    .sticker__head {
      grid-column: 1 / -1;
    }

    .sticker__qr {
      width: 47mm;
      height: 47mm;
    }

    .sticker__side {
      flex-direction: column;
      justify-content: space-between;
    }

    .sticker__small {
      align-items: center;
      gap: 0.5mm;
    }

    .sticker__small-qr {
      width: 26mm;
      height: 26mm;
    }
  }

  &--a4-label8 {
    padding: 3mm 3.5mm;

    .sticker__qr {
      width: 45mm;
      height: 45mm;
    }
  }

  // A6 竖版台卡：上面大主码，下面两个小码并排
  &--a6 {
    padding: 7mm;
    grid-template-rows: auto auto 1fr;
    row-gap: 2mm;

    .sticker__store {
      font-size: 4mm;
      white-space: normal;
    }

    .sticker__room {
      font-size: 11mm;
    }

    .sticker__qr {
      width: 72mm;
      height: 72mm;
    }

    .sticker__zh {
      font-size: 5mm;
    }

    .sticker__en {
      font-size: 3.4mm;
    }

    .sticker__side {
      justify-content: space-around;
      gap: 4mm;
    }

    .sticker__small {
      width: 42mm;
      flex-direction: column;
      align-items: center;
    }

    .sticker__small-qr {
      width: 27mm;
      height: 27mm;
    }

    .sticker__small-text {
      font-size: 2.5mm;
      text-align: center;

      b {
        font-size: 2.9mm;
      }
    }
  }

  // 80 毫米方形：上面主码，下面两个小码各占一半
  &--sq80 {
    padding: 3mm;
    grid-template-columns: 1fr;
    grid-template-rows: auto 1fr;
    gap: 1mm;

    &:has(.sticker__side) {
      grid-template-columns: 47mm 1fr;
    }

    .sticker__head {
      grid-column: 1 / -1;
    }

    .sticker__main {
      justify-content: center;
    }

    .sticker__qr {
      width: 46mm;
      height: 46mm;
    }

    .sticker__side {
      flex-direction: column;
      justify-content: space-between;
    }

    .sticker__small {
      flex-direction: column;
      align-items: center;
    }

    .sticker__small-qr {
      width: 21.5mm;
      height: 21.5mm;
    }

    .sticker__small-text {
      font-size: 2.1mm;
      line-height: 1.15;
      text-align: center;

      b {
        font-size: 2.3mm;
      }
    }

    .sticker__small:not(.sticker__small--long) .sticker__wifi {
      font-size: 2.2mm;
    }
  }

  // 没有小码时主码放大居中
  &--a4-8:not(:has(.sticker__side)) .sticker__qr,
  &--a4-label8:not(:has(.sticker__side)) .sticker__qr {
    width: 48mm;
    height: 48mm;
  }

  &--sq80:not(:has(.sticker__side)) .sticker__qr {
    width: 56mm;
    height: 56mm;
  }
}
</style>
