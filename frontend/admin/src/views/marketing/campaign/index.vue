<template>
  <ContentWrap>
    <div class="flex flex-wrap items-center gap-8px mb-12px">
      <span class="font-bold">活动</span>
      <span class="text-12px text-gray-500">
        人群发券可立即执行；生日关怀、沉睡唤醒每营业日由定时任务执行（也可手动执行）；充值送在储值充值时按档位赠送
      </span>
      <div class="ml-auto flex gap-8px">
        <el-button v-hasPermi="['marketing:campaign:run']" @click="runJob">执行每日任务</el-button>
        <el-button v-hasPermi="['marketing:recharge:create']" :disabled="!storeId" @click="rechargeVisible = true">充值（充值送）</el-button>
        <el-button type="primary" v-hasPermi="['marketing:campaign:update']" data-testid="campaign-add" @click="openForm()">
          新建活动
        </el-button>
      </div>
    </div>
    <el-table v-loading="loading" :data="list" data-testid="campaign-table">
      <el-table-column label="名称" prop="name" min-width="150" />
      <el-table-column label="类型" width="100">
        <template #default="{ row }">{{ CAMPAIGN_TYPES[row.campaignType] || row.campaignType }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag size="small" :type="CAMPAIGN_STATUS[row.status]?.type">{{ CAMPAIGN_STATUS[row.status]?.label || row.status }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="人群" width="120">
        <template #default="{ row }">{{ segmentName(row.segmentId) }}</template>
      </el-table-column>
      <el-table-column label="券" width="120">
        <template #default="{ row }">{{ templateName(row.couponTemplateId) }}</template>
      </el-table-column>
      <el-table-column label="通道" width="100">
        <template #default="{ row }">{{ CHANNELS[row.channel] || row.channel || '不发消息' }}</template>
      </el-table-column>
      <el-table-column label="频率" width="80">
        <template #default="{ row }">{{ row.schedule === 'DAILY' ? '每日' : '一次' }}</template>
      </el-table-column>
      <el-table-column label="参数" min-width="140">
        <template #default="{ row }">{{ paramsLabel(row) }}</template>
      </el-table-column>
      <el-table-column label="最近批次" prop="lastRunKey" width="110" />
      <el-table-column label="操作" width="260" fixed="right">
        <template #default="{ row }">
          <el-button v-if="row.status === 'DRAFT' || row.status === 'PAUSED'" link type="primary" @click="openForm(row)">修改</el-button>
          <el-button
            v-if="row.status === 'DRAFT' || row.status === 'PAUSED'"
            link
            type="success"
            :data-testid="'campaign-activate-' + row.id"
            @click="changeStatus(row, 'activate')"
          >
            启用
          </el-button>
          <el-button v-if="row.status === 'ACTIVE'" link type="warning" @click="changeStatus(row, 'pause')">暂停</el-button>
          <el-button
            v-if="row.status === 'ACTIVE' && row.campaignType !== 'RECHARGE_BONUS'"
            link
            type="primary"
            v-hasPermi="['marketing:campaign:run']"
            :data-testid="'campaign-execute-' + row.id"
            @click="execute(row)"
          >
            立即执行
          </el-button>
          <el-button v-if="row.status !== 'ENDED'" link type="danger" @click="changeStatus(row, 'end')">结束</el-button>
          <el-button link @click="router.push({ path: '/moozu-marketing/stats', query: { campaignId: row.id } })">效果</el-button>
          <el-button link @click="router.push({ path: '/moozu-marketing/touch', query: { campaignId: row.id } })">触达</el-button>
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <!-- 新建 / 修改 -->
  <el-dialog v-model="formVisible" :title="form.id ? '修改活动' : '新建活动'" width="620px">
    <el-form :model="form" label-width="100px">
      <el-form-item label="类型" required>
        <el-radio-group v-model="form.campaignType" :disabled="!!form.id" data-testid="campaign-type">
          <el-radio-button v-for="(l, v) in CAMPAIGN_TYPES" :key="v" :value="v">{{ l }}</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="名称" required><el-input v-model="form.name" maxlength="64" data-testid="campaign-name" /></el-form-item>

      <template v-if="form.campaignType === 'RECHARGE_BONUS'">
        <el-form-item label="档位" required>
          <div class="w-full">
            <div v-for="(t, i) in tiers" :key="i" class="flex items-center gap-6px mb-6px">
              <span>充</span>
              <el-input v-model="t.minPrincipal" style="width: 100px" placeholder="元" />
              <span>送</span>
              <el-input v-model="t.bonus" style="width: 90px" placeholder="元" />
              <span>+ 券</span>
              <el-select v-model="t.couponTemplateId" clearable style="width: 150px" placeholder="不送券">
                <el-option v-for="c in templates" :key="c.id" :label="c.name" :value="String(c.id)" />
              </el-select>
              <el-button link type="danger" @click="tiers.splice(i, 1)">删除</el-button>
            </div>
            <el-button link type="primary" @click="tiers.push({ minPrincipal: '', bonus: '0', couponTemplateId: undefined })">+ 加档位</el-button>
          </div>
        </el-form-item>
      </template>
      <template v-else>
        <el-form-item :label="form.campaignType === 'COUPON_PUSH' ? '人群' : '限定人群'" :required="form.campaignType === 'COUPON_PUSH'">
          <el-select v-model="form.segmentId" clearable placeholder="选择人群" style="width: 240px" data-testid="campaign-segment">
            <el-option v-for="s in segments" :key="s.id" :label="s.name" :value="String(s.id)" />
          </el-select>
          <span v-if="form.campaignType !== 'COUPON_PUSH'" class="ml-8px text-12px text-gray-500">可选，不选为全部会员</span>
        </el-form-item>
        <el-form-item v-if="form.campaignType === 'COUPON_PUSH'" label="频率">
          <el-radio-group v-model="form.schedule">
            <el-radio value="ONCE">执行一次</el-radio>
            <el-radio value="DAILY">每营业日</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="form.campaignType === 'BIRTHDAY'" label="提前天数">
          <el-input-number v-model="params.daysBefore" :min="0" :max="30" />
          <span class="ml-8px text-12px text-gray-500">0 为生日当天</span>
        </el-form-item>
        <el-form-item v-if="form.campaignType === 'DORMANT'" label="沉睡天数" required>
          <el-input-number v-model="params.dormantDays" :min="1" :max="3650" />
          <span class="ml-8px text-12px text-gray-500">多少天未到店</span>
        </el-form-item>
        <el-form-item label="送券">
          <el-select v-model="form.couponTemplateId" clearable placeholder="不送券" style="width: 240px" data-testid="campaign-coupon">
            <el-option v-for="c in templates" :key="c.id" :label="c.name" :value="String(c.id)" />
          </el-select>
        </el-form-item>
        <el-form-item label="触达通道">
          <el-select v-model="form.channel" clearable placeholder="不发消息" style="width: 200px" data-testid="campaign-channel">
            <el-option v-for="(l, v) in CHANNELS" :key="v" :label="l" :value="v" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="form.channel" label="消息模板" required>
          <el-input v-model="form.messageTemplate" type="textarea" :rows="3" data-testid="campaign-message" />
          <div class="text-12px text-gray-500">占位符：{nickname} 昵称、{couponName} 券名、{expireDate} 券到期日</div>
        </el-form-item>
      </template>
    </el-form>
    <template #footer>
      <el-button @click="formVisible = false">取消</el-button>
      <el-button type="primary" :loading="busy" data-testid="campaign-save" @click="save">保存</el-button>
    </template>
  </el-dialog>

  <!-- 执行结果 -->
  <el-dialog v-model="runVisible" title="执行结果" width="420px">
    <el-descriptions v-if="lastRun" :column="2" border size="small" data-testid="campaign-run-result">
      <el-descriptions-item label="批次">{{ lastRun.runKey }}</el-descriptions-item>
      <el-descriptions-item label="状态">{{ lastRun.status === 'DONE' ? '完成' : lastRun.status }}</el-descriptions-item>
      <el-descriptions-item label="目标人数">{{ lastRun.targeted }}</el-descriptions-item>
      <el-descriptions-item label="已发送">{{ lastRun.sent }}</el-descriptions-item>
      <el-descriptions-item label="跳过">{{ lastRun.skipped }}</el-descriptions-item>
      <el-descriptions-item label="失败">{{ lastRun.failed }}</el-descriptions-item>
      <el-descriptions-item label="发券">{{ lastRun.couponsIssued }}</el-descriptions-item>
    </el-descriptions>
    <template #footer>
      <el-button type="primary" @click="runVisible = false">知道了</el-button>
    </template>
  </el-dialog>

  <!-- 充值送 -->
  <el-dialog v-model="rechargeVisible" title="储值充值（命中充值送活动自动赠送）" width="440px">
    <el-form label-width="80px">
      <el-form-item label="会员"><MemberPicker v-model="recharge.memberId" /></el-form-item>
      <el-form-item label="本金（元）"><el-input v-model="recharge.principal" style="width: 140px" /></el-form-item>
    </el-form>
    <el-alert v-if="rechargeResult" type="success" :closable="false" :title="rechargeResult" />
    <template #footer>
      <el-button @click="rechargeVisible = false">关闭</el-button>
      <el-button type="primary" :loading="busy" @click="doRecharge">充值</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import * as MktApi from '@/api/moozu/marketing'
