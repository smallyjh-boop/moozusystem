<template>
  <ContentWrap>
    <el-tabs v-model="tab">
      <!-- ==================== 会员列表 ==================== -->
      <el-tab-pane label="会员档案" name="list">
        <el-form :inline="true" :model="query" class="-mb-15px" @submit.prevent>
          <el-form-item label="手机号">
            <el-input v-model="query.mobile" clearable placeholder="完整手机号（精确）" style="width: 170px" data-testid="member-q-mobile" />
          </el-form-item>
          <el-form-item label="昵称">
            <el-input
              v-model="query.nickname"
              clearable
              maxlength="64"
              placeholder="包含即可（模糊）"
              style="width: 150px"
              data-testid="member-q-nickname"
              @keyup.enter="search"
            />
          </el-form-item>
          <el-form-item label="标签">
            <el-select v-model="query.tag" clearable filterable placeholder="全部" style="width: 130px">
              <el-option v-for="(n, t) in tagCounts" :key="t" :label="`${t}（${n}）`" :value="t" />
            </el-select>
          </el-form-item>
          <el-form-item label="等级">
            <el-select v-model="query.levelCode" clearable placeholder="全部" style="width: 130px">
              <el-option v-for="l in levels" :key="l.levelCode" :label="l.name" :value="l.levelCode" />
            </el-select>
          </el-form-item>
          <el-form-item label="状态">
            <el-select v-model="query.status" clearable placeholder="全部" style="width: 100px">
              <el-option label="正常" :value="0" />
              <el-option label="停用" :value="1" />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button type="primary" data-testid="member-search" @click="search">查询</el-button>
            <el-button @click="resetQuery">重置</el-button>
            <el-button type="success" v-hasPermi="['member:member:create']" data-testid="member-open-btn" @click="openCard">
              开卡
            </el-button>
          </el-form-item>
        </el-form>
        <el-table v-loading="loading" :data="list" class="mt-12px" data-testid="member-table">
          <el-table-column label="会员" min-width="140">
            <template #default="{ row }">
              <div>{{ row.nickname || '未命名' }}</div>
              <div class="text-12px text-gray-500">+{{ row.countryCallingCode }} {{ row.mobileMasked }}</div>
            </template>
          </el-table-column>
          <el-table-column label="等级" width="100">
            <template #default="{ row }">{{ row.levelName || '普通会员' }}</template>
          </el-table-column>
          <el-table-column label="标签" min-width="160">
            <template #default="{ row }">
              <el-tag v-for="t in row.tags" :key="t" size="small" class="mr-4px">{{ t }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="到店" prop="visitCount" width="70" />
          <el-table-column label="累计消费" width="110">
            <template #default="{ row }">{{ fmtMoney(row.totalSpend, row.spendCurrency || 'CNY') }}</template>
          </el-table-column>
          <el-table-column label="最近到店" width="110">
            <template #default="{ row }">{{ fmtDate(row.lastVisitDate) }}</template>
          </el-table-column>
          <el-table-column label="来源" width="100">
            <template #default="{ row }">{{ MEMBER_SOURCES[row.source] || row.source }}</template>
          </el-table-column>
          <el-table-column label="状态" width="70">
            <template #default="{ row }">
              <el-tag size="small" :type="row.status === 0 ? 'success' : 'info'">{{ row.status === 0 ? '正常' : '停用' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="80">
            <template #default="{ row }">
              <el-button link type="primary" :data-testid="'member-detail-' + row.id" @click="openDetail(row.id)">详情</el-button>
            </template>
          </el-table-column>
        </el-table>
        <Pagination v-model:page="query.pageNo" v-model:limit="query.pageSize" :total="total" @pagination="load" />
      </el-tab-pane>

      <!-- ==================== 标签 ==================== -->
      <el-tab-pane label="标签" name="tag">
        <div class="text-12px text-gray-500 mb-12px">
          标签是会员上的自由文本，打在会员详情里；这里看品牌内已用标签与人数，可批量给会员打 / 去标签
        </div>
        <el-table :data="tagRows" data-testid="tag-table">
          <el-table-column label="标签" prop="tag" />
          <el-table-column label="人数" prop="count" width="100" />
          <el-table-column label="操作" width="160">
            <template #default="{ row }">
              <el-button link type="primary" @click="filterByTag(row.tag)">看会员</el-button>
            </template>
          </el-table-column>
        </el-table>
        <div class="flex items-center gap-8px mt-16px" v-hasPermi="['member:member:update']">
          <span>给会员</span>
          <MemberPicker v-model="tagMemberId" />
          <el-input v-model="tagName" placeholder="标签" style="width: 140px" />
          <el-button type="primary" :disabled="!tagMemberId || !tagName" @click="changeTag(true)">打标签</el-button>
          <el-button :disabled="!tagMemberId || !tagName" @click="changeTag(false)">去标签</el-button>
        </div>
      </el-tab-pane>
    </el-tabs>
  </ContentWrap>

  <!-- 开卡 -->
  <el-dialog v-model="openVisible" title="前台开卡" width="460px">
    <el-alert v-if="!storeId" type="warning" :closable="false" title="开卡需要先在顶栏选择门店（记为开卡门店）" class="mb-12px" />
    <el-form :model="openForm" label-width="80px">
      <el-form-item label="手机号" required>
        <el-input v-model="openForm.countryCallingCode" style="width: 70px" />
        <el-input v-model="openForm.mobile" class="ml-8px" style="width: 200px" data-testid="open-mobile" />
      </el-form-item>
      <el-form-item label="昵称"><el-input v-model="openForm.nickname" data-testid="open-nickname" /></el-form-item>
      <el-form-item label="性别">
        <el-radio-group v-model="openForm.gender">
          <el-radio :value="0">未知</el-radio>
          <el-radio :value="1">男</el-radio>
          <el-radio :value="2">女</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="生日"><el-input v-model="openForm.birthday" placeholder="MM-DD，如 08-15" style="width: 120px" /></el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="openVisible = false">取消</el-button>
      <el-button type="primary" :disabled="!storeId" :loading="saving" data-testid="open-confirm" @click="doOpen">开卡</el-button>
    </template>
  </el-dialog>

  <!-- 详情 -->
  <el-drawer v-model="detailVisible" title="会员详情" size="620px">
    <template v-if="detail">
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item label="手机号">
          <span data-testid="detail-mobile">+{{ plainMobile ? plainMobile.countryCallingCode + ' ' + plainMobile.mobile : detail.countryCallingCode + ' ' + detail.mobileMasked }}</span>
          <el-button v-if="!plainMobile" link type="warning" v-hasPermi="['member:mobile:view']" data-testid="view-mobile" @click="viewMobile">
            查看明文
          </el-button>
        </el-descriptions-item>
        <el-descriptions-item label="来源">{{ MEMBER_SOURCES[detail.source || ''] || detail.source }}</el-descriptions-item>
        <el-descriptions-item label="到店次数">{{ detail.visitCount }}</el-descriptions-item>
        <el-descriptions-item label="累计消费">{{ fmtMoney(detail.totalSpend, detail.spendCurrency || 'CNY') }}</el-descriptions-item>
        <el-descriptions-item label="开卡门店">{{ storeName(detail.homeStoreId) }}</el-descriptions-item>
        <el-descriptions-item label="常去门店">{{ storeName(detail.favoriteStoreId) }}</el-descriptions-item>
        <el-descriptions-item label="最近到店">{{ fmtDate(detail.lastVisitDate) }}</el-descriptions-item>
        <el-descriptions-item label="建档时间">{{ fmtTime(detail.createTime) }}</el-descriptions-item>
      </el-descriptions>

      <div class="font-bold mt-16px mb-8px">资料</div>
      <el-form :model="edit" label-width="70px" size="small">
        <el-form-item label="昵称"><el-input v-model="edit.nickname" style="width: 200px" /></el-form-item>
        <el-form-item label="性别">
          <el-radio-group v-model="edit.gender">
            <el-radio :value="0">未知</el-radio>
            <el-radio :value="1">男</el-radio>
            <el-radio :value="2">女</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="生日"><el-input v-model="edit.birthday" placeholder="MM-DD" style="width: 100px" /></el-form-item>
        <el-form-item label="等级">
          <el-select v-model="edit.levelCode" clearable placeholder="普通会员" style="width: 160px">
            <el-option v-for="l in levels" :key="l.levelCode" :label="l.name" :value="l.levelCode" />
          </el-select>
          <span class="ml-8px text-12px text-gray-500">手工调整；消费达到门槛会自动升级</span>
        </el-form-item>
        <el-form-item label="状态">
          <el-radio-group v-model="edit.status">
            <el-radio :value="0">正常</el-radio>
            <el-radio :value="1">停用</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" v-hasPermi="['member:member:update']" :loading="saving" @click="saveEdit">保存资料</el-button>
        </el-form-item>
      </el-form>

      <div class="font-bold mt-8px mb-8px">标签</div>
      <div class="flex flex-wrap items-center gap-6px">
        <el-tag v-for="t in detail.tags" :key="t" closable @close="detailTag(t, false)">{{ t }}</el-tag>
        <el-input v-model="newTag" size="small" placeholder="新标签" style="width: 120px" data-testid="detail-tag-input" @keyup.enter="detailTag(newTag, true)" />
        <el-button size="small" :disabled="!newTag" data-testid="detail-tag-add" @click="detailTag(newTag, true)">添加</el-button>
      </div>

      <div class="font-bold mt-16px mb-8px">分店统计</div>
      <el-table :data="detail.storeStats || []" size="small">
        <el-table-column label="门店"><template #default="{ row }">{{ storeName(row.storeId) }}</template></el-table-column>
        <el-table-column label="到店" prop="visitCount" width="70" />
        <el-table-column label="消费" width="110"><template #default="{ row }">{{ fmtMoney(row.totalSpend, row.currency) }}</template></el-table-column>
        <el-table-column label="最近" width="110"><template #default="{ row }">{{ fmtDate(row.lastVisitDate) }}</template></el-table-column>
      </el-table>

      <div class="font-bold mt-16px mb-8px">权益</div>
      <div class="text-13px">
        次卡 {{ cards.length }} 张（有效 {{ cards.filter((c) => c.card.status === 'ACTIVE').length }}）·
        积分 {{ points ? points.available : '-' }}
        <el-button link type="primary" @click="go('/moozu-member/card', detail.id)">次卡</el-button>
        <el-button link type="primary" @click="go('/moozu-member/points', detail.id)">积分</el-button>
      </div>
    </template>
  </el-drawer>
</template>

<script lang="ts" setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as MemberApi from '@/api/moozu/member'
import { MEMBER_SOURCES } from '@/api/moozu/member'
import type { CardDetailVO, LevelVO, MemberVO, PointsSummaryVO } from '@/api/moozu/member'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { FormError, fmtDate, fmtMoney, fmtTime, runSafe, sameId } from '@/views/moozu/adminHelpers'
import MemberPicker from '../components/MemberPicker.vue'

defineOptions({ name: 'MemberProfile' })

const route = useRoute()
const router = useRouter()
const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const storeName = (id: any) => (id ? moozuStore.stores.find((s) => sameId(s.id, id))?.name || id : '-')
const tab = ref('list')
const loading = ref(false)
const saving = ref(false)
const list = ref<MemberVO[]>([])
const total = ref(0)
const levels = ref<LevelVO[]>([])
const tagCounts = ref<Record<string, number>>({})
const tagRows = computed(() =>
  Object.entries(tagCounts.value)
    .map(([tag, count]) => ({ tag, count }))
    .sort((a, b) => b.count - a.count)
)
const query = reactive<MemberApi.MemberPageReq>({ pageNo: 1, pageSize: 20 })

const load = async () => {
  loading.value = true
  try {
    const page = await MemberApi.getMemberPage({
      ...query,
      mobile: query.mobile || undefined,
      nickname: query.nickname?.trim() || undefined,
      tag: query.tag || undefined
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
const resetQuery = () => {
  Object.assign(query, { pageNo: 1, mobile: undefined, nickname: undefined, tag: undefined, levelCode: undefined, status: undefined })
  load()
}
const loadMeta = async () => {
  try {
    const [l, t] = await Promise.all([MemberApi.getLevelList(), MemberApi.getTagCounts()])
    levels.value = l
    tagCounts.value = t
  } catch {
    // 无权限时不影响列表
  }
}

// ==================== 开卡 ====================
const openVisible = ref(false)
const openForm = reactive({ countryCallingCode: '86', mobile: '', nickname: '', gender: 0, birthday: '' })
const openCard = () => {
  Object.assign(openForm, { countryCallingCode: '86', mobile: '', nickname: '', gender: 0, birthday: '' })
  openVisible.value = true
}
const doOpen = async () => {
  saving.value = true
  const r = await runSafe(async () => {
    if (!/^\d{5,20}$/.test(openForm.mobile)) throw new FormError('请填写正确的手机号')
    if (openForm.birthday && !/^\d{2}-\d{2}$/.test(openForm.birthday)) throw new FormError('生日格式 MM-DD')
    return MemberApi.openMember({ ...openForm, birthday: openForm.birthday || undefined, nickname: openForm.nickname || undefined })
  })
  saving.value = false
  if (!r) return
  ElMessage.success(r.created ? '开卡成功' : '本品牌已有该会员，已打开已有档案')
  openVisible.value = false
  await Promise.all([load(), loadMeta()])
  await openDetail(r.member.id)
}

// ==================== 详情 ====================
const detailVisible = ref(false)
const detail = ref<MemberVO>()
const plainMobile = ref<{ countryCallingCode: string; mobile: string }>()
const edit = reactive<{ nickname?: string; gender?: number; birthday?: string; levelCode?: string; status?: number }>({})
const newTag = ref('')
const cards = ref<CardDetailVO[]>([])
const points = ref<PointsSummaryVO>()

const openDetail = async (id: any) => {
  const d = await runSafe(() => MemberApi.getMember(String(id)))
  if (!d) return
  detail.value = d
  plainMobile.value = undefined
  Object.assign(edit, { nickname: d.nickname, gender: d.gender ?? 0, birthday: d.birthday || '', levelCode: d.levelCode || '', status: d.status })
  detailVisible.value = true
  cards.value = (await runSafe(() => MemberApi.getMemberCards(String(id)))) || []
  points.value = await runSafe(() => MemberApi.getPointsSummary(String(id)))
}

const viewMobile = async () => {
  const r = await runSafe(async () => {
    const { value } = await ElMessageBox.prompt('查看手机号明文会写入审计，请填写原因', '查看明文', {
      inputPlaceholder: '如：顾客来电核实身份',
      inputValidator: (v: string) => (!!v && v.trim().length > 0) || '必须填写原因'
    })
    return MemberApi.viewMemberMobile({ id: detail.value!.id, reason: value.trim() })
  })
  if (r) plainMobile.value = r
}

const saveEdit = async () => {
  saving.value = true
  const r = await runSafe(async () => {
    if (edit.birthday && !/^\d{2}-\d{2}$/.test(edit.birthday)) throw new FormError('生日格式 MM-DD')
    return MemberApi.updateMember({ id: detail.value!.id, ...edit })
  }, '已保存')
  saving.value = false
  if (r) {
    detail.value = { ...detail.value!, ...r }
    await load()
  }
}

const detailTag = async (tag: string, add: boolean) => {
  const t = (tag || '').trim()
  if (!t || !detail.value) return
  const tags = await runSafe(() =>
    MemberApi.updateMemberTags({ memberId: detail.value!.id, add: add ? [t] : undefined, remove: add ? undefined : [t] })
  )
  if (!tags) return
  detail.value.tags = tags
  newTag.value = ''
  await Promise.all([load(), loadMeta()])
}

// ==================== 标签页 ====================
const tagMemberId = ref<string>()
const tagName = ref('')
const changeTag = async (add: boolean) => {
  const t = tagName.value.trim()
  const r = await runSafe(
    () => MemberApi.updateMemberTags({ memberId: tagMemberId.value!, add: add ? [t] : undefined, remove: add ? undefined : [t] }),
    add ? '已打标签' : '已去标签'
  )
  if (r) await loadMeta()
}
const filterByTag = (tag: string) => {
  query.tag = tag
  tab.value = 'list'
  search()
}

const go = (path: string, memberId: string) => {
  detailVisible.value = false
  router.push({ path, query: { memberId } })
}

onMounted(async () => {
  await Promise.all([load(), loadMeta()])
  if (route.query.memberId) await openDetail(route.query.memberId)
})
</script>
