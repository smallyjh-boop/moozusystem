<template>
  <el-row :gutter="12">
    <el-col :span="9">
      <ContentWrap>
        <div class="flex items-center justify-between mb-8px">
          <span class="font-bold">挂账单位</span>
          <el-button type="primary" size="small" data-testid="corp-add" @click="openCustomer()"
            >新增单位</el-button
          >
        </div>
        <el-table
          :data="customers"
          size="small"
          highlight-current-row
          data-testid="corp-table"
          @row-click="(r: CorpCustomerViewVO) => select(String(r.customer.id))"
        >
          <el-table-column label="单位" min-width="120">
            <template #default="{ row }">
              {{ row.customer.name }}
              <el-tag v-if="row.customer.status !== 0" size="small" type="info">停用</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="额度" width="100">
            <template #default="{ row }">{{
              fmtMoney(row.customer.creditLimit, row.customer.currency)
            }}</template>
          </el-table-column>
          <el-table-column label="未还" width="100">
            <template #default="{ row }">{{
              fmtMoney(row.customer.usedAmount, row.customer.currency)
            }}</template>
          </el-table-column>
          <el-table-column label="可用" width="100">
            <template #default="{ row }">{{
              fmtMoney(row.available, row.customer.currency)
            }}</template>
          </el-table-column>
        </el-table>
      </ContentWrap>
    </el-col>
    <el-col :span="15">
      <ContentWrap>
        <el-empty v-if="!cur" description="从左侧选择挂账单位" />
        <template v-else>
          <div class="flex items-center gap-8px mb-8px">
            <span class="text-16px font-bold">{{ cur.customer.name }}</span>
            <span class="text-12px text-gray-500">
              编码 {{ cur.customer.code }} · 账期 {{ cur.customer.termDays }} 天 · 联系人
              {{ cur.customer.contactName || '-' }}
              {{ cur.contactMobileMasked || '' }}
            </span>
            <el-button link type="primary" class="ml-auto" @click="openCustomer(cur)"
              >编辑</el-button
            >
          </div>
          <el-tabs v-model="tab">
            <el-tab-pane label="签单人" name="signer">
              <el-button size="small" class="mb-8px" data-testid="signer-add" @click="openSigner()"
                >新增签单人</el-button
              >
              <el-table :data="cur.signers" size="small">
                <el-table-column label="姓名" prop="name" />
                <el-table-column label="手机" prop="mobileMasked" />
                <el-table-column label="状态">
                  <template #default="{ row }">{{ row.status === 0 ? '有效' : '停用' }}</template>
                </el-table-column>
                <el-table-column label="操作" width="80">
                  <template #default="{ row }">
                    <el-button link type="primary" @click="openSigner(row)">编辑</el-button>
                  </template>
                </el-table-column>
              </el-table>
            </el-tab-pane>
            <el-tab-pane label="挂账记录" name="charge">
              <el-table :data="charges" size="small" data-testid="corp-charge-table">
                <el-table-column label="营业日" prop="businessDate" width="110" />
                <el-table-column label="账单" prop="billId" min-width="170" />
                <el-table-column label="金额" width="110">
                  <template #default="{ row }">{{ fmtMoney(row.amount, row.currency) }}</template>
                </el-table-column>
                <el-table-column label="已还" width="110">
                  <template #default="{ row }">{{
                    fmtMoney(row.settledAmount, row.currency)
                  }}</template>
                </el-table-column>
                <el-table-column label="签单人" width="90">
                  <template #default="{ row }">{{ signerName(row.signerId) }}</template>
                </el-table-column>
                <el-table-column label="对账单" prop="statementId" width="170" />
              </el-table>
            </el-tab-pane>
            <el-tab-pane label="月结对账单" name="statement">
              <div class="flex items-center gap-8px mb-8px">
                <el-date-picker
                  v-model="period"
                  type="month"
                  value-format="YYYY-MM"
                  style="width: 130px"
                />
                <el-button
                  type="primary"
                  size="small"
                  data-testid="statement-generate"
                  @click="doGenerate"
                  >出对账单</el-button
                >
              </div>
              <el-table :data="statements" size="small" data-testid="statement-table">
                <el-table-column label="账期" prop="period" width="90" />
                <el-table-column label="区间" width="190">
                  <template #default="{ row }"
                    >{{ row.periodStart }} ~ {{ row.periodEnd }}</template
                  >
                </el-table-column>
                <el-table-column label="笔数" prop="chargeCount" width="60" />
                <el-table-column label="金额" width="110">
                  <template #default="{ row }">{{
                    fmtMoney(row.chargeAmount, row.currency)
                  }}</template>
                </el-table-column>
                <el-table-column label="已还" width="110">
                  <template #default="{ row }">{{
                    fmtMoney(row.settledAmount, row.currency)
                  }}</template>
                </el-table-column>
                <el-table-column label="到期" prop="dueDate" width="110" />
                <el-table-column label="状态" width="80">
                  <template #default="{ row }">{{ statusLabel(row.status) }}</template>
                </el-table-column>
                <el-table-column label="操作" width="70">
                  <template #default="{ row }">
                    <el-button link type="primary" @click="viewStatement(row.id)">明细</el-button>
                  </template>
                </el-table-column>
              </el-table>
            </el-tab-pane>
            <el-tab-pane label="还款" name="repay">
              <el-button
                size="small"
                type="primary"
                class="mb-8px"
                data-testid="repay-open"
                @click="openRepay"
                >登记还款</el-button
              >
              <el-table :data="repayments" size="small">
                <el-table-column label="时间" width="160">
                  <template #default="{ row }">{{ fmtTime(row.receivedAtUtc) }}</template>
                </el-table-column>
                <el-table-column label="金额" width="110">
                  <template #default="{ row }">{{ fmtMoney(row.amount, row.currency) }}</template>
                </el-table-column>
                <el-table-column label="方式" width="90">
                  <template #default="{ row }">{{
                    REPAY_METHODS[row.method] || row.method
                  }}</template>
                </el-table-column>
                <el-table-column label="凭证号" prop="reference" />
                <el-table-column label="备注" prop="remark" />
              </el-table>
            </el-tab-pane>
          </el-tabs>
        </template>
      </ContentWrap>
    </el-col>
  </el-row>

  <el-dialog v-model="cust.visible" title="挂账单位" width="480px">
    <el-form label-width="90px" @submit.prevent>
      <el-form-item label="编码"
        ><el-input v-model="cust.code" data-testid="corp-code"
      /></el-form-item>
      <el-form-item label="名称"
        ><el-input v-model="cust.name" data-testid="corp-name"
      /></el-form-item>
      <el-form-item label="额度（元）"
        ><el-input v-model="cust.creditLimit" data-testid="corp-limit"
      /></el-form-item>
      <el-form-item label="账期（天）"
        ><el-input-number v-model="cust.termDays" :min="0" :max="365"
      /></el-form-item>
      <el-form-item label="联系人"><el-input v-model="cust.contactName" /></el-form-item>
      <el-form-item label="联系手机"
        ><el-input v-model="cust.contactMobile" placeholder="留空不改"
      /></el-form-item>
      <el-form-item label="状态">
        <el-radio-group v-model="cust.status">
          <el-radio :value="0">启用</el-radio>
          <el-radio :value="1">停用</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="备注"><el-input v-model="cust.remark" /></el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="cust.visible = false">取消</el-button>
      <el-button type="primary" data-testid="corp-save" @click="saveCustomer">保存</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="signer.visible" title="签单人" width="400px">
    <el-form label-width="70px" @submit.prevent>
      <el-form-item label="姓名"
        ><el-input v-model="signer.name" data-testid="signer-name"
      /></el-form-item>
      <el-form-item label="手机"
        ><el-input v-model="signer.mobile" placeholder="留空不改"
      /></el-form-item>
      <el-form-item label="状态">
        <el-radio-group v-model="signer.status">
          <el-radio :value="0">有效</el-radio>
          <el-radio :value="1">停用</el-radio>
        </el-radio-group>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="signer.visible = false">取消</el-button>
      <el-button type="primary" data-testid="signer-save" @click="saveSigner">保存</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="repay.visible" title="登记还款" width="420px">
    <el-form label-width="80px" @submit.prevent>
      <el-form-item label="金额（元）"
        ><el-input v-model="repay.amount" data-testid="repay-amount"
      /></el-form-item>
      <el-form-item label="方式">
        <el-select v-model="repay.method">
          <el-option v-for="(v, k) in REPAY_METHODS" :key="k" :value="k" :label="v" />
        </el-select>
      </el-form-item>
      <el-form-item label="凭证号"><el-input v-model="repay.reference" /></el-form-item>
      <el-form-item label="备注"><el-input v-model="repay.remark" /></el-form-item>
    </el-form>
    <div class="text-12px text-gray-500">还款按挂账先后自动核销（先到期先还）。</div>
    <template #footer>
      <el-button @click="repay.visible = false">取消</el-button>
      <el-button type="primary" data-testid="repay-confirm" @click="doRepay">确认</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="stmtVisible" title="对账单明细" width="640px">
    <template v-if="stmt">
      <div class="mb-8px">
        {{ stmt.statement.period }}：{{ stmt.statement.chargeCount }} 笔，{{
          fmtMoney(stmt.statement.chargeAmount, stmt.statement.currency)
        }}， 到期 {{ stmt.statement.dueDate }}
      </div>
      <el-table :data="stmt.charges" size="small">
        <el-table-column label="营业日" prop="businessDate" />
        <el-table-column label="账单" prop="billId" />
        <el-table-column label="金额">
          <template #default="{ row }">{{ fmtMoney(row.amount, row.currency) }}</template>
        </el-table-column>
        <el-table-column label="已还">
          <template #default="{ row }">{{ fmtMoney(row.settledAmount, row.currency) }}</template>
        </el-table-column>
      </el-table>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import * as SvcApi from '@/api/moozu/service'
