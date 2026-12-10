<template>
  <ContentWrap>
    <el-form inline @submit.prevent>
      <el-form-item label="操作">
        <el-select
          v-model="action"
          clearable
          placeholder="全部"
          style="width: 160px"
          @change="load"
        >
          <el-option v-for="(v, k) in ACTIONS" :key="k" :value="k" :label="v" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button @click="load">刷新</el-button>
      </el-form-item>
    </el-form>
    <el-table :data="list" size="small" data-testid="pay-audit-table">
      <el-table-column label="时间" width="160">
        <template #default="{ row }">{{ fmtTime(row.createdAtUtc) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="120">
        <template #default="{ row }">{{ ACTIONS[row.action] || row.action }}</template>
      </el-table-column>
      <el-table-column label="对象" width="200">
        <template #default="{ row }">{{ row.refType }} {{ row.refId }}</template>
      </el-table-column>
      <el-table-column label="金额" width="110">
        <template #default="{ row }">{{ fmtMoney(row.amount) }}</template>
      </el-table-column>
      <el-table-column label="原因" prop="reason" min-width="160" show-overflow-tooltip />
      <el-table-column label="操作人" prop="operatorUserId" width="100" />
      <el-table-column label="变更" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">{{ row.afterJson }}</template>
      </el-table-column>
    </el-table>
  </ContentWrap>
</template>

<script lang="ts" setup>
import { ref } from 'vue'
import * as PayApi from '@/api/moozu/pay'
import { fmtMoney } from '@/views/moozu/common'
import { fmtTime } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'MoozuPayAudit' })

const ACTIONS: Record<string, string> = {
  REFUND: '退款',
  GROUPON_REVOKE: '撤销团购',
  CASH_DIFF: '交班现金差额',
  CASH_ADJUST: '店长修正现金',
  MERCHANT_UPDATE: '子商户配置',
  AUTO_REFUND: '自动退款'
}

const action = ref('')
const list = ref<any[]>([])
const load = async () => {
  list.value = await PayApi.listPayAudits(action.value)
}
useStorePage(load)
</script>
