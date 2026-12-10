<template>
  <ContentWrap>
    <div class="flex items-center gap-8px mb-12px">
      <el-tag type="info">审批方式：{{ APPROVAL_MODES[mode] || mode }}</el-tag>
      <el-button @click="load">刷新</el-button>
      <el-button type="primary" class="ml-auto" @click="openRequest">申请代登录排障</el-button>
    </div>
    <el-alert
      type="info"
      :closable="false"
      class="mb-8px"
      title="代登录以品牌管理员身份签发限时令牌（默认 30 分钟），禁止交易 / 会员 / 收银 / 平台 / 账号权限类写操作与资金操作；手机号脱敏；每个请求写品牌可见的审计。"
    />
    <el-table :data="list" size="small" data-testid="impersonation-table">
      <el-table-column label="品牌" width="120">
        <template #default="{ row }">{{ tenantName(row.brandTenantId) }}</template>
      </el-table-column>
      <el-table-column label="申请人" prop="requesterName" width="100" />
      <el-table-column label="原因" prop="reason" min-width="160" />
      <el-table-column label="时长" width="80">
        <template #default="{ row }">{{ row.durationMinutes }} 分</template>
      </el-table-column>
      <el-table-column label="审批方式" width="100">
        <template #default="{ row }">{{
          APPROVAL_MODES[row.approvalMode] || row.approvalMode
        }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag size="small" :type="statusType(row.status)">{{
            IMP_STATUS[row.status] || row.status
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="开始 / 到期" width="200">
        <template #default="{ row }"
          >{{ fmtTime(row.startedAtUtc) }} / {{ fmtTime(row.expiresAtUtc) }}</template
        >
      </el-table-column>
      <el-table-column label="操作" width="200" fixed="right">
        <template #default="{ row }">
          <template v-if="row.status === 'PENDING'">
            <el-button link type="success" @click="doApprove(row, true)">批准</el-button>
            <el-button link type="danger" @click="doApprove(row, false)">拒绝</el-button>
          </template>
          <el-button v-if="row.status === 'APPROVED'" link type="primary" @click="doStart(row)"
            >开始</el-button
          >
          <el-button v-if="row.status === 'ACTIVE'" link type="warning" @click="doEnd(row)"
            >结束</el-button
          >
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <el-dialog v-model="req.visible" title="申请代登录" width="440px">
    <el-form label-width="90px" @submit.prevent>
      <el-form-item label="品牌">
        <el-select v-model="req.brandTenantId" filterable>
          <el-option v-for="t in tenants" :key="t.id" :value="String(t.id)" :label="t.name" />
        </el-select>
      </el-form-item>
      <el-form-item label="原因"
        ><el-input v-model="req.reason" type="textarea" :rows="2"
      /></el-form-item>
      <el-form-item label="时长（分）"
        ><el-input-number v-model="req.durationMinutes" :min="5" :max="120"
      /></el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="req.visible = false">取消</el-button>
      <el-button type="primary" @click="doRequest">提交</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="tokenVisible" title="代登录令牌" width="520px">
    <template v-if="started">
      <el-alert
        type="warning"
        :closable="false"
        title="令牌只显示这一次，请在隔离的浏览器会话中使用；到期自动失效"
        class="mb-8px"
      />
      <el-descriptions :column="1" border size="small">
        <el-descriptions-item label="品牌">{{
          tenantName(started.brandTenantId)
        }}</el-descriptions-item>
        <el-descriptions-item label="目标账号">{{ started.targetUserId }}</el-descriptions-item>
        <el-descriptions-item label="到期">{{
          fmtTime(started.expiresAtUtc)
        }}</el-descriptions-item>
        <el-descriptions-item label="令牌"
          ><code class="break-all">{{ started.accessToken }}</code></el-descriptions-item
        >
      </el-descriptions>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import * as PlatformApi from '@/api/moozu/platform'
import type { ImpersonationVO } from '@/api/moozu/platform'
import { fmtTime, statusType } from '@/views/moozu/backoffice/labels'

defineOptions({ name: 'PlatformImpersonation' })

const APPROVAL_MODES: Record<string, string> = {
  BRAND_ADMIN: '品牌管理员授权',
  PLATFORM_SUPERVISOR: '平台主管审批'
}
const IMP_STATUS: Record<string, string> = {
  PENDING: '待审批',
  APPROVED: '已批准',
  REJECTED: '已拒绝',
  ACTIVE: '代登录中',
  ENDED: '已结束',
  EXPIRED: '已过期'
}

const mode = ref('')
const list = ref<ImpersonationVO[]>([])
const tenants = ref<{ id: string; name: string }[]>([])
const req = reactive({ visible: false, brandTenantId: '', reason: '', durationMinutes: 30 })
const started = ref<Awaited<ReturnType<typeof PlatformApi.startImpersonation>>>()
const tokenVisible = ref(false)

const tenantName = (id: string) =>
  tenants.value.find((t) => String(t.id) === String(id))?.name || id

const load = async () => {
  const [l, m] = await Promise.all([
    PlatformApi.listImpersonations(),
    PlatformApi.getImpersonationApprovalMode()
  ])
  list.value = l
  mode.value = m
}
onMounted(async () => {
  tenants.value = await PlatformApi.getTenantList()
  await load()
})

const openRequest = () =>
  Object.assign(req, { visible: true, brandTenantId: '', reason: '', durationMinutes: 30 })
const doRequest = async () => {
  if (!req.brandTenantId || !req.reason.trim()) return ElMessage.error('请选择品牌并填写原因')
  await PlatformApi.requestImpersonation({
    brandTenantId: req.brandTenantId,
    reason: req.reason.trim(),
    durationMinutes: req.durationMinutes
  })
  req.visible = false
  ElMessage.success('已提交')
  await load()
}
const doApprove = async (row: ImpersonationVO, approve: boolean) => {
  await PlatformApi.approveImpersonationPlatform({ id: row.id, approve })
  ElMessage.success(approve ? '已批准' : '已拒绝')
  await load()
}
const doStart = async (row: ImpersonationVO) => {
  started.value = await PlatformApi.startImpersonation(row.id)
  tokenVisible.value = true
  await load()
}
const doEnd = async (row: ImpersonationVO) => {
  await PlatformApi.endImpersonation(row.id)
  ElMessage.success('已结束')
  await load()
}
</script>
