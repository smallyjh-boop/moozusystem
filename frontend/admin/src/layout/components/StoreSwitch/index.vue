<template>
  <div v-if="moozuStore.stores.length > 0" class="moozu-store-switch flex items-center px-8px">
    <Icon icon="ep:shop" class="mr-4px" color="var(--top-header-text-color)" />
    <el-select
      :model-value="moozuStore.currentStoreId"
      size="small"
      style="width: 180px"
      placeholder="选择门店"
      data-testid="store-switch"
      @change="onChange"
    >
      <el-option v-for="s in moozuStore.stores" :key="s.id" :label="s.name" :value="String(s.id)" />
    </el-select>
  </div>
</template>

<script lang="ts" setup>
import { onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { getAccessToken } from '@/utils/auth'

defineOptions({ name: 'StoreSwitch' })

const moozuStore = useMoozuStore()
const router = useRouter()

onMounted(async () => {
  if (!getAccessToken()) return
  try {
    await moozuStore.load()
  } catch {
    // 没有门店模块权限或接口不可用时不显示切换器
  }
})

/** 切换门店：保存后刷新当前页面，所有门店级数据按新门店重新加载 */
const onChange = (storeId: string) => {
  moozuStore.select(storeId)
  const current = router.currentRoute.value.fullPath
  router.replace('/redirect' + current)
}
</script>