import type { CorpChargeVO, CorpCustomerViewVO, CorpStatementVO } from '@/api/moozu/service'
import { fmtMoney, toMinorUnits, IdempotentAction } from '@/views/moozu/common'
import { fmtTime, statusLabel } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'SvcCorp' })

const REPAY_METHODS: Record<string, string> = {
  TRANSFER: '银行转账',
  CASH: '现金',
  WECHAT: '微信',
  ALIPAY: '支付宝',
  OTHER: '其他'
}

const actions = new IdempotentAction()
const customers = ref<CorpCustomerViewVO[]>([])
const selectedId = ref('')
const tab = ref('charge')
const charges = ref<CorpChargeVO[]>([])
const statements = ref<CorpStatementVO[]>([])
const repayments = ref<any[]>([])
const period = ref(new Date().toISOString().slice(0, 7))
const stmt = ref<{ statement: CorpStatementVO; charges: CorpChargeVO[] }>()
const stmtVisible = ref(false)

const cur = computed(() => customers.value.find((c) => String(c.customer.id) === selectedId.value))
const signerName = (id?: string) =>
  cur.value?.signers.find((s) => String(s.id) === String(id))?.name || '-'

const loadCustomers = async () => {
  customers.value = await SvcApi.listCorpCustomers()
}
const loadDetail = async () => {
  if (!selectedId.value) return
  const [c, s, r] = await Promise.all([
    SvcApi.listCorpCharges(selectedId.value),
    SvcApi.listCorpStatements(selectedId.value),
    SvcApi.listCorpRepayments(selectedId.value)
  ])
  charges.value = c
  statements.value = s
  repayments.value = r.map((x: any) => x.repayment || x)
}
const select = async (id: string) => {
  selectedId.value = id
  await loadDetail()
}
const refresh = async () => {
  await loadCustomers()
  await loadDetail()
}
useStorePage(loadCustomers)

