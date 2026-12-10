<template>
  <el-row :gutter="12">
    <el-col :span="8">
      <ContentWrap>
        <div class="flex items-center mb-8px">
          <span class="font-bold">人群</span>
          <el-button class="ml-auto" link type="primary" data-testid="segment-new" @click="newSegment">+ 新建</el-button>
        </div>
        <el-empty v-if="list.length === 0" description="还没有人群" />
        <div
          v-for="s in list"
          :key="s.id"
          class="moozu-seg"
          :class="{ active: sameId(s.id, current.id) }"
          @click="select(s)"
        >
          <div class="font-bold">{{ s.name }}</div>
          <div class="text-12px text-gray-500">{{ describe(condOf(s)) }}</div>
        </div>
      </ContentWrap>
    </el-col>
    <el-col :span="16">
      <ContentWrap>
        <el-form :model="current" label-width="110px">
          <el-form-item label="人群名称" required>
            <el-input v-model="current.name" style="width: 260px" data-testid="segment-name" />
          </el-form-item>
          <el-form-item label="标签（任一）">
            <el-select v-model="cond.tags" multiple filterable allow-create clearable style="width: 360px" data-testid="segment-tags">
              <el-option v-for="(n, t) in tagCounts" :key="t" :label="`${t}（${n}）`" :value="t" />
            </el-select>
          </el-form-item>
          <el-form-item label="等级（任一）">
            <el-select v-model="cond.levels" multiple clearable style="width: 360px">
              <el-option v-for="l in levels" :key="l.levelCode" :label="l.name" :value="l.levelCode" />
            </el-select>
          </el-form-item>
          <el-form-item label="到店次数">
            <el-input-number v-model="cond.minVisits" :min="0" placeholder="不限" controls-position="right" />
            <span class="mx-8px">~</span>
            <el-input-number v-model="cond.maxVisits" :min="0" placeholder="不限" controls-position="right" />
          </el-form-item>
          <el-form-item label="累计消费（元）">
            <el-input v-model="minSpendYuan" placeholder="不限" style="width: 120px" />
            <span class="mx-8px">~</span>
            <el-input v-model="maxSpendYuan" placeholder="不限" style="width: 120px" />
          </el-form-item>
          <el-form-item label="最近 N 天到过店">
            <el-input-number v-model="cond.visitedWithinDays" :min="1" placeholder="不限" controls-position="right" />
          </el-form-item>
          <el-form-item label="N 天未到店">
            <el-input-number v-model="cond.notVisitedDays" :min="1" placeholder="不限" controls-position="right" />
          </el-form-item>
          <el-form-item label="生日月份">
            <el-select v-model="cond.birthdayMonth" clearable placeholder="不限" style="width: 120px">
              <el-option v-for="m in 12" :key="m" :label="m + ' 月'" :value="m" />
            </el-select>
          </el-form-item>
          <el-form-item label="开卡门店">
            <el-select v-model="cond.homeStoreIds" multiple clearable placeholder="不限" style="width: 360px">
              <el-option v-for="s in moozuStore.stores" :key="s.id" :label="s.name" :value="String(s.id)" />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button :loading="busy" data-testid="segment-preview" @click="preview">预览人数</el-button>
            <el-button type="primary" v-hasPermi="['marketing:segment:update']" :loading="busy" data-testid="segment-save" @click="save">
              保存人群
            </el-button>
          </el-form-item>
        </el-form>

        <div v-if="previewResult" data-testid="segment-preview-result">
          <div class="mb-8px">
            圈中 <b class="text-18px text-primary" data-testid="segment-count">{{ previewResult.count }}</b> 人
            <span v-if="previewResult.truncated" class="text-12px text-gray-500">（超过上限，已截断）</span>
            ，前 {{ previewResult.sample.length }} 人：
          </div>
          <el-table :data="previewResult.sample" size="small">
            <el-table-column label="会员" prop="nickname" />
            <el-table-column label="手机号" prop="mobileMasked" width="140" />
            <el-table-column label="等级" prop="levelCode" width="100" />
            <el-table-column label="到店" prop="visitCount" width="70" />
            <el-table-column label="最近到店" width="110"><template #default="{ row }">{{ fmtDate(row.lastVisitDate) }}</template></el-table-column>
          </el-table>
        </div>
      </ContentWrap>
    </el-col>
  </el-row>
</template>

<script lang="ts" setup>
import { onMounted, reactive, ref } from 'vue'
import * as MktApi from '@/api/moozu/marketing'
import type { SegmentConditions, SegmentVO } from '@/api/moozu/marketing'
import * as MemberApi from '@/api/moozu/member'
import type { LevelVO } from '@/api/moozu/member'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { FormError, fmtDate, fmtMoney, money, parseJson, runSafe, sameId } from '@/views/moozu/adminHelpers'

