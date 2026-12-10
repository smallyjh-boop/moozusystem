<template>
  <ContentWrap>
    <div class="flex items-center gap-8px mb-12px">
      <el-button @click="load">刷新</el-button>
      <el-button type="primary" class="ml-auto" @click="openEdit()">新增代理商</el-button>
    </div>
    <el-table
      :data="agents"
      size="small"
      highlight-current-row
      data-testid="agent-table"
      @row-click="(r: AgentVO) => selectAgent(r)"
    >
      <el-table-column label="编码" prop="code" width="100" />
      <el-table-column label="名称" prop="name" min-width="140" />
      <el-table-column label="联系人" width="140">
        <template #default="{ row }">{{ row.contactName }} {{ row.contactMobile }}</template>
      </el-table-column>
      <el-table-column label="默认分成" width="90">
        <template #default="{ row }">{{ fmtBps(row.defaultCommissionBps) }}</template>
      </el-table-column>
      <el-table-column label="可实施开店" width="90">
        <template #default="{ row }">{{ row.canImplement ? '是' : '否' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="70">
        <template #default="{ row }">{{ row.status === 0 ? '启用' : '停用' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="210">
        <template #default="{ row }">
          <el-button link type="primary" @click.stop="openEdit(row)">编辑</el-button>
          <el-button link @click.stop="openBindBrand(row)">关联品牌</el-button>
          <el-button link @click.stop="openBindUser(row)">绑定账号</el-button>
        </template>
      </el-table-column>
    </el-table>

    <div class="font-bold mt-16px mb-8px"
      >分成记录{{ current ? '：' + current.name : '（全部）' }}</div
    >
    <el-table :data="commissions" size="small">
      <el-table-column label="品牌" prop="brandTenantId" width="110" />
      <el-table-column label="平台账单" prop="billId" min-width="170" />
      <el-table-column label="账单金额" width="110">
        <template #default="{ row }">{{ fmtMoney(row.billAmount, row.currency) }}</template>
      </el-table-column>
      <el-table-column label="比例" width="80">
        <template #default="{ row }">{{ fmtBps(row.commissionBps) }}</template>
      </el-table-column>
      <el-table-column label="分成" width="110">
        <template #default="{ row }">{{ fmtMoney(row.commissionAmount, row.currency) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">{{ statusLabel(row.status) }}</template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <el-dialog v-model="form.visible" title="代理商" width="440px">
    <el-form label-width="90px" @submit.prevent>
      <el-form-item label="编码"><el-input v-model="form.code" /></el-form-item>
      <el-form-item label="名称"><el-input v-model="form.name" /></el-form-item>
      <el-form-item label="联系人"><el-input v-model="form.contactName" /></el-form-item>
      <el-form-item label="联系电话"><el-input v-model="form.contactMobile" /></el-form-item>
      <el-form-item label="默认分成 %"><el-input v-model="form.percent" /></el-form-item>
      <el-form-item label="可实施开店"><el-switch v-model="form.canImplement" /></el-form-item>
      <el-form-item label="状态">
        <el-radio-group v-model="form.status">
          <el-radio :value="0">启用</el-radio>
          <el-radio :value="1">停用</el-radio>
        </el-radio-group>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="form.visible = false">取消</el-button>
      <el-button type="primary" @click="doSave">保存</el-button>
    </template>
  </el-dialog>

  <el-dialog
    v-model="bind.visible"
    :title="bind.mode === 'brand' ? '关联品牌' : '绑定后台账号'"
    width="420px"
  >
    <el-form label-width="90px" @submit.prevent>
      <template v-if="bind.mode === 'brand'">
        <el-form-item label="品牌">
          <el-select v-model="bind.brandTenantId" filterable>
            <el-option v-for="t in tenants" :key="t.id" :value="String(t.id)" :label="t.name" />
          </el-select>
        </el-form-item>
        <el-form-item label="分成 %"
          ><el-input v-model="bind.percent" placeholder="空 = 默认比例"
        /></el-form-item>
      </template>
      <el-form-item v-else label="用户编号"><el-input v-model="bind.userId" /></el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="bind.visible = false">取消</el-button>
      <el-button type="primary" @click="doBind">保存</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import * as PlatformApi from '@/api/moozu/platform'
