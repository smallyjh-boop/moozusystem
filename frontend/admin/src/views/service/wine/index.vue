<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <el-tabs v-else v-model="tab">
      <el-tab-pane label="存酒查询" name="search">
        <el-form inline @submit.prevent>
          <el-form-item label="手机号">
            <el-input v-model="q.mobile" clearable style="width: 160px" />
          </el-form-item>
          <el-form-item label="会员编号">
            <el-input v-model="q.memberId" clearable style="width: 160px" />
          </el-form-item>
          <el-form-item label="状态">
            <el-select v-model="q.status" clearable placeholder="全部" style="width: 110px">
              <el-option
                v-for="s in ['STORED', 'TAKEN', 'EXPIRED', 'DISPOSED']"
                :key="s"
                :value="s"
                :label="statusLabel(s)"
              />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button type="primary" @click="search">查询</el-button>
            <el-button data-testid="wine-deposit-open" @click="openDeposit">存酒</el-button>
            <el-button @click="doProcessExpired">处理过期</el-button>
          </el-form-item>
        </el-form>
        <el-table :data="wines" size="small" data-testid="wine-table">
          <el-table-column label="存酒单号" prop="wine.depositNo" width="170" />
          <el-table-column label="顾客" width="130">
            <template #default="{ row }">{{
              row.mobileMasked || (row.wine.memberId ? '会员 ' + row.wine.memberId : '-')
            }}</template>
          </el-table-column>
          <el-table-column label="酒水" min-width="140">
            <template #default="{ row }">{{ row.wine.productName }}</template>
          </el-table-column>
          <el-table-column label="剩余 / 存入" width="110">
            <template #default="{ row }"
              >{{ row.wine.remaining }} / {{ row.wine.quantity }} {{ row.wine.unit }}</template
            >
          </el-table-column>
          <el-table-column label="到期" prop="wine.expireDate" width="110" />
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <el-tag size="small" :type="statusType(row.wine.status)">{{
                statusLabel(row.wine.status)
              }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="存入时间" width="160">
            <template #default="{ row }">{{ fmtTime(row.wine.depositedAtUtc) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="180">
            <template #default="{ row }">
              <template v-if="row.wine.status === 'STORED'">
                <el-button link type="primary" @click="doTake(row)">取酒</el-button>
                <el-button link @click="doExtend(row)">续存</el-button>
                <el-button link type="danger" @click="doDispose(row)">处置</el-button>
              </template>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
      <el-tab-pane label="存取台账" name="ledger">
        <el-date-picker
          v-model="date"
          type="date"
          value-format="YYYY-MM-DD"
          :clearable="false"
          style="width: 150px"
          @change="loadLedger"
        />
        <el-table :data="ledger" size="small" class="mt-8px" data-testid="wine-ledger">
          <el-table-column label="时间" width="160">
            <template #default="{ row }">{{ fmtTime(row.occurredAtUtc) }}</template>
          </el-table-column>
          <el-table-column label="动作" width="80">
            <template #default="{ row }">{{ ACTIONS[row.action] || row.action }}</template>
          </el-table-column>
          <el-table-column label="存酒编号" prop="wineId" width="170" />
          <el-table-column label="数量" prop="quantity" width="70" />
          <el-table-column label="剩余" prop="remainingAfter" width="70" />
          <el-table-column label="会话" prop="sessionId" width="170" />
          <el-table-column label="说明" prop="detail" min-width="140" />
        </el-table>
      </el-tab-pane>
    </el-tabs>
  </ContentWrap>

  <el-dialog v-model="dep.visible" title="存酒" width="440px">
    <el-form label-width="80px" @submit.prevent>
      <el-form-item label="手机号">
        <el-input
          v-model="dep.mobile"
          placeholder="顾客手机号（或填会员编号）"
          data-testid="wine-mobile"
        />
      </el-form-item>
      <el-form-item label="会员编号">
        <el-input v-model="dep.memberId" />
      </el-form-item>
      <el-form-item label="酒水">
        <el-input v-model="dep.productName" data-testid="wine-product" />
      </el-form-item>
      <el-form-item label="数量">
        <el-input-number v-model="dep.quantity" :min="1" />
        <el-input v-model="dep.unit" style="width: 80px" class="ml-8px" />
      </el-form-item>
      <el-form-item label="到期日">
        <el-date-picker
          v-model="dep.expireDate"
          type="date"
          value-format="YYYY-MM-DD"
          placeholder="默认按门店配置天数"
        />
      </el-form-item>
      <el-form-item label="备注">
        <el-input v-model="dep.remark" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dep.visible = false">取消</el-button>
      <el-button type="primary" data-testid="wine-deposit" @click="doDeposit">存入</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as SvcApi from '@/api/moozu/service'
import type { WineLogVO, WineVO } from '@/api/moozu/service'
import { IdempotentAction } from '@/views/moozu/common'
import { fmtTime, statusLabel, statusType, useStoreDay } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'SvcWine' })

