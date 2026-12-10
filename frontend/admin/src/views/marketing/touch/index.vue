<template>
  <ContentWrap>
    <el-tabs v-model="tab">
      <!-- ==================== 触达记录 ==================== -->
      <el-tab-pane label="触达记录" name="touch">
        <div class="flex flex-wrap items-center gap-8px mb-12px">
          <el-radio-group v-model="by" size="small">
            <el-radio-button value="campaign">按活动</el-radio-button>
            <el-radio-button value="member">按会员</el-radio-button>
          </el-radio-group>
          <el-select v-if="by === 'campaign'" v-model="campaignId" placeholder="选择活动" style="width: 220px" data-testid="touch-campaign">
            <el-option v-for="c in campaigns" :key="c.id" :label="c.name" :value="String(c.id)" />
          </el-select>
          <MemberPicker v-else v-model="memberId" />
          <el-button @click="load">查询</el-button>
          <el-select v-model="statusFilter" clearable placeholder="全部状态" class="ml-auto" style="width: 130px">
            <el-option v-for="(l, v) in TOUCH_STATUS" :key="v" :label="l" :value="v" />
          </el-select>
        </div>
        <el-table v-loading="loading" :data="shown" data-testid="touch-table">
          <el-table-column label="时间" width="150"><template #default="{ row }">{{ fmtTime(row.touchedAtUtc) }}</template></el-table-column>
          <el-table-column label="活动" width="130"><template #default="{ row }">{{ campaignName(row.campaignId) }}</template></el-table-column>
          <el-table-column label="通道" width="100"><template #default="{ row }">{{ CHANNELS[row.channel] || row.channel }}</template></el-table-column>
          <el-table-column label="收件人" prop="recipientMasked" width="130" />
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag size="small" :type="row.status === 'SENT' ? 'success' : row.status === 'FAILED' ? 'danger' : 'info'">
                {{ TOUCH_STATUS[row.status] || row.status }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="内容" prop="content" min-width="220" show-overflow-tooltip />
          <el-table-column label="转化" width="120">
            <template #default="{ row }">{{ row.convertedBillId ? '到店 ' + fmtMoney(row.convertedAmount) : '-' }}</template>
          </el-table-column>
          <el-table-column label="失败原因" prop="failReason" width="120" show-overflow-tooltip />
          <el-table-column v-if="by === 'member'" label="操作" width="90">
            <template #default="{ row }">
              <el-button link type="warning" v-hasPermi="['marketing:unsubscribe:update']" @click="unsub(row.channel)">退订</el-button>
            </template>
          </el-table-column>
        </el-table>
        <template v-if="by === 'member' && memberId">
          <div class="font-bold mt-16px mb-8px">退订记录</div>
          <el-table :data="unsubs" size="small">
            <el-table-column label="通道" width="120"><template #default="{ row }">{{ CHANNELS[row.channel] || row.channel }}</template></el-table-column>
            <el-table-column label="原因" prop="reason" />
            <el-table-column label="操作" width="100">
              <template #default="{ row }">
                <el-button link type="primary" v-hasPermi="['marketing:unsubscribe:update']" @click="resub(row.channel)">恢复订阅</el-button>
              </template>
            </el-table-column>
          </el-table>
        </template>
      </el-tab-pane>

      <!-- ==================== 模拟通道 ==================== -->
      <el-tab-pane label="模拟通道发件箱" name="mock">
        <div class="flex items-center mb-12px">
          <span class="text-12px text-gray-500">开发 / 测试环境的模拟短信、企业微信、小程序消息（当前品牌最近 200 条）；生产接真实通道后为空</span>
          <el-button class="ml-auto" @click="loadMock">刷新</el-button>
        </div>
        <el-table :data="mock" data-testid="mock-table">
          <el-table-column label="时间" width="170"><template #default="{ row }">{{ fmtInstant(row.at) }}</template></el-table-column>
          <el-table-column label="通道" width="110"><template #default="{ row }">{{ CHANNELS[row.channel] || row.channel }}</template></el-table-column>
          <el-table-column label="收件人" prop="recipientMasked" width="140" />
          <el-table-column label="内容" prop="content" min-width="260" />
          <el-table-column label="消息号" prop="msgId" width="160" />
        </el-table>
      </el-tab-pane>
    </el-tabs>
  </ContentWrap>
</template>

<script lang="ts" setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import * as MktApi from '@/api/moozu/marketing'
import { CHANNELS, TOUCH_STATUS } from '@/api/moozu/marketing'
import type { CampaignVO, TouchVO } from '@/api/moozu/marketing'
import { fmtMoney, fmtTime, runSafe, sameId } from '@/views/moozu/adminHelpers'
import MemberPicker from '@/views/member/components/MemberPicker.vue'

defineOptions({ name: 'MarketingTouch' })

const route = useRoute()
const tab = ref('touch')
const by = ref<'campaign' | 'member'>('campaign')
const campaignId = ref<string | undefined>(route.query.campaignId ? String(route.query.campaignId) : undefined)
const memberId = ref<string>()
const statusFilter = ref<string>()
const loading = ref(false)
const list = ref<TouchVO[]>([])
const campaigns = ref<CampaignVO[]>([])
const unsubs = ref<any[]>([])
const mock = ref<any[]>([])
const shown = computed(() => list.value.filter((t) => !statusFilter.value || t.status === statusFilter.value))
const campaignName = (id: any) => (id ? campaigns.value.find((c) => sameId(c.id, id))?.name || id : '-')
/** Instant 可能序列化为秒（带小数）或 ISO 字符串 */
const fmtInstant = (v: any) => {
  if (typeof v === 'number') return fmtTime(v < 1e12 ? Math.round(v * 1000) : v)
  return fmtTime(v ? Date.parse(v) : undefined)
}

const load = async () => {
  const params = by.value === 'campaign' ? { campaignId: campaignId.value } : { memberId: memberId.value }
  if (!params.campaignId && !params.memberId) {
    list.value = []
    return
  }
  loading.value = true
  try {
    list.value = await MktApi.getTouchList(params)
    if (by.value === 'member' && memberId.value) unsubs.value = await MktApi.getUnsubscribeList(memberId.value)
  } catch {
    list.value = []
  } finally {
    loading.value = false
  }
}
watch([by, campaignId, memberId], load)

const loadMock = async () => {
  mock.value = (await runSafe(() => MktApi.getMockMessages())) || []
}
watch(tab, (t) => t === 'mock' && loadMock())

const unsub = async (channel: string) => {
  const r = await runSafe(() => MktApi.unsubscribe({ memberId: memberId.value!, channel, reason: '后台操作' }), '已退订')
  if (r !== undefined) await load()
}
const resub = async (channel: string) => {
  const r = await runSafe(() => MktApi.resubscribe({ memberId: memberId.value!, channel }), '已恢复订阅')
  if (r !== undefined) await load()
}

onMounted(async () => {
  try {
    campaigns.value = await MktApi.getCampaignList()
  } catch {
    campaigns.value = []
  }
  if (!campaignId.value && campaigns.value.length) campaignId.value = String(campaigns.value[0].id)
  else await load()
})
</script>