import { CAMPAIGN_STATUS, CAMPAIGN_TYPES, CHANNELS } from '@/api/moozu/marketing'
import type { CampaignRunVO, CampaignSave, CampaignVO, CouponTemplateVO, SegmentVO } from '@/api/moozu/marketing'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { FormError, IdempotentAction, fmtMoney, money, parseJson, runSafe, sameId } from '@/views/moozu/adminHelpers'
import MemberPicker from '@/views/member/components/MemberPicker.vue'

defineOptions({ name: 'MarketingCampaign' })

const router = useRouter()
const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const actions = new IdempotentAction()
const loading = ref(false)
const busy = ref(false)
const list = ref<CampaignVO[]>([])
const segments = ref<SegmentVO[]>([])
const templates = ref<CouponTemplateVO[]>([])
const segmentName = (id: any) => (id ? segments.value.find((s) => sameId(s.id, id))?.name || id : '-')
const templateName = (id: any) => (id ? templates.value.find((t) => sameId(t.id, id))?.name || id : '-')
const paramsLabel = (c: CampaignVO) => {
  const p = parseJson<any>(c.params, {})
  if (c.campaignType === 'BIRTHDAY') return `提前 ${p.daysBefore ?? 0} 天`
  if (c.campaignType === 'DORMANT') return `${p.dormantDays} 天未到店`
  if (c.campaignType === 'RECHARGE_BONUS')
    return (p.tiers || [])
      .map((t: any) => `充 ${fmtMoney(t.minPrincipal)} 送 ${fmtMoney(t.bonus)}${t.couponTemplateId ? ' + 券' : ''}`)
      .join('；')
  return '-'
}

