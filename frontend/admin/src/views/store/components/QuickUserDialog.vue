<template>
  <!-- 快速新建后台账号（员工 / 技师登录用），角色到「系统管理 → 用户」里分配 -->
  <el-dialog :model-value="modelValue" title="新建后台账号" width="440px" append-to-body @update:model-value="close">
    <el-form :model="form" label-width="80px">
      <el-form-item label="登录名" required>
        <el-input v-model="form.username" placeholder="4–30 位字母数字" data-testid="quick-user-username" />
      </el-form-item>
      <el-form-item label="姓名" required>
        <el-input v-model="form.nickname" data-testid="quick-user-nickname" />
      </el-form-item>
      <el-form-item label="手机号"><el-input v-model="form.mobile" /></el-form-item>
      <el-form-item label="初始密码" required>
        <el-input v-model="form.password" type="password" show-password data-testid="quick-user-password" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="close">取消</el-button>
      <el-button type="primary" :loading="saving" data-testid="quick-user-save" @click="save">创建</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { reactive, ref } from 'vue'
import * as UserApi from '@/api/system/user'
import { FormError, runSafe } from '@/views/moozu/adminHelpers'

defineOptions({ name: 'QuickUserDialog' })

const props = defineProps<{ modelValue: boolean; defaultNickname?: string }>()
const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'created', user: { id: string; nickname: string }): void
}>()

const saving = ref(false)
const form = reactive({ username: '', nickname: '', mobile: '', password: '' })
const close = () => emit('update:modelValue', false)

const save = async () => {
  saving.value = true
  const id = await runSafe(async () => {
    if (!/^[a-zA-Z0-9]{4,30}$/.test(form.username)) throw new FormError('登录名 4–30 位字母数字')
    if (!form.nickname.trim()) throw new FormError('请填写姓名')
    if (form.password.length < 4) throw new FormError('密码至少 4 位')
    return UserApi.createUser({
      username: form.username,
      nickname: form.nickname.trim(),
      mobile: form.mobile || undefined,
      password: form.password
    } as any)
  }, '账号已创建')
  saving.value = false
  if (id === undefined) return
  emit('created', { id: String(id), nickname: form.nickname.trim() })
  form.username = ''
  form.nickname = props.defaultNickname || ''
  form.mobile = ''
  form.password = ''
  close()
}
</script>
