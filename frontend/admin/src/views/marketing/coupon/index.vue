<template>
  <ContentWrap>
    <el-tabs v-model="tab">
      <!-- ==================== 券模板 ==================== -->
      <el-tab-pane label="券模板" name="template">
        <div class="flex items-center mb-12px">
          <span class="text-12px text-gray-500">立减券按金额抵扣；折扣券按实付万分比（8000 = 八折），可设最多抵扣</span>
          <el-button
            class="ml-auto"
            type="primary"
            v-hasPermi="['marketing:coupon:update']"
            data-testid="coupon-tpl-add"
            @click="openForm()"
          >
            新增券模板
          </el-button>
        </div>
        <el-table v-loading="loading" :data="templates" data-testid="coupon-tpl-table">
          <el-table-column label="编码" prop="code" width="100" />
          <el-table-column label="名称" prop="name" min-width="140" />
          <el-table-column label="面额" width="140">
            <template #default="{ row }">{{ faceLabel(row) }}</template>
          </el-table-column>
          <el-table-column label="门槛" width="100">
            <template #default="{ row }">{{ row.minSpend ? '满 ' + fmtMoney(row.minSpend, row.currency) : '无' }}</template>
          </el-table-column>
          <el-table-column label="有效期" width="80">
            <template #default="{ row }">{{ row.validDays }} 天</template>
          </el-table-column>
          <el-table-column label="已发 / 总量" width="110">
            <template #default="{ row }">{{ row.issuedCount || 0 }} / {{ row.totalQuota || '不限' }}</template>
          </el-table-column>
          <el-table-column label="每人限领" width="90">
            <template #default="{ row }">{{ row.perMemberLimit || '不限' }}</template>
          </el-table-column>
          <el-table-column label="可领取" width="70">
            <template #default="{ row }">{{ row.claimable ? '是' : '否' }}</template>
          </el-table-column>
          <el-table-column label="积分兑换" width="90">
            <template #default="{ row }">{{ row.exchangePoints || '-' }}</template>
          </el-table-column>
          <el-table-column label="状态" width="70">
            <template #default="{ row }">
              <el-tag size="small" :type="row.status === 0 ? 'success' : 'info'">{{ row.status === 0 ? '启用' : '停用' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="130">
            <template #default="{ row }">
              <el-button link type="primary" v-hasPermi="['marketing:coupon:update']" @click="openForm(row)">修改</el-button>
              <el-button link type="primary" v-hasPermi="['marketing:coupon:issue']" @click="openIssue(row)">发券</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- ==================== 发券 / 领券记录 ==================== -->
      <el-tab-pane label="发券 / 领券记录" name="records">
        <div class="flex items-center gap-8px mb-12px">
          <span>会员</span>
          <MemberPicker v-model="recordMemberId" data-testid="coupon-record-member" />
          <el-button :disabled="!recordMemberId" @click="loadRecords">刷新</el-button>
          <el-button class="ml-auto" type="primary" :disabled="!recordMemberId" v-hasPermi="['marketing:coupon:issue']" @click="openIssue()">
            给该会员发券
          </el-button>
        </div>
        <el-empty v-if="!recordMemberId" description="选择会员查看其券（发放、领取、使用、过期、作废）" />
        <el-table v-else :data="records" data-testid="coupon-record-table">
          <el-table-column label="券号" prop="couponNo" width="170" />
          <el-table-column label="券" min-width="130">
            <template #default="{ row }">{{ templateName(row.templateId) }}</template>
          </el-table-column>
          <el-table-column label="来源" width="90">
            <template #default="{ row }">{{ COUPON_SOURCES[row.source] || row.source }}</template>
          </el-table-column>
          <el-table-column label="状态" width="80">
            <template #default="{ row }">
              <el-tag size="small" :type="row.status === 'UNUSED' ? 'success' : 'info'">{{ COUPON_STATUS[row.status] || row.status }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="发放" width="140"><template #default="{ row }">{{ fmtTime(row.issuedAtUtc) }}</template></el-table-column>
          <el-table-column label="到期" width="140"><template #default="{ row }">{{ fmtTime(row.expiresAtUtc) }}</template></el-table-column>
          <el-table-column label="使用" width="140"><template #default="{ row }">{{ fmtTime(row.usedAtUtc) }}</template></el-table-column>
          <el-table-column label="抵扣" width="90">
            <template #default="{ row }">{{ row.discountAmount ? fmtMoney(row.discountAmount) : '-' }}</template>
          </el-table-column>
          <el-table-column label="操作" width="80">
            <template #default="{ row }">
              <el-button v-if="row.status === 'UNUSED'" link type="danger" v-hasPermi="['marketing:coupon:issue']" @click="revoke(row)">作废</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>
  </ContentWrap>

  <!-- 模板表单 -->
  <el-dialog v-model="formVisible" :title="editing ? '修改券模板' : '新增券模板'" width="560px">
    <el-form :model="form" label-width="100px">
      <el-form-item label="编码" required>
        <el-input v-model="form.code" :disabled="editing" maxlength="32" style="width: 160px" data-testid="coupon-code" />
      </el-form-item>
      <el-form-item label="名称" required><el-input v-model="form.name" data-testid="coupon-name" /></el-form-item>
      <el-form-item label="类型">
        <el-radio-group v-model="form.couponType">
          <el-radio value="CASH">立减</el-radio>
          <el-radio value="DISCOUNT">折扣</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item v-if="form.couponType === 'CASH'" label="立减（元）" required>
        <el-input v-model="faceYuan" style="width: 140px" data-testid="coupon-face" />
      </el-form-item>
      <template v-else>
        <el-form-item label="实付比例" required>
          <el-input-number v-model="form.faceValue" :min="1" :max="9999" :step="500" />
          <span class="ml-8px text-12px text-gray-500">万分比，8000 = 八折</span>
        </el-form-item>
        <el-form-item label="最多抵扣（元）"><el-input v-model="maxDiscountYuan" style="width: 140px" placeholder="不限" /></el-form-item>
      </template>
      <el-form-item label="门槛（元）"><el-input v-model="minSpendYuan" style="width: 140px" placeholder="0 = 无门槛" /></el-form-item>
      <el-form-item label="币种">
        <el-select v-model="form.currency" style="width: 100px">
          <el-option v-for="c in ['CNY', 'HKD', 'THB', 'SGD', 'MYR', 'USD']" :key="c" :label="c" :value="c" />
        </el-select>
      </el-form-item>
      <el-form-item label="有效天数" required><el-input-number v-model="form.validDays" :min="1" :max="3650" /></el-form-item>
      <el-form-item label="总量"><el-input-number v-model="form.totalQuota" :min="0" /><span class="ml-8px text-12px text-gray-500">0 不限</span></el-form-item>
      <el-form-item label="每人限领"><el-input-number v-model="form.perMemberLimit" :min="0" /><span class="ml-8px text-12px text-gray-500">0 不限</span></el-form-item>
      <el-form-item label="允许领取"><el-switch v-model="form.claimable" /></el-form-item>
      <el-form-item label="兑换积分"><el-input-number v-model="form.exchangePoints" :min="0" /><span class="ml-8px text-12px text-gray-500">0 不可兑换</span></el-form-item>
      <el-form-item label="适用门店">
        <el-select v-model="form.storeIds" multiple clearable placeholder="不选 = 全品牌" style="width: 320px">
          <el-option v-for="s in moozuStore.stores" :key="s.id" :label="s.name" :value="String(s.id)" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <el-radio-group v-model="form.status">
          <el-radio :value="0">启用</el-radio>
          <el-radio :value="1">停用</el-radio>
        </el-radio-group>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="formVisible = false">取消</el-button>
      <el-button type="primary" :loading="busy" data-testid="coupon-save" @click="save">保存</el-button>
    </template>
  </el-dialog>

  <!-- 发券 / 代领 -->
  <el-dialog v-model="issueVisible" title="发券" width="460px">
    <el-form label-width="80px">
      <el-form-item label="券模板" required>
        <el-select v-model="issue.templateId">
          <el-option v-for="t in templates.filter((x) => x.status === 0)" :key="t.id" :label="t.name" :value="String(t.id)" />
        </el-select>
      </el-form-item>
      <el-form-item label="会员" required><MemberPicker v-model="issue.memberId" /></el-form-item>
      <el-form-item label="方式">
        <el-radio-group v-model="issue.mode">
          <el-radio value="issue">手工发放</el-radio>
          <el-radio value="claim">前台代领（模板须允许领取）</el-radio>
        </el-radio-group>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="issueVisible = false">取消</el-button>
      <el-button type="primary" :loading="busy" @click="doIssue">发券</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { onMounted, reactive, ref, watch } from 'vue'
import { ElMessageBox } from 'element-plus'
import * as MktApi from '@/api/moozu/marketing'
import { COUPON_SOURCES, COUPON_STATUS } from '@/api/moozu/marketing'
import type { CouponTemplateVO, CouponVO } from '@/api/moozu/marketing'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { FormError, IdempotentAction, fmtMoney, fmtTime, money, parseJson, runSafe, sameId } from '@/views/moozu/adminHelpers'
import MemberPicker from '@/views/member/components/MemberPicker.vue'

defineOptions({ name: 'MarketingCoupon' })

const moozuStore = useMoozuStore()
const actions = new IdempotentAction()
const tab = ref('template')
const loading = ref(false)
const busy = ref(false)
const templates = ref<CouponTemplateVO[]>([])
const templateName = (id: any) => templates.value.find((t) => sameId(t.id, id))?.name || id
const faceLabel = (t: CouponTemplateVO) =>
  t.couponType === 'CASH'
    ? '立减 ' + fmtMoney(t.faceValue, t.currency)
    : t.faceValue / 1000 + ' 折' + (t.maxDiscount ? '（最多 ' + fmtMoney(t.maxDiscount, t.currency) + '）' : '')

const load = async () => {
  loading.value = true
  try {
    templates.value = await MktApi.getCouponTemplateList()
  } catch {
    templates.value = []
  } finally {
    loading.value = false
  }
}

// ==================== 模板 ====================
const formVisible = ref(false)
const editing = ref(false)
const newForm = (): CouponTemplateVO & { storeIds: string[] } => ({
  code: '',
  name: '',
  couponType: 'CASH',
  faceValue: 0,
  currency: 'CNY',
  validDays: 30,
  totalQuota: 0,
  perMemberLimit: 0,
  claimable: false,
  exchangePoints: 0,
  storeIds: [],
  status: 0
})
const form = ref(newForm())
const faceYuan = ref('')
const minSpendYuan = ref('')
const maxDiscountYuan = ref('')
const yuan = (v?: number) => (v ? String(v / 100) : '')
const openForm = (row?: CouponTemplateVO) => {
  editing.value = !!row
  form.value = row ? { ...row, storeIds: parseJson<any[]>(row.storeIds, []).map(String) } : newForm()
  faceYuan.value = row && row.couponType === 'CASH' ? yuan(row.faceValue) : ''
  if (row && row.couponType === 'DISCOUNT') form.value.faceValue = row.faceValue
  else if (!row) form.value.faceValue = 8000
  minSpendYuan.value = yuan(row?.minSpend)
  maxDiscountYuan.value = yuan(row?.maxDiscount)
  formVisible.value = true
}
const save = async () => {
  busy.value = true
  const ok = await runSafe(async () => {
    const f = form.value
    if (!f.code.trim() || !f.name.trim()) throw new FormError('编码和名称必填')
    return MktApi.saveCouponTemplate({
      ...f,
      code: f.code.trim(),
      faceValue: f.couponType === 'CASH' ? money(faceYuan.value, '立减金额') : f.faceValue,
      minSpend: minSpendYuan.value ? money(minSpendYuan.value, '门槛') : 0,
      maxDiscount: f.couponType === 'DISCOUNT' && maxDiscountYuan.value ? money(maxDiscountYuan.value, '最多抵扣') : 0
    })
  }, '已保存')
  busy.value = false
  if (ok) {
    formVisible.value = false
    await load()
  }
}

// ==================== 发券 ====================
const issueVisible = ref(false)
const issue = reactive({ templateId: '', memberId: undefined as string | undefined, mode: 'issue' })
const openIssue = (row?: CouponTemplateVO) => {
  issue.templateId = row ? String(row.id) : issue.templateId || String(templates.value.find((t) => t.status === 0)?.id || '')
  issue.memberId = recordMemberId.value || issue.memberId
  issue.mode = 'issue'
  actions.reset('issue')
  issueVisible.value = true
}
watch(() => [issue.templateId, issue.memberId, issue.mode], () => actions.reset('issue'))
const doIssue = async () => {
  busy.value = true
  const r = await runSafe(async () => {
    if (!issue.templateId || !issue.memberId) throw new FormError('请选择券模板和会员')
    const body = (k: string) => ({ templateId: issue.templateId, memberId: issue.memberId!, idempotencyKey: k })
    return actions.run('issue', (k) => (issue.mode === 'claim' ? MktApi.claimCoupon(body(k)) : MktApi.issueCoupon(body(k))))
  }, '已发券')
  busy.value = false
  if (!r) return
  issueVisible.value = false
  recordMemberId.value = issue.memberId
  await Promise.all([load(), loadRecords()])
}

// ==================== 记录 ====================
const recordMemberId = ref<string>()
const records = ref<CouponVO[]>([])
const loadRecords = async () => {
  if (!recordMemberId.value) return
  records.value = (await runSafe(() => MktApi.getMemberCoupons(recordMemberId.value!))) || []
}
watch(recordMemberId, loadRecords)
const revoke = async (row: CouponVO) => {
  const ok = await runSafe(async () => {
    await ElMessageBox.confirm(`作废券 ${row.couponNo}？`, '确认')
    return MktApi.revokeCoupon(row.id)
  }, '已作废')
  if (ok !== undefined) await loadRecords()
}

onMounted(async () => {
  await Promise.all([load(), moozuStore.load().catch(() => undefined)])
})
</script>