const load = async () => {
  loading.value = true
  try {
    const [c, s, t] = await Promise.all([MktApi.getCampaignList(), MktApi.getSegmentList(), MktApi.getCouponTemplateList()])
    list.value = c
    segments.value = s
    templates.value = t
  } catch {
    list.value = []
  } finally {
    loading.value = false
  }
}

// ==================== 表单 ====================
const formVisible = ref(false)
const form = ref<CampaignSave>({ name: '', campaignType: 'COUPON_PUSH', schedule: 'ONCE' })
const params = reactive<{ daysBefore: number; dormantDays: number }>({ daysBefore: 0, dormantDays: 60 })
const tiers = ref<{ minPrincipal: string; bonus: string; couponTemplateId?: string }[]>([])
const openForm = (row?: CampaignVO) => {
  if (row) {
    const p = parseJson<any>(row.params, {})
    form.value = {
      id: String(row.id),
      name: row.name,
      campaignType: row.campaignType,
      segmentId: row.segmentId ? String(row.segmentId) : undefined,
      couponTemplateId: row.couponTemplateId ? String(row.couponTemplateId) : undefined,
      channel: row.channel || undefined,
      messageTemplate: row.messageTemplate,
      schedule: row.schedule
    }
    params.daysBefore = p.daysBefore ?? 0
    params.dormantDays = p.dormantDays ?? 60
    tiers.value = (p.tiers || []).map((t: any) => ({
      minPrincipal: String(t.minPrincipal / 100),
      bonus: String(t.bonus / 100),
      couponTemplateId: t.couponTemplateId ? String(t.couponTemplateId) : undefined
    }))
  } else {
    form.value = {
      name: '',
      campaignType: 'COUPON_PUSH',
      schedule: 'ONCE',
      channel: 'SMS',
      messageTemplate: '{nickname}，送你{couponName}，{expireDate} 前有效，回 TD 退订'
    }
    params.daysBefore = 0
    params.dormantDays = 60
    tiers.value = [{ minPrincipal: '500', bonus: '50', couponTemplateId: undefined }]
  }
  formVisible.value = true
}
const save = async () => {
  busy.value = true
  const r = await runSafe(async () => {
    const f = form.value
    if (!f.name.trim()) throw new FormError('请填写活动名称')
    const body: CampaignSave = { ...f, name: f.name.trim(), channel: f.channel || undefined }
    if (f.campaignType === 'RECHARGE_BONUS') {
      body.params = {
        tiers: tiers.value.map((t) => ({
          minPrincipal: money(t.minPrincipal, '充值门槛'),
          bonus: money(t.bonus || '0', '赠送金'),
          couponTemplateId: t.couponTemplateId || undefined
        }))
      }
      body.segmentId = undefined
      body.couponTemplateId = undefined
      body.channel = undefined
    } else if (f.campaignType === 'BIRTHDAY') {
      body.params = { daysBefore: params.daysBefore }
    } else if (f.campaignType === 'DORMANT') {
      body.params = { dormantDays: params.dormantDays }
    }
    if (!body.channel) body.messageTemplate = undefined
    return MktApi.saveCampaign(body)
  }, '已保存')
  busy.value = false
  if (r) {
    formVisible.value = false
    await load()
  }
}

