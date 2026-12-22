<template>
  <ContentWrap>
    <div class="flex flex-wrap items-center gap-12px">
      <span class="font-bold">业务规则确认单</span>
      <el-tag type="info" data-testid="scope-tag">
        {{ storeName ? `当前门店：${storeName}` : '未选门店（只看品牌层）' }}
      </el-tag>
      <el-radio-group v-model="editLevel" data-testid="edit-level">
        <el-radio-button value="BRAND">修改品牌层</el-radio-button>
        <el-radio-button value="STORE" :disabled="!hasStore">修改门店层</el-radio-button>
      </el-radio-group>
      <el-checkbox v-model="onlyCustomized" data-testid="only-customized"
        >只看与默认不同的</el-checkbox
      >
      <div class="flex-1"></div>
      <el-button @click="load" :loading="loading" data-testid="refresh">刷新</el-button>
      <el-button @click="printCurrent" data-testid="print">打印确认单</el-button>
      <el-button
        type="primary"
        @click="openConfirm('BRAND')"
        v-hasPermi="['store:rule-sheet:confirm-brand']"
        data-testid="confirm-brand"
      >
        确认整单（品牌）
      </el-button>
      <el-button
        type="success"
        :disabled="!hasStore"
        @click="openConfirm('STORE')"
        v-hasPermi="['store:rule-sheet:confirm-store']"
        data-testid="confirm-store"
      >
        确认整单（门店）
      </el-button>
    </div>
    <div class="mt-8px text-13px text-[var(--el-text-color-secondary)]" v-if="sheet">
      共 {{ sheet.ruleCount }} 条可调整规则；读取顺序 门店 → 品牌 →
      平台默认，门店只存与品牌不同的值。
      <span data-testid="last-brand-confirm">
        品牌最近确认：{{ confirmText(sheet.lastBrandConfirm) }}
        <el-tag v-if="sheet.brandChangedSinceConfirm" type="warning" size="small"
          >确认后有改动</el-tag
        >
      </span>
      <span v-if="hasStore" class="ml-12px" data-testid="last-store-confirm">
        门店最近确认：{{ confirmText(sheet.lastStoreConfirm) }}
        <el-tag v-if="sheet.storeChangedSinceConfirm" type="warning" size="small"
          >确认后有改动</el-tag
        >
      </span>
    </div>
  </ContentWrap>

  <ContentWrap v-for="cat in visibleCategories" :key="cat.name">
    <div class="font-bold mb-8px">{{ cat.name }}</div>
    <el-table :data="cat.rules" row-key="key" size="small" border :data-testid="'cat-' + cat.name">
      <el-table-column label="条目" width="64" align="center">
        <template #default="{ row }">{{ row.decisionRef || '-' }}</template>
      </el-table-column>
      <el-table-column label="规则" min-width="220">
        <template #default="{ row }">
          <div>{{ row.name }}</div>
          <div class="text-12px text-[var(--el-text-color-secondary)]">{{ row.key }}</div>
          <div class="text-12px text-[var(--el-text-color-secondary)] desc">{{
            row.description
          }}</div>
        </template>
      </el-table-column>
      <el-table-column label="平台默认" width="150">
        <template #default="{ row }">{{ label(row, row.defaultValue) }}</template>
      </el-table-column>
      <el-table-column label="品牌值" width="230">
        <template #default="{ row }">
          <template v-if="editLevel === 'BRAND' && row.overridableAt.includes('BRAND')">
            <RuleValueEditor
              :rule="row"
              :model-value="row.brandValue"
              :placeholder="'默认 ' + label(row, row.defaultValue)"
              :data-testid="'brand-' + row.key"
              @save="(v: string) => save(row, 'BRAND', v)"
              @clear="clear(row, 'BRAND')"
            />
          </template>
          <span v-else-if="!row.overridableAt.includes('BRAND')" class="muted">不可改</span>
          <span v-else>{{ row.brandValue != null ? label(row, row.brandValue) : '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="门店值" width="230" v-if="hasStore">
        <template #default="{ row }">
          <template v-if="editLevel === 'STORE' && row.overridableAt.includes('STORE')">
            <RuleValueEditor
              :rule="row"
              :model-value="row.storeValue"
              :placeholder="'沿用 ' + label(row, row.brandEffectiveValue)"
              :data-testid="'store-' + row.key"
              @save="(v: string) => save(row, 'STORE', v)"
              @clear="clear(row, 'STORE')"
            />
          </template>
          <span v-else-if="!row.overridableAt.includes('STORE')" class="muted">只能品牌统一</span>
          <span v-else>{{ row.storeValue != null ? label(row, row.storeValue) : '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="当前生效" width="200">
        <template #default="{ row }">
          <b :data-testid="'effective-' + row.key">{{ label(row, row.effectiveValue) }}</b>
          <el-tag
            size="small"
            class="ml-4px"
            :type="SOURCE_TAG[row.source]"
            :data-testid="'source-' + row.key"
          >
            {{ SOURCE_LABEL[row.source] }}
          </el-tag>
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <ContentWrap>
    <div class="font-bold mb-8px">确认记录（只追加，不能修改）</div>
    <el-table :data="confirms" size="small" border data-testid="confirm-list">
      <el-table-column label="确认时间" width="170">
        <template #default="{ row }">{{ fmtTime(row.confirmedAtUtc) }}</template>
      </el-table-column>
      <el-table-column label="层级" width="80">
        <template #default="{ row }">{{ row.confirmLevel === 'BRAND' ? '品牌' : '门店' }}</template>
      </el-table-column>
      <el-table-column label="门店" prop="scopeStoreName" min-width="120" />
      <el-table-column label="确认人" prop="confirmerName" width="120" />
      <el-table-column label="规则数" prop="ruleCount" width="80" />
      <el-table-column label="与默认不同" prop="customizedCount" width="100" />
      <el-table-column label="备注" prop="remark" min-width="140" />
      <el-table-column label="操作" width="140">
        <template #default="{ row }">
          <el-button link type="primary" @click="showConfirm(row)">查看</el-button>
          <el-button link type="primary" @click="printConfirm(row)">打印</el-button>
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <el-dialog
    v-model="confirmDialog.visible"
    :title="confirmDialog.level === 'BRAND' ? '确认整单（品牌）' : '确认整单（门店）'"
    width="520px"
  >
    <p>
      {{
        confirmDialog.level === 'BRAND'
          ? '确认后记录品牌层每条规则当前的生效值（品牌值或平台默认），作为全部门店的默认规则。'
          : `确认后记录门店「${storeName}」每条规则当前的生效值（门店 → 品牌 → 默认）。`
      }}
      确认记录不能修改；规则以后可以再改，改后需要重新确认。
    </p>
    <el-input
      v-model="confirmDialog.remark"
      type="textarea"
      :rows="2"
      maxlength="250"
      placeholder="备注（可选）"
      data-testid="confirm-remark"
    />
    <template #footer>
      <el-button @click="confirmDialog.visible = false">取消</el-button>
      <el-button
        type="primary"
        :loading="confirmDialog.busy"
        @click="doConfirm"
        data-testid="confirm-submit"
        >签字确认</el-button
      >
    </template>
  </el-dialog>

  <el-dialog v-model="detail.visible" title="确认记录详情" width="900px">
    <div v-if="detail.data" class="mb-8px">
      {{
        detail.data.confirmLevel === 'BRAND'
          ? '品牌确认'
          : '门店确认：' + (detail.data.scopeStoreName || '')
      }}， {{ detail.data.confirmerName }} 于 {{ fmtTime(detail.data.confirmedAtUtc) }}；摘要
      {{ detail.data.sheetDigest.slice(0, 12) }}…
    </div>
    <el-table
      :data="detail.data?.items || []"
      size="small"
      border
      max-height="480"
      data-testid="confirm-detail"
    >
      <el-table-column label="分类" prop="category" width="130" />
      <el-table-column label="条目" prop="decisionRef" width="60" />
      <el-table-column label="规则" prop="ruleName" min-width="180" />
      <el-table-column label="平台默认" prop="defaultValue" width="110" />
      <el-table-column label="品牌值" prop="brandValue" width="110" />
      <el-table-column label="门店值" prop="storeValue" width="110" />
      <el-table-column label="生效值" prop="effectiveDisplay" min-width="150" />
      <el-table-column label="来源" width="80">
        <template #default="{ row }">{{ SOURCE_LABEL[row.source as Source] }}</template>
      </el-table-column>
    </el-table>
  </el-dialog>

  <el-dialog v-model="printDialog.visible" title="打印预览" width="960px" top="4vh">
    <iframe
      ref="printFrame"
      class="print-frame"
      sandbox="allow-same-origin allow-modals"
      :srcdoc="printDialog.html"
      data-testid="print-frame"
    ></iframe>
    <template #footer>
      <el-button @click="printDialog.visible = false">关闭</el-button>
      <el-button type="primary" @click="doPrint" data-testid="print-submit">打印</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useMoozuStore } from '@/store/modules/moozuStore'
import * as RuleApi from './api'
import type { ConfirmVO, Level, RuleVO, SheetVO, Source } from './api'
import RuleValueEditor from './RuleValueEditor.vue'

defineOptions({ name: 'MoozuRuleSheet' })

const SOURCE_LABEL: Record<Source, string> = { PLATFORM: '平台默认', BRAND: '品牌', STORE: '门店' }
const SOURCE_TAG: Record<Source, 'info' | 'primary' | 'success'> = {
  PLATFORM: 'info',
  BRAND: 'primary',
  STORE: 'success'
}

const moozuStore = useMoozuStore()
const hasStore = computed(() => !!moozuStore.currentStoreId)
const storeName = computed(() => moozuStore.currentStore?.name || '')

const loading = ref(false)
const sheet = ref<SheetVO>()
const confirms = ref<ConfirmVO[]>([])
const editLevel = ref<Level>('BRAND')
const onlyCustomized = ref(false)

const visibleCategories = computed(() => {
  const cats = sheet.value?.categories || []
  if (!onlyCustomized.value) return cats
  return cats
    .map((c) => ({ ...c, rules: c.rules.filter((r) => r.effectiveValue !== r.defaultValue) }))
    .filter((c) => c.rules.length > 0)
})

const label = (rule: RuleVO, value?: string | null) => {
  if (value === undefined || value === null) return '—'
  const l = rule.optionLabels?.[value]
  return l ? `${l}（${value}）` : value
}

const fmtTime = (ms?: number) => {
  if (!ms) return '-'
  const d = new Date(ms)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

const confirmText = (c?: ConfirmVO) =>
  c ? `${c.confirmerName || ''} ${fmtTime(c.confirmedAtUtc)}` : '尚未确认'

const load = async () => {
  loading.value = true
  try {
    const [s, list] = await Promise.all([
      RuleApi.getSheet(hasStore.value),
      RuleApi.listConfirms(hasStore.value)
    ])
    sheet.value = s
    confirms.value = list
  } finally {
    loading.value = false
  }
}

const save = async (rule: RuleVO, level: Level, value: string) => {
  await RuleApi.setRule(rule.key, level, value)
  ElMessage.success(`已保存：${rule.name}`)
  await load()
}

const clear = async (rule: RuleVO, level: Level) => {
  await RuleApi.clearRule(rule.key, level)
  ElMessage.success(
    level === 'BRAND' ? `已恢复平台默认：${rule.name}` : `已恢复沿用品牌：${rule.name}`
  )
  await load()
}

// ==================== 确认整单 ====================

const confirmDialog = reactive({ visible: false, level: 'BRAND' as Level, remark: '', busy: false })

const openConfirm = (level: Level) => {
  confirmDialog.level = level
  confirmDialog.remark = ''
  confirmDialog.visible = true
}

const doConfirm = async () => {
  if (!sheet.value) return
  confirmDialog.busy = true
  try {
    const digest =
      confirmDialog.level === 'BRAND' ? sheet.value.brandDigest : sheet.value.storeDigest
    await RuleApi.confirmSheet(confirmDialog.level, digest, confirmDialog.remark || undefined)
    ElMessage.success('已确认整单')
    confirmDialog.visible = false
    await load()
  } finally {
    confirmDialog.busy = false
  }
}

// ==================== 确认记录 ====================

const detail = reactive({ visible: false, data: undefined as ConfirmVO | undefined })

const showConfirm = async (row: ConfirmVO) => {
  detail.data = await RuleApi.getConfirm(row.id, hasStore.value)
  detail.visible = true
}

// ==================== 打印 ====================

const printDialog = reactive({ visible: false, html: '' })
const printFrame = ref<HTMLIFrameElement>()

const printCurrent = async () => {
  if (hasStore.value) {
    const which = await ElMessageBox.confirm('打印门店层（含门店覆盖）还是品牌层？', '打印确认单', {
      confirmButtonText: '门店层',
      cancelButtonText: '品牌层',
      distinguishCancelAndClose: true
    })
      .then(() => 'STORE' as Level)
      .catch((action) => (action === 'cancel' ? ('BRAND' as Level) : undefined))
    if (!which) return
    printDialog.html = await RuleApi.exportHtml({ level: which, withStore: which === 'STORE' })
  } else {
    printDialog.html = await RuleApi.exportHtml({ level: 'BRAND', withStore: false })
  }
  printDialog.visible = true
}

const printConfirm = async (row: ConfirmVO) => {
  printDialog.html = await RuleApi.exportHtml({ confirmId: row.id, withStore: hasStore.value })
  printDialog.visible = true
}

const doPrint = () => {
  printFrame.value?.contentWindow?.print()
}

watch(
  () => moozuStore.currentStoreId,
  () => {
    if (!hasStore.value) editLevel.value = 'BRAND'
    load()
  }
)

onMounted(load)
</script>

<style scoped>
.muted {
  color: var(--el-text-color-secondary);
}
.desc {
  line-height: 1.4;
  white-space: normal;
}
.print-frame {
  width: 100%;
  height: 70vh;
  border: 1px solid var(--el-border-color);
}
</style>
