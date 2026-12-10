import request from '@/config/axios'

// 规则确认单接口（后端 RuleSheetController /store/rule-sheet/*；改值用配置接口 /store/config/*）。
// 带 store-id 请求头（axios 拦截器按当前门店自动带）时返回该门店的覆盖值和生效值；品牌层操作用 headers.isStore = false 不带门店。

export type Level = 'BRAND' | 'STORE'
export type Source = 'PLATFORM' | 'BRAND' | 'STORE'

export interface RuleVO {
  key: string
  name: string
  category: string
  decisionRef: string
  description: string
  type: 'INT' | 'BOOL' | 'ENUM' | 'STRING'
  enumValues: string[]
  optionLabels: Record<string, string>
  min?: number
  max?: number
  overridableAt: Level[]
  defaultValue: string
  brandValue?: string | null
  storeValue?: string | null
  brandEffectiveValue: string
  brandEffectiveSource: Source
  effectiveValue: string
  effectiveDisplay: string
  source: Source
}

export interface CategoryVO {
  name: string
  rules: RuleVO[]
}

export interface ConfirmItemVO {
  id: string
  sort: number
  category: string
  configKey: string
  ruleName: string
  decisionRef?: string
  valueType: string
  description?: string
  defaultValue?: string
  brandValue?: string
  storeValue?: string
  effectiveValue?: string
  effectiveDisplay?: string
  source: Source
}

export interface ConfirmVO {
  id: string
  confirmLevel: Level
  scopeStoreId?: string
  scopeStoreName?: string
  confirmerUserId?: string
  confirmerName?: string
  confirmedAtUtc: number
  ruleCount: number
  customizedCount: number
  sheetDigest: string
  remark?: string
  items?: ConfirmItemVO[]
}

export interface SheetVO {
  storeId?: string
  storeName?: string
  categories: CategoryVO[]
  ruleCount: number
  brandDigest: string
  storeDigest?: string
  lastBrandConfirm?: ConfirmVO
  lastStoreConfirm?: ConfirmVO
  brandChangedSinceConfirm: boolean
  storeChangedSinceConfirm: boolean
}

const brandOnly = { isStore: false }

/** 当前整张确认单；withStore=false 时只看品牌层 */
export const getSheet = (withStore: boolean): Promise<SheetVO> =>
  request.get({ url: '/store/rule-sheet/get', headers: withStore ? {} : brandOnly })

/** 设置品牌层（不带门店）或门店层（带当前门店）的值 */
export const setRule = (key: string, level: Level, value: string) =>
  request.post({
    url: '/store/config/set',
    data: { key, level, value },
    headers: level === 'BRAND' ? brandOnly : {}
  })

/** 删除品牌层或门店层的覆盖，回落到上一层 */
export const clearRule = (key: string, level: Level) =>
  request.delete({
    url: '/store/config/delete',
    params: { key, level },
    headers: level === 'BRAND' ? brandOnly : {}
  })

export const confirmSheet = (
  level: Level,
  digest: string | undefined,
  remark?: string
): Promise<ConfirmVO> =>
  request.post({
    url: '/store/rule-sheet/confirm',
    data: { level, digest, remark },
    headers: level === 'BRAND' ? brandOnly : {}
  })

export const listConfirms = (withStore: boolean): Promise<ConfirmVO[]> =>
  request.get({ url: '/store/rule-sheet/confirm/list', headers: withStore ? {} : brandOnly })

export const getConfirm = (id: string, withStore: boolean): Promise<ConfirmVO> =>
  request.get({
    url: '/store/rule-sheet/confirm/get',
    params: { id },
    headers: withStore ? {} : brandOnly
  })

/** 可打印 HTML：confirmId 导出确认记录，否则导出当前整张单 */
export const exportHtml = async (opts: {
  confirmId?: string
  level?: Level
  withStore: boolean
}): Promise<string> => {
  const blob: Blob = await request.download({
    url: '/store/rule-sheet/export',
    params: { confirmId: opts.confirmId, level: opts.level },
    headers: opts.withStore ? {} : brandOnly
  })
  return await blob.text()
}
