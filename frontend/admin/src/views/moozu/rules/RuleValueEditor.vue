<template>
  <div class="flex items-center gap-4px" :data-testid="$attrs['data-testid']">
    <el-select
      v-if="rule.type === 'ENUM' || rule.type === 'BOOL'"
      v-model="draft"
      size="small"
      clearable
      :placeholder="placeholder"
      class="!w-150px"
      data-testid="editor-input"
    >
      <el-option v-for="opt in options" :key="opt" :value="opt" :label="optionLabel(opt)" />
    </el-select>
    <el-input-number
      v-else-if="rule.type === 'INT'"
      v-model="numberDraft"
      size="small"
      :min="rule.min ?? undefined"
      :max="rule.max ?? undefined"
      :placeholder="placeholder"
      controls-position="right"
      class="!w-150px"
      data-testid="editor-input"
    />
    <el-input
      v-else
      v-model="draft"
      size="small"
      :placeholder="placeholder"
      class="!w-150px"
      data-testid="editor-input"
    />
    <el-button
      size="small"
      type="primary"
      link
      :disabled="!dirty"
      @click="onSave"
      data-testid="editor-save"
      >保存</el-button
    >
    <el-button
      size="small"
      link
      :disabled="modelValue == null"
      @click="emit('clear')"
      data-testid="editor-clear"
      >清除</el-button
    >
  </div>
</template>

<script lang="ts" setup>
import { computed, ref, watch } from 'vue'
import type { RuleVO } from './api'

defineOptions({ name: 'RuleValueEditor', inheritAttrs: false })

const props = defineProps<{ rule: RuleVO; modelValue?: string | null; placeholder?: string }>()
const emit = defineEmits<{ (e: 'save', value: string): void; (e: 'clear'): void }>()

const draft = ref<string | undefined>(props.modelValue ?? undefined)
const numberDraft = ref<number | undefined>(
  props.modelValue != null ? Number(props.modelValue) : undefined
)

watch(
  () => props.modelValue,
  (v) => {
    draft.value = v ?? undefined
    numberDraft.value = v != null ? Number(v) : undefined
  }
)

const options = computed(() =>
  props.rule.type === 'BOOL' ? ['true', 'false'] : props.rule.enumValues || []
)
const optionLabel = (v: string) => {
  const l = props.rule.optionLabels?.[v]
  return l ? `${l}（${v}）` : v
}

const current = computed(() => {
  if (props.rule.type === 'INT')
    return numberDraft.value == null ? undefined : String(Math.trunc(numberDraft.value))
  return draft.value === '' ? undefined : draft.value
})
const dirty = computed(
  () => current.value !== undefined && current.value !== (props.modelValue ?? undefined)
)

const onSave = () => {
  if (current.value !== undefined) emit('save', current.value)
}
</script>
