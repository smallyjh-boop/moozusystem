<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <el-tabs v-else v-model="tab">
      <!-- 生成授权码 -->
      <el-tab-pane label="授权码" name="code">
        <el-form label-width="100px" style="max-width: 560px" @submit.prevent>
          <el-form-item label="允许的操作">
            <el-checkbox-group v-model="gen.opTypes" data-testid="auth-optypes">
              <el-checkbox v-for="(v, k) in OP_TYPES" :key="k" :value="k">{{ v }}</el-checkbox>
            </el-checkbox-group>
          </el-form-item>
          <el-form-item label="金额上限（元）">
            <el-input v-model="gen.maxAmount" style="width: 160px" data-testid="auth-max" />
          </el-form-item>
          <el-form-item label="有效期（分钟）">
            <el-input-number v-model="gen.ttlMinutes" :min="1" :max="60" />
          </el-form-item>
          <el-form-item label="备注">
            <el-input v-model="gen.note" />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" data-testid="auth-generate" @click="doGenerate"
              >生成授权码</el-button
            >
          </el-form-item>
        </el-form>
        <el-alert v-if="generated" type="success" :closable="false" data-testid="auth-code-result">
          <template #title>
            授权码 <span class="code">{{ generated.code }}</span> （仅显示这一次；{{
              fmtTime(generated.expiresAtUtc)
            }}
            前有效，只能用一次，上限 {{ fmtMoney(generated.maxAmount) }}）
          </template>
          <div>店员在收银台敏感操作时，把授权码填在请求头 X-Moozu-Auth-Code（界面弹框输入）。</div>
          <el-button
            size="small"
            type="danger"
            plain
            class="mt-4px"
            @click="doRevoke(generated.grantId)"
            >作废</el-button
          >
        </el-alert>
      </el-tab-pane>

      <!-- 远程审批 -->
      <el-tab-pane label="远程审批" name="remote">
        <div class="flex items-center gap-8px mb-8px">
          <el-button size="small" @click="loadPending">刷新</el-button>
          <el-button size="small" @click="openRequest">发起审批申请</el-button>
          <span class="text-12px text-gray-400"
            >店员发起后，店长在这里（或手机上）批准；批准后店员带 X-Moozu-Auth-Grant 重试</span
          >
        </div>
        <el-table :data="pending" size="small" data-testid="auth-pending">
          <el-table-column label="操作" width="110">
            <template #default="{ row }">{{ OP_TYPES[row.opTypes] || row.opTypes }}</template>
          </el-table-column>
          <el-table-column label="金额" width="110">
            <template #default="{ row }">{{ fmtMoney(row.requestedAmount) }}</template>
          </el-table-column>
          <el-table-column label="原因" prop="reason" min-width="160" />
          <el-table-column label="申请人" prop="requesterUserId" width="100" />
          <el-table-column label="申请时间" width="160">
            <template #default="{ row }">{{ fmtTime(row.createdAtUtc) }}</template>
          </el-table-column>
          <el-table-column label="审批" width="140">
            <template #default="{ row }">
              <el-button link type="success" @click="doDecide(row, true)">批准</el-button>
              <el-button link type="danger" @click="doDecide(row, false)">拒绝</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 授权记录 -->
      <el-tab-pane label="授权记录" name="grant">
        <el-date-picker
          v-model="date"
          type="date"
          value-format="YYYY-MM-DD"
          :clearable="false"
          style="width: 150px"
          @change="loadGrants"
        />
        <el-table :data="grants" size="small" class="mt-8px" data-testid="auth-grants">
          <el-table-column label="方式" width="80">
            <template #default="{ row }">{{
              row.grantType === 'CODE' ? '授权码' : '远程'
            }}</template>
          </el-table-column>
          <el-table-column label="允许操作" min-width="140">
            <template #default="{ row }">{{ opNames(row.opTypes) }}</template>
          </el-table-column>
          <el-table-column label="上限" width="100">
            <template #default="{ row }">{{ fmtMoney(row.maxAmount) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="80">
            <template #default="{ row }">
              <el-tag size="small" :type="statusType(row.status)">{{
                statusLabel(row.status)
              }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="签发" width="150">
            <template #default="{ row }">{{ fmtTime(row.createdAtUtc) }}</template>
          </el-table-column>
          <el-table-column label="过期" width="150">
            <template #default="{ row }">{{ fmtTime(row.expiresAtUtc) }}</template>
          </el-table-column>
          <el-table-column label="使用" min-width="160">
            <template #default="{ row }">
              <span v-if="row.usedAtUtc"
                >{{ OP_TYPES[row.usedOpType] || row.usedOpType }} {{ fmtMoney(row.usedAmount) }} ·
                {{ fmtTime(row.usedAtUtc) }}</span
              >
            </template>
          </el-table-column>
          <el-table-column label="操作" width="70">
            <template #default="{ row }">
              <el-button v-if="row.status === 'ACTIVE'" link type="danger" @click="doRevoke(row.id)"
                >作废</el-button
              >
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 敏感操作审计 -->
      <el-tab-pane label="敏感操作审计" name="oplog">
        <el-date-picker
          v-model="date"
          type="date"
          value-format="YYYY-MM-DD"
          :clearable="false"
          style="width: 150px"
          @change="loadOps"
        />
        <el-table :data="ops" size="small" class="mt-8px" data-testid="auth-oplog">
          <el-table-column label="时间" width="160">
            <template #default="{ row }">{{ fmtTime(row.occurredAtUtc) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="100">
            <template #default="{ row }">{{ OP_TYPES[row.opType] || row.opType }}</template>
          </el-table-column>
          <el-table-column label="金额" width="100">
            <template #default="{ row }">{{ fmtMoney(row.amount) }}</template>
          </el-table-column>
          <el-table-column label="明细" min-width="120">
            <template #default="{ row }">{{ row.itemName || row.refType }}</template>
          </el-table-column>
          <el-table-column label="操作人" prop="operatorUserId" width="90" />
          <el-table-column label="授权方式" width="90">
            <template #default="{ row }">{{
              AUTH_METHODS[row.authMethod] || row.authMethod
            }}</template>
          </el-table-column>
          <el-table-column label="授权人" prop="authorizerUserId" width="90" />
          <el-table-column label="结果" width="80">
            <template #default="{ row }">
              <el-tag size="small" :type="row.result === 'ALLOWED' ? 'success' : 'danger'">
                {{ row.result === 'ALLOWED' ? '放行' : '拒绝' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="原因" min-width="140" show-overflow-tooltip>
            <template #default="{ row }">{{ row.denyReason || row.reason }}</template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>
  </ContentWrap>

  <el-dialog v-model="req.visible" title="发起远程审批" width="420px">
    <el-form label-width="80px" @submit.prevent>
      <el-form-item label="操作">
        <el-select v-model="req.opType">
          <el-option v-for="(v, k) in OP_TYPES" :key="k" :value="k" :label="v" />
        </el-select>
      </el-form-item>
      <el-form-item label="金额（元）"><el-input v-model="req.amount" /></el-form-item>
      <el-form-item label="原因"><el-input v-model="req.reason" /></el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="req.visible = false">取消</el-button>
      <el-button type="primary" @click="doRequest">提交</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as AuditApi from '@/api/moozu/audit'
import type { AuthGrantVO, GeneratedCodeVO, SensitiveOpLogVO } from '@/api/moozu/audit'
import { fmtMoney, toMinorUnits } from '@/views/moozu/common'
import { fmtTime, statusLabel, statusType, useStoreDay } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'AuditAuth' })