// ==================== 单位 ====================
const cust = reactive({
  visible: false,
  id: undefined as string | undefined,
  code: '',
  name: '',
  creditLimit: '',
  termDays: 30,
  contactName: '',
  contactMobile: '',
  status: 0,
  remark: ''
})
const openCustomer = (c?: CorpCustomerViewVO) =>
  Object.assign(cust, {
    visible: true,
    id: c?.customer.id,
    code: c?.customer.code || '',
    name: c?.customer.name || '',
    creditLimit: c ? fmtMoney(c.customer.creditLimit, 'X').replace('X ', '') : '',
    termDays: c?.customer.termDays ?? 30,
    contactName: c?.customer.contactName || '',
    contactMobile: '',
    status: c?.customer.status ?? 0,
    remark: c?.customer.remark || ''
  })
const saveCustomer = async () => {
  if (!cust.code.trim() || !cust.name.trim()) return ElMessage.error('请填写编码和名称')
  let limit: number
  try {
    limit = toMinorUnits(cust.creditLimit)
  } catch (e: any) {
    return ElMessage.error(e.message)
  }
  const v = await SvcApi.saveCorpCustomer({
    id: cust.id,
    code: cust.code.trim(),
    name: cust.name.trim(),
    creditLimit: limit,
    currency: 'CNY',
    termDays: cust.termDays,
    contactName: cust.contactName || undefined,
    contactMobile: cust.contactMobile.trim() || undefined,
    contactCountryCode: cust.contactMobile.trim() ? '86' : undefined,
    status: cust.status,
    remark: cust.remark || undefined
  })
  cust.visible = false
  ElMessage.success('已保存')
  await loadCustomers()
  await select(String(v.customer.id))
}