import type { AgentCommissionVO, AgentVO } from '@/api/moozu/platform'
import { fmtMoney } from '@/views/moozu/common'
import { fmtBps, statusLabel } from '@/views/moozu/backoffice/labels'

defineOptions({ name: 'PlatformAgent' })

const agents = ref<AgentVO[]>([])
const current = ref<AgentVO>()
const commissions = ref<AgentCommissionVO[]>([])
const tenants = ref<{ id: string; name: string }[]>([])
const form = reactive<Record<string, any>>({ visible: false })
const bind = reactive({
  visible: false,
  mode: 'brand',
  agentId: '',
  brandTenantId: '',
  percent: '',
  userId: ''
})

/** 百分比（最多两位小数）→ 万分比 */
const toBps = (p: string) => {
  if (!/^\d+(\.\d{1,2})?$/.test(p.trim())) throw new Error('比例格式不正确')
  const [i, f = ''] = p.trim().split('.')
  return Number(i) * 100 + Number((f + '00').slice(0, 2))
}

const load = async () => {
  agents.value = await PlatformApi.listAgents()
  commissions.value = await PlatformApi.listAgentCommissions(current.value?.id)
}
onMounted(async () => {
  await load()
  tenants.value = await PlatformApi.getTenantList()
})

const selectAgent = async (a: AgentVO) => {
  current.value = a
  commissions.value = await PlatformApi.listAgentCommissions(a.id)
}

const openEdit = (a?: AgentVO) =>
  Object.assign(form, {
    visible: true,
    id: a?.id,
    code: a?.code || '',
    name: a?.name || '',
    contactName: a?.contactName || '',
    contactMobile: a?.contactMobile || '',
    percent: a ? (a.defaultCommissionBps / 100).toFixed(2) : '10',
    canImplement: a?.canImplement ?? true,
    status: a?.status ?? 0
  })
const doSave = async () => {
  let bps: number
  try {
    bps = toBps(String(form.percent))
  } catch (e: any) {
    return ElMessage.error(e.message)
  }
  await PlatformApi.saveAgent({
    id: form.id,
    code: form.code,
    name: form.name,
    contactName: form.contactName,
    contactMobile: form.contactMobile,
    defaultCommissionBps: bps,
    canImplement: form.canImplement,
    status: form.status
  })
  form.visible = false
  ElMessage.success('已保存')
  await load()
}

const openBindBrand = (a: AgentVO) =>
  Object.assign(bind, {
    visible: true,
    mode: 'brand',
    agentId: a.id,
    brandTenantId: '',
    percent: ''
  })
const openBindUser = (a: AgentVO) =>
  Object.assign(bind, { visible: true, mode: 'user', agentId: a.id, userId: '' })
const doBind = async () => {
  if (bind.mode === 'brand') {
    if (!bind.brandTenantId) return ElMessage.error('请选择品牌')
    let bps: number | undefined
    try {
      bps = bind.percent.trim() ? toBps(bind.percent) : undefined
    } catch (e: any) {
      return ElMessage.error(e.message)
    }
    await PlatformApi.bindAgentBrand({
      agentId: bind.agentId,
      brandTenantId: bind.brandTenantId,
      commissionBps: bps
    })
  } else {
    if (!/^\d+$/.test(bind.userId.trim())) return ElMessage.error('请填写用户编号')
    await PlatformApi.bindAgentUser({ agentId: bind.agentId, userId: bind.userId.trim() })
  }
  bind.visible = false
  ElMessage.success('已保存')
}
</script>
