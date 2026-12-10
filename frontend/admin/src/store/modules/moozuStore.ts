import { defineStore } from 'pinia'
import { store } from '../index'
import { getMyStoreList, StoreVO } from '@/api/moozu'
import { getStoreId, removeStoreId, setStoreId } from '@/utils/auth'

/**
 * 当前门店（moozu）：登录后调 /store/store/my-list 取可访问门店，顶栏切换；
 * 选中的门店编号存本地，axios 拦截器据此给门店级请求带 store-id 请求头。
 */
export const useMoozuStore = defineStore('moozu-store', {
  state: () => ({
    stores: [] as StoreVO[],
    currentStoreId: getStoreId() as string | undefined,
    loaded: false
  }),
  getters: {
    currentStore(state): StoreVO | undefined {
      return state.stores.find((s) => String(s.id) === String(state.currentStoreId))
    }
  },
  actions: {
    async load(force = false) {
      if (this.loaded && !force) return this.stores
      this.stores = (await getMyStoreList()) || []
      this.loaded = true
      // 当前门店不在可访问列表里（换了账号、被移出门店）：改选第一家
      if (!this.stores.some((s) => String(s.id) === String(this.currentStoreId))) {
        if (this.stores.length > 0) {
          this.select(String(this.stores[0].id))
        } else {
          this.currentStoreId = undefined
          removeStoreId()
        }
      }
      return this.stores
    },
    select(storeId: string) {
      this.currentStoreId = String(storeId)
      setStoreId(String(storeId))
    },
    clear() {
      this.stores = []
      this.loaded = false
      this.currentStoreId = undefined
      removeStoreId()
    }
  }
})

export const useMoozuStoreWithOut = () => useMoozuStore(store)
