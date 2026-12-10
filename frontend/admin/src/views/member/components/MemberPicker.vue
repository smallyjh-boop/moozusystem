<template>
  <!-- 选会员：输入完整手机号按盲索引精确查找；输入昵称按后端模糊查询 -->
  <el-select
    :model-value="modelValue"
    filterable
    remote
    clearable
    :remote-method="search"
    :loading="loading"
    placeholder="输入手机号（完整）或昵称"
    style="width: 260px"
    v-bind="$attrs"
    @update:model-value="onChange"
    @visible-change="(v: boolean) => v && options.length === 0 && search('')"
  >
    <el-option v-for="m in options" :key="m.id" :label="label(m)" :value="String(m.id)" />
  </el-select>
</template>

<script lang="ts" setup>
import { ref } from 'vue'
import * as MemberApi from '@/api/moozu/member'
import type { MemberVO } from '@/api/moozu/member'

defineOptions({ name: 'MemberPicker', inheritAttrs: false })

defineProps<{ modelValue?: string }>()
const emit = defineEmits<{
  (e: 'update:modelValue', v: string | undefined): void
  (e: 'change', m: MemberVO | undefined): void
}>()

const options = ref<MemberVO[]>([])
const loading = ref(false)
const label = (m: MemberVO) => `${m.nickname || '未命名'} · ${m.mobileMasked}${m.levelName ? ' · ' + m.levelName : ''}`

const search = async (q: string) => {
  loading.value = true
  try {
    const query = (q || '').trim()
    if (/^\d{6,20}$/.test(query)) {
      const m = await MemberApi.findMemberByMobile(query)
      options.value = m ? [m] : []
    } else {
      // 昵称由后端模糊查（全品牌，不限于最近的会员）；空输入列出最近 50 位
      const page = await MemberApi.getMemberPage({ pageNo: 1, pageSize: 50, nickname: query || undefined })
      options.value = page.list || []
    }
  } catch {
    options.value = []
  } finally {
    loading.value = false
  }
}

const onChange = (v: string | undefined) => {
  emit('update:modelValue', v || undefined)
  emit(
    'change',
    options.value.find((m) => String(m.id) === String(v))
  )
}
</script>
