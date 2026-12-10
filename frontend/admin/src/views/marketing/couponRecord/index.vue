<template>
  <ContentWrap>
    <el-form :inline="true" :model="query" class="-mb-15px" @submit.prevent>
      <el-form-item label="券模板">
        <el-select v-model="query.templateId" clearable filterable placeholder="全部" style="width: 180px" data-testid="cr-template">
          <el-option v-for="t in templates" :key="t.id" :label="`${t.code} · ${t.name}`" :value="String(t.id)" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="query.status" clearable placeholder="全部" style="width: 110px" data-testid="cr-status">
          <el-option v-for="(l, v) in COUPON_STATUS" :key="v" :label="l" :value="v" />
        </el-select>
      </el-form-item>
      <el-form-item label="来源">
        <el-select v-model="query.source" clearable placeholder="全部" style="width: 120px">
          <el-option v-for="(l, v) in COUPON_SOURCES" :key="v" :label="l" :value="v" />
        </el-select>
      </el-form-item>
      <el-form-item label="会员">
        <MemberPicker v-model="query.memberId" data-testid="cr-member" />
      </el-form-item>
      <el-form-item label="核销门店">
        <el-select v-model="query.usedStoreId" clearable placeholder="全部" style="width: 150px">
          <el-option v-for="s in moozuStore.stores" :key="s.id" :label="s.name" :value="String(s.id)" />
        </el-select>
      </el-form-item>
      <el-form-item label="券号">
        <el-input v-model="query.couponNo" clearable placeholder="完整券号" style="width: 170px" @keyup.enter="search" />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" data-testid="cr-search" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>
  </ContentWrap>

  <ContentWrap>
    <div class="text-12px text-gray-500 mb-8px">
      全品牌的券（发放、领取、使用、过期、作废）；到期但过期任务还没跑的券按"已过期"显示和筛选
    </div>
    <el-table v-loading="loading" :data="list" data-testid="cr-table">
      <el-table-column label="券号" prop="couponNo" width="170" />
      <el-table-column label="券" min-width="130">
        <template #default="{ row }">{{ row.templateName || row.templateId }}</template>
      </el-table-column>
      <el-table-column label="会员" min-width="110">
        <template #default="{ row }">{{ row.memberNickname || '未命名' }}</template>
      </el-table-column>
      <el-table-column label="来源" width="90">
        <template #default="{ row }">{{ COUPON_SOURCES[row.source] || row.source }}</template>
      </el-table-column>
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <el-tag size="small" :type="row.effectiveStatus === 'UNUSED' ? 'success' : row.effectiveStatus === 'USED' ? 'primary' : 'info'">
            {{ COUPON_STATUS[row.effectiveStatus] || row.effectiveStatus }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="发放" width="140"><template #default="{ row }">{{ fmtTime(row.issuedAtUtc) }}</template></el-table-column>
      <el-table-column label="到期" width="140"><template #default="{ row }">{{ fmtTime(row.expiresAtUtc) }}</template></el-table-column>
      <el-table-column label="使用" width="140"><template #default="{ row }">{{ fmtTime(row.usedAtUtc) }}</template></el-table-column>
      <el-table-column label="核销门店" width="120">
        <template #default="{ row }">{{ storeName(row.usedStoreId) }}</template>
      </el-table-column>
      <el-table-column label="抵扣" width="90">
        <template #default="{ row }">{{ row.discountAmount ? fmtMoney(row.discountAmount) : '-' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="80">
        <template #default="{ row }">
          <el-button
            v-if="row.effectiveStatus === 'UNUSED'"
            link
            type="danger"
            v-hasPermi="['marketing:coupon:issue']"
            @click="revoke(row)"
          >
            作废
          </el-button>
        </template>
      </el-table-column>
    </el-table>
    <Pagination v-model:page="query.pageNo" v-model:limit="query.pageSize" :total="total" @pagination="load" />
  </ContentWrap>
</template>

<script lang="ts" setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import * as MarketingApi from '@/api/moozu/marketing'
import { COUPON_SOURCES, COUPON_STATUS } from '@/api/moozu/marketing'
import type { CouponPageItemVO, CouponTemplateVO } from '@/api/moozu/marketing'
import MemberPicker from '@/views/member/components/MemberPicker.vue'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { fmtMoney, fmtTime, runSafe, sameId } from '@/views/moozu/adminHelpers'

defineOptions({ name: 'MoozuMarketingCouponRecord' })

const moozuStore = useMoozuStore()
const loading = ref(false)
const list = ref<CouponPageItemVO[]>([])
const total = ref(0)
const templates = ref<CouponTemplateVO[]>([])

interface Query {
  pageNo: number
  pageSize: number
  templateId?: string
  status?: string
  source?: string
  memberId?: string
  usedStoreId?: string
  couponNo?: string
}
const query = reactive<Query>({ pageNo: 1, pageSize: 20 })

const storeName = (id: any) => {
  if (!id) return '-'
  return moozuStore.stores.find((s: any) => sameId(s.id, id))?.name || String(id)
}

const load = async () => {
  loading.value = true
  try {
    const page = await MarketingApi.getCouponPage({
      pageNo: query.pageNo,
      pageSize: query.pageSize,
      templateId: query.templateId || undefined,
      status: query.status || undefined,
      source: query.source || undefined,
      memberId: query.memberId || undefined,
      usedStoreId: query.usedStoreId || undefined,
      couponNo: query.couponNo?.trim() || undefined
    })
    list.value = page.list
    total.value = page.total
  } catch {
    list.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}
const search = () => {
  query.pageNo = 1
  load()
}
const reset = () => {
  Object.assign(query, {
    pageNo: 1,
    templateId: undefined,
    status: undefined,
    source: undefined,
    memberId: undefined,
    usedStoreId: undefined,
    couponNo: undefined
  })
  load()
}

const revoke = async (row: CouponPageItemVO) => {
  const ok = await runSafe(async () => {
    await ElMessageBox.confirm(`作废券 ${row.couponNo}？作废后不能再使用`, '确认')
    return MarketingApi.revokeCoupon(row.id)
  }, '已作废')
  if (ok !== undefined) await load()
}

onMounted(async () => {
  try {
    templates.value = await MarketingApi.getCouponTemplateList()
  } catch {
    templates.value = []
  }
  await load()
  moozuStore.load().catch(() => undefined)
})
</script>
