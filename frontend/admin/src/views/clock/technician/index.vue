<template>
  <ContentWrap>
    <div class="flex items-center mb-12px gap-8px">
      <span class="font-bold">技师档案</span>
      <span class="text-12px text-gray-500">
        技师关联一个后台账号（技师端登录用）；在门店员工里岗位为「技师」才能在该店上班排钟
      </span>
      <el-button
        class="ml-auto"
        type="primary"
        v-hasPermi="['clock:technician:save']"
        data-testid="tech-add"
        @click="openForm()"
      >
        新增技师
      </el-button>
    </div>
    <el-table v-loading="loading" :data="list" data-testid="tech-table">
      <el-table-column label="工号" width="90">
        <template #default="{ row }">{{ row.technician.techNo }}</template>
      </el-table-column>
      <el-table-column label="姓名" width="120">
        <template #default="{ row }">{{ row.technician.name }}</template>
      </el-table-column>
      <el-table-column label="等级" width="100">
        <template #default="{ row }">{{ row.technician.level }}</template>
      </el-table-column>
      <el-table-column label="后台账号" width="140">
        <template #default="{ row }">{{ userName(row.technician.userId) }}</template>
      </el-table-column>
      <el-table-column label="技能" min-width="200">
        <template #default="{ row }">
          <el-tag v-for="id in row.skillItemIds" :key="id" size="small" class="mr-4px">{{ itemName(id) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column v-if="storeId" label="本店岗位" width="100">
        <template #default="{ row }">
          <el-tag v-if="isStoreTech(row.technician.userId)" size="small" type="success">技师</el-tag>
          <el-button
            v-else
            link
            type="primary"
            v-hasPermi="['store:staff:create']"
            @click="assignToStore(row.technician.userId)"
          >
            分配到本店
          </el-button>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <el-tag size="small" :type="row.technician.status === 0 ? 'success' : 'info'">
            {{ row.technician.status === 0 ? '在职' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="80">
        <template #default="{ row }">
          <el-button link type="primary" v-hasPermi="['clock:technician:save']" @click="openForm(row)">修改</el-button>
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <el-dialog v-model="formVisible" :title="form.id ? '修改技师' : '新增技师'" width="560px">
    <el-form :model="form" label-width="90px">
      <el-form-item label="后台账号" required>
        <el-select v-model="form.userId" filterable :disabled="!!form.id" style="width: 240px" data-testid="tech-user">
          <el-option v-for="u in users" :key="u.id" :label="u.nickname" :value="String(u.id)" />
        </el-select>
        <el-button v-if="!form.id" link type="primary" class="ml-8px" data-testid="tech-new-user" @click="quickUserVisible = true">
          新建账号
        </el-button>
      </el-form-item>
      <el-form-item label="工号" required><el-input v-model="form.techNo" maxlength="32" style="width: 140px" data-testid="tech-no" /></el-form-item>
      <el-form-item label="姓名" required><el-input v-model="form.name" maxlength="64" style="width: 200px" data-testid="tech-name" /></el-form-item>
      <el-form-item label="等级" required>
        <el-radio-group v-model="form.level" data-testid="tech-level">
          <el-radio v-for="l in levels" :key="l" :value="l">{{ l }}</el-radio>
        </el-radio-group>
        <div class="text-12px text-gray-500 w-full">等级在配置项 clock.technician.levels（品牌层）维护</div>
      </el-form-item>
      <el-form-item label="技能">
        <el-checkbox-group v-model="form.skillItemIds" data-testid="tech-skills">
          <el-checkbox v-for="i in items.filter((x) => x.status === 0)" :key="i.id" :value="String(i.id)">
            {{ i.name }}
          </el-checkbox>
        </el-checkbox-group>
      </el-form-item>
      <el-form-item label="状态">
        <el-radio-group v-model="form.status">
          <el-radio :value="0">在职</el-radio>
          <el-radio :value="1">停用</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="!form.id && storeId" label="门店">
        <el-checkbox v-model="assignStore">同时分配到当前门店（岗位：技师）</el-checkbox>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="formVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" data-testid="tech-save" @click="save">保存</el-button>
    </template>
  </el-dialog>
  <QuickUserDialog v-model="quickUserVisible" @created="onUserCreated" />
</template>

<script lang="ts" setup>
import { computed, onMounted, ref } from 'vue'
import * as ClockApi from '@/api/moozu/clock'
import type { ServiceItemVO, TechnicianView } from '@/api/moozu/clock'
import * as StoreApi from '@/api/moozu/storeBase'
import type { StoreStaffVO } from '@/api/moozu/storeBase'
import * as UserApi from '@/api/system/user'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { FormError, runSafe, sameId } from '@/views/moozu/adminHelpers'
import QuickUserDialog from '@/views/store/components/QuickUserDialog.vue'

defineOptions({ name: 'ClockTechnician' })

const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const loading = ref(false)
const saving = ref(false)
const list = ref<TechnicianView[]>([])
const items = ref<ServiceItemVO[]>([])
const users = ref<any[]>([])
const staff = ref<StoreStaffVO[]>([])
const levels = ref<string[]>(['JUNIOR', 'SENIOR', 'MASTER'])

const userName = (id: any) => users.value.find((u) => sameId(u.id, id))?.nickname || id
const itemName = (id: any) => items.value.find((i) => sameId(i.id, id))?.name || id
const isStoreTech = (userId: any) => staff.value.some((s) => sameId(s.userId, userId) && s.staffRole === 'TECHNICIAN')

const loadUsers = async () => {
  try {
    users.value = await UserApi.getSimpleUserList()
  } catch {
    users.value = []
  }
}
const loadStaff = async () => {
  if (!storeId.value) return
  try {
    staff.value = await StoreApi.getStaffList(storeId.value)
  } catch {
    staff.value = []
  }
}
const load = async () => {
  loading.value = true
  try {
    const [t, i] = await Promise.all([ClockApi.getTechnicianList(), ClockApi.getItemList()])
    list.value = t
    items.value = i
  } catch {
    list.value = []
  } finally {
    loading.value = false
  }
}
/** 等级取品牌配置 clock.technician.levels（没有配置查看权限时用默认值） */
const loadLevels = async () => {
  try {
    const cfg = (await StoreApi.getConfigList()).find((c) => c.key === 'clock.technician.levels')
    if (cfg?.effectiveValue) levels.value = cfg.effectiveValue.split(',').map((s) => s.trim()).filter(Boolean)
  } catch {
    // 保留默认
  }
}

const formVisible = ref(false)
const quickUserVisible = ref(false)
const assignStore = ref(true)
const form = ref<{ id?: string; userId: string; techNo: string; name: string; level: string; status: number; skillItemIds: string[] }>({
  userId: '',
  techNo: '',
  name: '',
  level: 'JUNIOR',
  status: 0,
  skillItemIds: []
})
const openForm = (row?: TechnicianView) => {
  form.value = row
    ? {
        id: String(row.technician.id),
        userId: String(row.technician.userId),
        techNo: row.technician.techNo,
        name: row.technician.name,
        level: row.technician.level,
        status: row.technician.status ?? 0,
        skillItemIds: row.skillItemIds.map(String)
      }
    : { userId: '', techNo: '', name: '', level: levels.value[0] || 'JUNIOR', status: 0, skillItemIds: [] }
  assignStore.value = true
  formVisible.value = true
}
const onUserCreated = async (u: { id: string; nickname: string }) => {
  await loadUsers()
  form.value.userId = u.id
  if (!form.value.name) form.value.name = u.nickname
}

const save = async () => {
  saving.value = true
  const f = form.value
  const ok = await runSafe(async () => {
    if (!f.userId) throw new FormError('请选择或新建后台账号')
    if (!f.techNo.trim() || !f.name.trim()) throw new FormError('工号和姓名必填')
    const r = await ClockApi.saveTechnician({ ...f, id: f.id })
    if (!f.id && storeId.value && assignStore.value && !isStoreTech(f.userId)) {
      await StoreApi.assignStaff({ storeId: storeId.value, userId: f.userId, staffRole: 'TECHNICIAN' })
    }
    return r
  }, '已保存')
  saving.value = false
  if (ok !== undefined) {
    formVisible.value = false
    await Promise.all([load(), loadStaff()])
  }
}

const assignToStore = async (userId: any) => {
  const ok = await runSafe(
    () => StoreApi.assignStaff({ storeId: storeId.value!, userId: String(userId), staffRole: 'TECHNICIAN' }),
    '已分配到本店'
  )
  if (ok !== undefined) await loadStaff()
}

onMounted(async () => {
  await Promise.all([load(), loadUsers(), loadStaff(), loadLevels()])
})
</script>
