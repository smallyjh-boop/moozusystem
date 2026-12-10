<template>
  <el-select
    :model-value="modelValue"
    filterable
    allow-create
    default-first-option
    clearable
    placeholder="选账单 / 输入账单编号"
    style="width: 300px"
    data-testid="bill-picker"
    @update:model-value="(v: string) => emit('update:modelValue', v ? String(v) : '')"
    @visible-change="(open: boolean) => open && load()"
  >
    <el-option v-for="o in options" :key="o.billId" :value="o.billId" :label="o.label">
      <span>{{ o.label }}</span>
      <span class="ml-8px text-12px text-gray-400">{{ o.billId }}</span>
    </el-option>
  </el-select>
</template>

<script lang="ts" setup>
import { onMounted, ref } from 'vue'
import * as Api from '@/api/moozu'
import { getStoreId } from '@/utils/auth'
import { getRecentBills } from './labels'

defineOptions({ name: 'MoozuBillPicker' })
defineProps<{ modelValue?: string }>()
const emit = defineEmits<{ (e: 'update:modelValue', v: string): void }>()

const options = ref<{ billId: string; label: string }[]>([])

const load = async () => {
  const list: { billId: string; label: string }[] = []
  if (getStoreId()) {
    try {
      const st = await Api.getRoomStatus()
      for (const r of st.rooms) {
        if (r.billId && String(r.sessionId) === String(r.occupyingSessionId)) {
          list.push({ billId: String(r.billId), label: `${r.roomNo} 在台` })
        }
      }
    } catch {
      /* 房态失败不影响手输 */
    }
  }
  for (const b of getRecentBills()) {
    if (!list.some((x) => x.billId === b.billId)) list.push({ billId: b.billId, label: b.label })
  }
  options.value = list
}

onMounted(load)
</script>
