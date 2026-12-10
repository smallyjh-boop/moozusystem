<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <template v-else>
      <div class="flex items-center mb-12px gap-8px">
        <span class="font-bold">{{ moozuStore.currentStore?.name }} · 门店员工</span>
        <span class="text-12px text-gray-500">员工按门店分配岗位；技师岗位（TECHNICIAN）才能在本店上班排钟</span>
        <el-select v-model="filterRole" clearable placeholder="全部岗位" class="ml-auto" style="width: 130px">
          <el-option v-for="(l, v) in STAFF_ROLES" :key="v" :label="l" :value="v" />
        </el-select>
        <el-button type="primary" v-hasPermi="['store:staff:create']" data-testid="staff-assign-open" @click="openAssign">
          分配员工
        </el-button>
      </div>
      <el-table v-loading="loading" :data="shown" data-testid="staff-table">
        <el-table-column label="员工" min-width="140">
          <template #default="{ row }">{{ userName(row.userId) }}</template>
        </el-table-column>
        <el-table-column label="登录名" min-width="120">
          <template #default="{ row }">{{ users.find((u) => sameId(u.id, row.userId))?.username || '-' }}</template>
        </el-table-column>
        <el-table-column label="岗位" width="100">
          <template #default="{ row }">
            <el-tag size="small">{{ STAFF_ROLES[row.staffRole] || row.staffRole }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="生效" width="150">
          <template #default="{ row }">{{ fmtTime(row.validFrom) }}</template>
        </el-table-column>
        <el-table-column label="失效" width="150">
          <template #default="{ row }">{{ row.validTo ? fmtTime(row.validTo) : '长期' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="90">
          <template #default="{ row }">
            <el-button link type="danger" v-hasPermi="['store:staff:delete']" @click="remove(row)">移出门店</el-button>
          </template>
        </el-table-column>
      </el-table>
    </template>
  </ContentWrap>

  <el-dialog v-model="assignVisible" title="分配员工到当前门店" width="480px">
    <el-form :model="assign" label-width="80px">
      <el-form-item label="员工" required>
        <el-select v-model="assign.userId" filterable placeholder="选择后台账号" style="width: 240px" data-testid="staff-user">
          <el-option v-for="u in users" :key="u.id" :label="`${u.nickname}（${u.username || u.id}）`" :value="String(u.id)" />
        </el-select>
        <el-button link type="primary" class="ml-8px" data-testid="staff-new-user" @click="quickUserVisible = true">
          新建账号
        </el-button>
      </el-form-item>
      <el-form-item label="岗位" required>
        <el-radio-group v-model="assign.staffRole" data-testid="staff-role">
          <el-radio v-for="(l, v) in STAFF_ROLES" :key="v" :value="v">{{ l }}</el-radio>
        </el-radio-group>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="assignVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" data-testid="staff-assign-confirm" @click="saveAssign">分配</el-button>
    </template>
  </el-dialog>
  <QuickUserDialog v-model="quickUserVisible" @created="onUserCreated" />
</template>

<script lang="ts" setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import * as StoreApi from '@/api/moozu/storeBase'
import { STAFF_ROLES } from '@/api/moozu/storeBase'
import type { StoreStaffVO } from '@/api/moozu/storeBase'
import * as UserApi from '@/api/system/user'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { FormError, fmtTime, runSafe, sameId } from '@/views/moozu/adminHelpers'
import QuickUserDialog from '../components/QuickUserDialog.vue'

defineOptions({ name: 'StoreStaff' })

const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const loading = ref(false)
const saving = ref(false)
const list = ref<StoreStaffVO[]>([])
const users = ref<any[]>([])
const filterRole = ref<string>()
const shown = computed(() => list.value.filter((s) => !filterRole.value || s.staffRole === filterRole.value))
const userName = (id: any) => users.value.find((u) => sameId(u.id, id))?.nickname || '用户 ' + id

const loadUsers = async () => {
  try {
    users.value = await UserApi.getSimpleUserList()
  } catch {
    users.value = []
  }
}

const load = async () => {
  if (!storeId.value) return
  loading.value = true
  try {
    list.value = await StoreApi.getStaffList(storeId.value)
  } catch {
    list.value = []
  } finally {
    loading.value = false
  }
}

const assignVisible = ref(false)
const quickUserVisible = ref(false)
const assign = reactive({ userId: '', staffRole: 'WAITER' })
const openAssign = async () => {
  assign.userId = ''
  assign.staffRole = 'WAITER'
  assignVisible.value = true
  await loadUsers()
}
const onUserCreated = async (u: { id: string }) => {
  await loadUsers()
  assign.userId = u.id
}
const saveAssign = async () => {
  saving.value = true
  const ok = await runSafe(async () => {
    if (!assign.userId) throw new FormError('请选择员工')
    return StoreApi.assignStaff({ storeId: storeId.value!, userId: assign.userId, staffRole: assign.staffRole })
  }, '已分配')
  saving.value = false
  if (ok !== undefined) {
    assignVisible.value = false
    await load()
  }
}
const remove = async (row: StoreStaffVO) => {
  const ok = await runSafe(async () => {
    await ElMessageBox.confirm(`把 ${userName(row.userId)} 移出本门店？`, '确认')
    return StoreApi.removeStaff(storeId.value!, row.id)
  }, '已移出')
  if (ok !== undefined) await load()
}

onMounted(async () => {
  await Promise.all([loadUsers(), load()])
})
</script>
