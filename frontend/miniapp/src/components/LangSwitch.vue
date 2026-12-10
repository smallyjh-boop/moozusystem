<template>
  <view class="lang">
    <text
      v-for="l in LOCALES"
      :key="l.code"
      :class="['lang-item', { active: l.code === locale }]"
      @click="setLocale(l.code)"
    >
      {{ l.label }}
    </text>
  </view>
</template>

<script setup lang="ts">
import { LOCALES, locale, setLocale } from '@/locale'
</script>

<style scoped>
.lang {
  display: flex;
  gap: 8px;
  justify-content: flex-end;
}
.lang-item {
  font-size: 12px;
  padding: 2px 8px;
  border-radius: 10px;
  color: #6b6780;
  border: 1px solid #dcd8e8;
}
.lang-item.active {
  color: #fff;
  background: #6b4fbb;
  border-color: #6b4fbb;
}
</style>