// ==================== 签单人 ====================
const signer = reactive({
  visible: false,
  id: undefined as string | undefined,
  name: '',
  mobile: '',
  status: 0
})
const openSigner = (s?: { id: string; name: string; status: number }) =>
  Object.assign(signer, {
    visible: true,
    id: s?.id,
    name: s?.name || '',
    mobile: '',
    status: s?.status ?? 0
  })
const saveSigner = async () => {
  if (!signer.name.trim()) return ElMessage.error('请填写姓名')
  await SvcApi.saveCorpSigner({
    id: signer.id,
    customerId: selectedId.value,
    name: signer.name.trim(),
    mobile: signer.mobile.trim() || undefined,
    countryCode: signer.mobile.trim() ? '86' : undefined,
    status: signer.status
  })
  signer.visible = false
  ElMessage.success('已保存')
  await loadCustomers()
}

// ==================== 对账单 / 还款 ====================
const doGenerate = async () => {
  if (!period.value) return ElMessage.error('请选择账期')
  const v = await SvcApi.generateCorpStatement(selectedId.value, period.value)
  ElMessage.success(`已出 ${v.statement.period} 对账单：${v.statement.chargeCount} 笔`)
  await loadDetail()
}
const viewStatement = async (id: string) => {
  stmt.value = await SvcApi.getCorpStatement(id)
  stmtVisible.value = true
}

const repay = reactive({
  visible: false,
  amount: '',
  method: 'TRANSFER',
  reference: '',
  remark: ''
})
const openRepay = () =>
  Object.assign(repay, { visible: true, amount: '', method: 'TRANSFER', reference: '', remark: '' })
const doRepay = async () => {
  let v: number
  try {
    v = toMinorUnits(repay.amount)
  } catch (e: any) {
    return ElMessage.error(e.message)
  }
  await actions.run(`repay:${selectedId.value}:${v}:${repay.reference}`, (idempotencyKey) =>
    SvcApi.repayCorp({
      customerId: selectedId.value,
      amount: v,
      method: repay.method,
      reference: repay.reference || undefined,
      remark: repay.remark || undefined,
      idempotencyKey
    })
  )
  repay.visible = false
  ElMessage.success('已登记还款')
  await refresh()
}
</script>
