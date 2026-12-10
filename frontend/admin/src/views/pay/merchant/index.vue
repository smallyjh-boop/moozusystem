<template>
  <ContentWrap>
    <div class="flex items-center justify-between mb-12px">
      <el-text type="info">
        子商户按"门店专属优先、其次品牌默认"选用；密钥加密保存，界面只显示末 4
        位，留空表示不改（更换子商户号必须重新填密钥）。
      </el-text>
      <el-button type="primary" data-testid="merchant-add" @click="openEdit()">新增配置</el-button>
    </div>
    <el-table :data="list" size="small" data-testid="merchant-table">
      <el-table-column label="通道" width="90">
        <template #default="{ row }">{{ CHANNEL_LABELS[row.channel] || row.channel }}</template>
      </el-table-column>
      <el-table-column label="范围" min-width="140">
        <template #default="{ row }">{{ scopeName(row.scopeStoreId) }}</template>
      </el-table-column>
      <el-table-column label="子商户号" prop="subMchId" min-width="140" />
      <el-table-column label="子应用" prop="subAppId" width="120" />
      <el-table-column label="密钥" width="110">
        <template #default="{ row }">{{ row.hasSecret ? row.secretHint : '未配置' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <el-tag size="small" :type="row.status === 0 ? 'success' : 'info'">{{
            row.status === 0 ? '启用' : '停用'
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="备注" prop="remark" min-width="120" />
      <el-table-column label="操作" width="80">
        <template #default="{ row }">
          <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <el-dialog v-model="form.visible" title="子商户配置" width="480px">
    <el-form label-width="90px" @submit.prevent>
      <el-form-item label="通道">
        <el-select v-model="form.channel" :disabled="form.editing" data-testid="merchant-channel">
          <el-option v-for="(v, k) in CHANNEL_LABELS" :key="k" :value="k" :label="v" />
        </el-select>
      </el-form-item>
      <el-form-item label="范围">
        <el-select v-model="form.scopeStoreId" :disabled="form.editing">
          <el-option value="0" label="品牌默认（所有门店）" />
          <el-option
            v-for="s in moozuStore.stores"
            :key="s.id"
            :value="String(s.id)"
            :label="'门店专属：' + s.name"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="子商户号" required>
        <el-input v-model="form.subMchId" data-testid="merchant-submch" />
      </el-form-item>
      <el-form-item label="子应用">
        <el-input v-model="form.subAppId" />
      </el-form-item>
      <el-form-item label="密钥">
        <el-input
          v-model="form.secret"
          type="password"
          show-password
          :placeholder="form.secretHint ? `已配置 ${form.secretHint}，留空不改` : '通道密钥'"
          data-testid="merchant-secret"
        />
      </el-form-item>
      <el-form-item label="状态">
        <el-radio-group v-model="form.status">
          <el-radio :value="0">启用</el-radio>
          <el-radio :value="1">停用</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="备注">
        <el-input v-model="form.remark" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="form.visible = false">取消</el-button>
      <el-button type="primary" data-testid="merchant-save" @click="doSave">保存</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import * as PayApi from '@/api/moozu/pay'
import type { MerchantVO } from '@/api/moozu/pay'
import { CHANNEL_LABELS } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'MoozuPayMerchant' })

const list = ref<MerchantVO[]>([])
const form = reactive({
  visible: false,
  editing: false,
  channel: 'WECHAT',
  scopeStoreId: '0',
  subMchId: '',
  subAppId: '',
  secret: '',
  secretHint: '',
  status: 0,
  remark: ''
})

const load = async () => {
  list.value = await PayApi.listMerchants()
}
const { moozuStore } = useStorePage(load)

const scopeName = (id: string | number) =>
  String(id) === '0'
    ? '品牌默认'
    : '门店：' + (moozuStore.stores.find((s) => String(s.id) === String(id))?.name || id)

const openEdit = (row?: MerchantVO) => {
  Object.assign(form, {
    visible: true,
    editing: !!row,
    channel: row?.channel || 'WECHAT',
    scopeStoreId: row ? String(row.scopeStoreId) : '0',
    subMchId: row?.subMchId || '',
    subAppId: row?.subAppId || '',
    secret: '',
    secretHint: row?.hasSecret ? row.secretHint : '',
    status: row?.status ?? 0,
    remark: row?.remark || ''
  })
}

const doSave = async () => {
  if (!form.subMchId.trim()) {
    ElMessage.error('请填写子商户号')
    return
  }
  await PayApi.saveMerchant({
    channel: form.channel,
    scopeStoreId: form.scopeStoreId,
    subMchId: form.subMchId.trim(),
    subAppId: form.subAppId.trim() || undefined,
    secret: form.secret || undefined,
    status: form.status,
    remark: form.remark || undefined
  })
  ElMessage.success('已保存')
  form.visible = false
  await load()
}
</script>