const OP_TYPES: Record<string, string> = {
  DISCOUNT: '折扣',
  GIFT: '赠送',
  VOID_ITEM: '退单冲销',
  FREE_BILL: '免单',
  PRICE_CHANGE: '改价',
  SESSION_CANCEL: '取消开台',
  CLOCK_REFUND: '退钟'
}
const AUTH_METHODS: Record<string, string> = {
  SELF: '本人权限',
  CODE: '授权码',
  REMOTE: '远程审批',
  UNVERIFIED: '离线未校验',
  NONE: '无'
}
const opNames = (s?: string) =>
  (s || '')
    .split(',')
    .map((x) => OP_TYPES[x.trim()] || x)
    .join('、')

const tab = ref('code')
const date = useStoreDay()
const gen = reactive({
  opTypes: ['DISCOUNT', 'VOID_ITEM'] as string[],
  maxAmount: '100',
  ttlMinutes: 5,
  note: ''
})
const generated = ref<GeneratedCodeVO>()
const pending = ref<AuthGrantVO[]>([])
const grants = ref<AuthGrantVO[]>([])
const ops = ref<SensitiveOpLogVO[]>([])
const req = reactive({ visible: false, opType: 'DISCOUNT', amount: '', reason: '' })

const loadPending = async () => {
  pending.value = await AuditApi.listPendingRemoteAuth()
}
const loadGrants = async () => {
  grants.value = await AuditApi.listAuthGrants(date.value)
}
const loadOps = async () => {
  ops.value = await AuditApi.listSensitiveOps(date.value)
}
const { storeId } = useStorePage(() => Promise.all([loadPending(), loadGrants(), loadOps()]))

const doGenerate = async () => {
  if (!gen.opTypes.length) return ElMessage.error('至少选择一种操作')
  let max: number
  try {
    max = toMinorUnits(gen.maxAmount)
  } catch (e: any) {
    return ElMessage.error(e.message)
  }
  generated.value = await AuditApi.generateAuthCode({
    opTypes: gen.opTypes,
    maxAmount: max,
    ttlMinutes: gen.ttlMinutes,
    note: gen.note || undefined
  })
  await loadGrants()
}

const doRevoke = async (id: string) => {
  await AuditApi.revokeAuthCode(id)
  ElMessage.success('已作废')
  if (generated.value && String(generated.value.grantId) === String(id)) generated.value = undefined
  await loadGrants()
}

const openRequest = () =>
  Object.assign(req, { visible: true, opType: 'DISCOUNT', amount: '', reason: '' })
const doRequest = async () => {
  let amount: number
  try {
    amount = toMinorUnits(req.amount)
  } catch (e: any) {
    return ElMessage.error(e.message)
  }
  if (!req.reason.trim()) return ElMessage.error('请填写原因')
  await AuditApi.requestRemoteAuth({ opType: req.opType, amount, reason: req.reason.trim() })
  req.visible = false
  ElMessage.success('已提交，等待店长审批')
  await loadPending()
}

const doDecide = async (row: AuthGrantVO, approve: boolean) => {
  const { value } = await ElMessageBox.prompt(
    approve ? '批准备注（可空）' : '拒绝原因（可空）',
    approve ? '批准' : '拒绝'
  )
  await AuditApi.decideRemoteAuth({ id: row.id, approve, note: value || undefined })
  ElMessage.success(approve ? '已批准' : '已拒绝')
  await Promise.all([loadPending(), loadGrants()])
}
</script>

<style scoped>
.code {
  font-family: monospace;
  font-size: 22px;
  font-weight: bold;
  letter-spacing: 4px;
}
</style>
