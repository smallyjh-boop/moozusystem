<template>
  <ContentWrap>
    <div class="flex items-center gap-8px mb-12px">
      <span class="font-bold">手机号查看审计</span>
      <span class="text-12px text-gray-500">每次查看会员手机号明文都会记录（最近 200 条）</span>
      <MemberPicker v-model="memberId" class="ml-auto" />
      <el-button @click="load">查询</el-button>
    </div>
    <el-table v-loading="loading" :data="list" data-testid="pii-audit-table">
      <el-table-column label="时间" width="160"><template #default="{ row }">{{ fmtTime(row.createdAtUtc) }}</template></el-table-column>
      <el-table-column label="会员" prop="memberId" width="190" />
      <el-table-column label="动作" prop="action" width="120" />
      <el-table-column label="操作人" width="140"><template #default="{ row }">{{ userName(row.operatorUserId) }}</template></el-table-column>
      <el-table-column label="原因" prop="reason" min-width="200" />
      <el-table-column label="IP" prop="clientIp" width="140" />
    </el-table>
  </ContentWrap>
</template>

<script lang="ts" setup>
import { onMounted, ref, watch } from 'vue'
import * as MemberApi from '@/api/moozu/member'
import * as UserApi from '@/api/system/user'
import { fmtTime, sameId } from '@/views/moozu/adminHelpers'
import MemberPicker from '../components/MemberPicker.vue'

defineOptions({ name: 'MemberPiiAudit' })

const memberId = ref<string>()
const loading = ref(false)
const list = ref<any[]>([])
const users = ref<any[]>([])
const userName = (id: any) => users.value.find((u) => sameId(u.id, id))?.nickname || id

const load = async () => {
  loading.value = true
  try {
    list.value = await MemberApi.getMobileAuditList(memberId.value)
  } catch {
    list.value = []
  } finally {
    loading.value = false
  }
}
watch(memberId, load)

onMounted(async () => {
  try {
    users.value = await UserApi.getSimpleUserList()
  } catch {
    users.value = []
  }
  await load()
})
</script>
