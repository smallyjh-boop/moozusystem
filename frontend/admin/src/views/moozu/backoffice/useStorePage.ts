import { computed, onMounted, watch } from 'vue'
import { useMoozuStore } from '@/store/modules/moozuStore'

/**
 * 门店级页面：进入时先确保门店列表已加载（顶栏选店），有当前门店才调 load；切换门店后重新加载。
 */
export const useStorePage = (load: () => Promise<unknown> | unknown) => {
  const moozuStore = useMoozuStore()
  const storeId = computed(() => moozuStore.currentStoreId)
  const safeLoad = async () => {
    if (storeId.value) await load()
  }
  watch(storeId, safeLoad)
  onMounted(async () => {
    try {
      await moozuStore.load()
    } catch {
      /* 顶栏会提示 */
    }
    await safeLoad()
  })
  return { storeId, moozuStore, reload: safeLoad }
}