defineOptions({ name: 'MarketingSegment' })

const moozuStore = useMoozuStore()
const busy = ref(false)
const list = ref<SegmentVO[]>([])
const levels = ref<LevelVO[]>([])
const tagCounts = ref<Record<string, number>>({})
const current = reactive<{ id?: string; name: string }>({ name: '' })
const cond = reactive<SegmentConditions>({})
const minSpendYuan = ref('')
const maxSpendYuan = ref('')
const previewResult = ref<{ count: number; truncated: boolean; sample: any[] }>()

const condOf = (s: SegmentVO) => parseJson<SegmentConditions>(s.conditions, {})
const describe = (c: SegmentConditions) => {
  const parts: string[] = []
  if (c.tags?.length) parts.push('标签 ' + c.tags.join('/'))
  if (c.levels?.length) parts.push('等级 ' + c.levels.join('/'))
  if (c.minVisits != null || c.maxVisits != null) parts.push(`到店 ${c.minVisits ?? 0}~${c.maxVisits ?? '∞'} 次`)
  if (c.minSpend != null || c.maxSpend != null) parts.push(`消费 ${fmtMoney(c.minSpend ?? 0)}~${c.maxSpend != null ? fmtMoney(c.maxSpend) : '∞'}`)
  if (c.visitedWithinDays) parts.push(`${c.visitedWithinDays} 天内到店`)
  if (c.notVisitedDays) parts.push(`${c.notVisitedDays} 天未到店`)
  if (c.birthdayMonth) parts.push(`${c.birthdayMonth} 月生日`)
  if (c.homeStoreIds?.length) parts.push(`开卡门店 ${c.homeStoreIds.length} 家`)
  return parts.join('；') || '全部会员'
}

/** 表单 → 条件（空值去掉） */
const buildConditions = (): SegmentConditions => {
  const c: SegmentConditions = {}
  if (cond.tags?.length) c.tags = cond.tags
  if (cond.levels?.length) c.levels = cond.levels
  for (const k of ['minVisits', 'maxVisits', 'visitedWithinDays', 'notVisitedDays', 'birthdayMonth'] as const) {
    const v = cond[k]
    if (v !== undefined && v !== null && !Number.isNaN(v)) c[k] = v
  }
  if (minSpendYuan.value) c.minSpend = money(minSpendYuan.value, '消费下限')
  if (maxSpendYuan.value) c.maxSpend = money(maxSpendYuan.value, '消费上限')
  if (cond.homeStoreIds?.length) c.homeStoreIds = cond.homeStoreIds
  return c
}

const fill = (c: SegmentConditions) => {
  for (const k of Object.keys(cond)) delete (cond as any)[k]
  Object.assign(cond, c)
  minSpendYuan.value = c.minSpend != null ? String(c.minSpend / 100) : ''
  maxSpendYuan.value = c.maxSpend != null ? String(c.maxSpend / 100) : ''
  if (cond.homeStoreIds) cond.homeStoreIds = cond.homeStoreIds.map(String)
}

const load = async () => {
  try {
    list.value = await MktApi.getSegmentList()
  } catch {
    list.value = []
  }
}

const newSegment = () => {
  current.id = undefined
  current.name = ''
  fill({})
  previewResult.value = undefined
}
const select = (s: SegmentVO) => {
  current.id = String(s.id)
  current.name = s.name
  fill(parseJson<SegmentConditions>(s.conditions, {}))
  previewResult.value = undefined
}

const preview = async () => {
  busy.value = true
  const r = await runSafe(async () => MktApi.previewSegment(buildConditions()))
  busy.value = false
  if (r) previewResult.value = r
}

const save = async () => {
  busy.value = true
  const r = await runSafe(async () => {
    if (!current.name.trim()) throw new FormError('请填写人群名称')
    return MktApi.saveSegment({ id: current.id, name: current.name.trim(), conditions: buildConditions() })
  }, '已保存')
  busy.value = false
  if (!r) return
  current.id = String(r.id)
  await load()
}

onMounted(async () => {
  await load()
  try {
    ;[levels.value, tagCounts.value] = await Promise.all([MemberApi.getLevelList(), MemberApi.getTagCounts()])
  } catch {
    // 无会员权限时手工输入
  }
  moozuStore.load().catch(() => undefined)
})
</script>

<style scoped>
.moozu-seg {
  padding: 8px;
  margin-bottom: 6px;
  cursor: pointer;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
}

.moozu-seg.active {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
</style>