// ==================== 状态 / 执行 ====================
const changeStatus = async (row: CampaignVO, action: string) => {
  const r = await runSafe(() => MktApi.changeCampaignStatus(row.id, action), '已更新')
  if (r) await load()
}
const runVisible = ref(false)
const lastRun = ref<CampaignRunVO>()
const execute = async (row: CampaignVO) => {
  const r = await runSafe(() => MktApi.executeCampaign(row.id))
  if (!r) return
  lastRun.value = r
  runVisible.value = true
  await load()
}
const runJob = async () => {
  const r = await runSafe(() => MktApi.runMarketingJob())
  if (r !== undefined) {
    ElMessage.success('每日任务已执行')
    await load()
  }
}

// ==================== 充值送 ====================
const rechargeVisible = ref(false)
const recharge = reactive({ memberId: undefined as string | undefined, principal: '' })
const rechargeResult = ref('')
watch(() => [recharge.memberId, recharge.principal], () => actions.reset('recharge'))
const doRecharge = async () => {
  busy.value = true
  const r = await runSafe(async () => {
    if (!recharge.memberId) throw new FormError('请选择会员')
    const principal = money(recharge.principal, '本金')
    return actions.run('recharge', (k) => MktApi.rechargeWithBonus({ memberId: recharge.memberId!, principal, idempotencyKey: k }))
  })
  busy.value = false
  if (!r) return
  const bonus = r.grant?.bonus ?? 0
  rechargeResult.value = r.campaignId
    ? `充值成功，命中充值送：送 ${fmtMoney(bonus)}${r.coupon ? ' + 券 ' + r.coupon.couponNo : ''}`
    : '充值成功（未命中充值送活动）'
}

onMounted(load)
</script>