const ACTIONS: Record<string, string> = {
  DEPOSIT: '存入',
  TAKE: '取酒',
  EXTEND: '续存',
  EXPIRE: '过期',
  DISPOSE: '处置'
}

const actions = new IdempotentAction()
const tab = ref('search')
const q = reactive({ mobile: '', memberId: '', status: 'STORED' })
const wines = ref<WineVO[]>([])
const date = useStoreDay()
const ledger = ref<WineLogVO[]>([])
const dep = reactive({
  visible: false,
  mobile: '',
  memberId: '',
  productName: '',
  quantity: 1,
  unit: '瓶',
  expireDate: '',
  remark: ''
})

const search = async () => {
  wines.value = await SvcApi.searchWine({
    mobile: q.mobile || undefined,
    memberId: q.memberId || undefined,
    status: q.status || undefined
  })
}
const loadLedger = async () => {
  ledger.value = await SvcApi.getWineLedger(date.value)
}
const { storeId } = useStorePage(() => Promise.all([search(), loadLedger()]))

const openDeposit = () =>
  Object.assign(dep, {
    visible: true,
    mobile: q.mobile,
    memberId: '',
    productName: '',
    quantity: 1,
    unit: '瓶',
    expireDate: '',
    remark: ''
  })

const doDeposit = async () => {
  if (!dep.productName.trim() || (!dep.mobile.trim() && !dep.memberId.trim())) {
    ElMessage.error('请填写酒水，以及手机号或会员编号')
    return
  }
  const body = {
    mobile: dep.mobile.trim() || undefined,
    countryCode: dep.mobile.trim() ? '86' : undefined,
    memberId: dep.memberId.trim() || undefined,
    productName: dep.productName.trim(),
    unit: dep.unit,
    quantity: dep.quantity,
    expireDate: dep.expireDate || undefined,
    remark: dep.remark || undefined
  }
  const w = await actions.run('deposit:' + JSON.stringify(body), (idempotencyKey) =>
    SvcApi.depositWine({ ...body, idempotencyKey })
  )
  dep.visible = false
  ElMessage.success('已存入 ' + w.wine.depositNo)
  await Promise.all([search(), loadLedger()])
}

const doTake = async (row: WineVO) => {
  const { value } = await ElMessageBox.prompt(
    `剩余 ${row.wine.remaining} ${row.wine.unit}，本次取出数量`,
    '取酒',
    {
      inputValue: '1',
      inputPattern: /^\d+$/,
      inputErrorMessage: '请输入整数'
    }
  )
  await actions.run(`take:${row.wine.id}:${value}`, (idempotencyKey) =>
    SvcApi.takeWine({ wineId: row.wine.id, quantity: Number(value), idempotencyKey })
  )
  ElMessage.success('已取酒')
  await Promise.all([search(), loadLedger()])
}

const doExtend = async (row: WineVO) => {
  const { value } = await ElMessageBox.prompt('新的到期日（yyyy-MM-dd）', '续存', {
    inputValue: row.wine.expireDate,
    inputPattern: /^\d{4}-\d{2}-\d{2}$/,
    inputErrorMessage: '格式 yyyy-MM-dd'
  })
  await SvcApi.extendWine({ wineId: row.wine.id, expireDate: value })
  ElMessage.success('已续存')
  await search()
}

const doDispose = async (row: WineVO) => {
  const { value } = await ElMessageBox.prompt('处置原因（必填）', '处置存酒', {
    inputValidator: (v) => !!v && v.trim().length > 0,
    inputErrorMessage: '请填写原因'
  })
  await SvcApi.disposeWine({ wineId: row.wine.id, reason: value.trim() })
  ElMessage.success('已处置')
  await Promise.all([search(), loadLedger()])
}

const doProcessExpired = async () => {
  const n = await SvcApi.processExpiredWine()
  ElMessage.success(`已处理过期 ${n} 条`)
  await search()
}
</script>
