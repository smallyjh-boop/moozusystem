/**
 * 微信能力封装（条件编译）：
 * - 微信小程序（MP-WEIXIN）：uni.login 取 code、getPhoneNumber 按钮的 code、uni.requestSubscribeMessage、uni.requestPayment；
 * - H5：没有这些能力。后端是模拟实现（/wx/config 的 wechatChannel = MOCK）时，用模拟 code 驱动同一套后端流程（开发 / 冒烟）；
 *   后端是真实微信时，H5 不提供登录 / 支付（顾客在小程序里用）。
 */
import { getCustomer, getMember, memberAuth, setMember } from './context'
import { request, type Id } from './request'

export interface WxConfig {
  appId: string
  wechatChannel: 'MOCK' | 'WECHAT'
  payGateway: 'MOCK' | 'WXPAY'
  templates: Record<string, string>
  h5EntryUrl?: string
}

let cachedConfig: { tenantId: string; config: WxConfig } | null = null

export async function wxConfig(tenantId: Id): Promise<WxConfig> {
  if (cachedConfig && cachedConfig.tenantId === String(tenantId)) return cachedConfig.config
  const config = await request<WxConfig>('/wx/config', { auth: { tenantId }, api: 'app' })
  cachedConfig = { tenantId: String(tenantId), config }
  return config
}

export function isMp(): boolean {
  let mp = false
  // #ifdef MP-WEIXIN
  mp = true
  // #endif
  return mp
}

/** 模拟环境下 H5 的"同一个人"标识（存本地，模拟 openid 稳定） */
function mockPerson(): string {
  let p = uni.getStorageSync('moozu.mockPerson') as string
  if (!p) {
    p = 'h5-' + Math.random().toString(36).slice(2, 12)
    uni.setStorageSync('moozu.mockPerson', p)
  }
  return p
}

function loginCode(): Promise<string> {
  return new Promise((resolve, reject) => {
    // #ifdef MP-WEIXIN
    uni.login({ provider: 'weixin', success: (r) => resolve(r.code), fail: (e) => reject(new Error(e.errMsg)) })
    // #endif
    // #ifndef MP-WEIXIN
    resolve('u:' + mockPerson())
    // #endif
  })
}

export interface LoginResult {
  memberToken?: string
  needPhone: boolean
  registered: boolean
  member?: MemberView | null
}

export interface MemberView {
  id: Id
  nickname?: string
  mobileMasked?: string
  levelCode?: string
  levelName?: string
  visitCount?: number
  totalSpend?: number
  spendCurrency?: string
}

/** 是否能登录：小程序总能；H5 只有后端模拟微信时能（开发 / 冒烟） */
export async function canLogin(tenantId: Id): Promise<boolean> {
  if (isMp()) return true
  return (await wxConfig(tenantId)).wechatChannel === 'MOCK'
}

/** 登录（静默）：已有本品牌登录令牌就不重复登录 */
export async function ensureLogin(tenantId: Id, force = false): Promise<LoginResult | null> {
  const existing = getMember()
  if (!force && existing && String(existing.tenantId) === String(tenantId)) {
    return { needPhone: existing.needPhone, registered: existing.registered }
  }
  if (!(await canLogin(tenantId))) return null
  const code = await loginCode()
  const r = await request<LoginResult>('/wx/login', { method: 'POST', body: { code }, auth: { tenantId }, api: 'app' })
  setMember({ tenantId, memberToken: r.memberToken!, needPhone: r.needPhone, registered: r.registered })
  return r
}

/** 手机号授权：小程序传 getPhoneNumber 事件里的 code；H5 模拟传 "phone:手机号" */
export async function bindPhone(code: string, tenant?: Id): Promise<LoginResult> {
  const r = await request<LoginResult>('/wx/phone', { method: 'POST', body: { code }, auth: memberAuth(tenant), api: 'app' })
  const m = getMember()
  if (m) setMember({ ...m, needPhone: false, registered: r.registered })
  return r
}

export function memberMe() {
  return request<MemberView>('/wx/member/me', { auth: memberAuth(), api: 'app' })
}

export async function logout() {
  try {
    await request('/wx/logout', { method: 'POST', auth: memberAuth(), api: 'app' })
  } finally {
    setMember(null)
  }
}

/** 订阅消息授权：小程序弹窗；H5 模拟直接同意。返回各模板剩余额度 */
export async function subscribe(templateKeys: string[], tenant?: Id): Promise<Record<string, number>> {
  const tenantId = tenant ?? getCustomer()?.tenantId ?? getMember()?.tenantId
  if (tenantId === undefined) throw new Error('no tenant')
  const cfg = await wxConfig(tenantId)
  let accepted = templateKeys
  // #ifdef MP-WEIXIN
  const ids = templateKeys.map((k) => cfg.templates[k]).filter(Boolean)
  const res = await new Promise<Record<string, string>>((resolve, reject) =>
    uni.requestSubscribeMessage({
      tmplIds: ids,
      success: (r) => resolve(r as unknown as Record<string, string>),
      fail: (e) => reject(new Error(e.errMsg))
    })
  )
  accepted = templateKeys.filter((k) => res[cfg.templates[k]] === 'accept')
  // #endif
  if (!accepted.length) return {}
  return request('/wx/subscribe/accept', { method: 'POST', body: { templateKeys: accepted }, auth: memberAuth(tenantId), api: 'app' })
}

/** wx.requestPayment 参数（收银模块统一支付通道返回，键名同微信） */
export interface PayParams {
  appId?: string
  timeStamp: string
  nonceStr: string
  package: string
  signType: string
  paySign: string
  /** 模拟通道：'true' */
  mock?: string
}

/** 调起微信支付（小程序）；模拟参数时不调（由调用方走模拟回调） */
export function requestPayment(p: PayParams): Promise<void> {
  return new Promise((resolve, reject) => {
    // #ifdef MP-WEIXIN
    uni.requestPayment({
      provider: 'wxpay',
      orderInfo: {},
      timeStamp: p.timeStamp,
      nonceStr: p.nonceStr,
      package: p.package,
      signType: p.signType,
      paySign: p.paySign,
      success: () => resolve(),
      fail: (e) => reject(new Error(e.errMsg))
    } as UniApp.RequestPaymentOptions)
    // #endif
    // #ifndef MP-WEIXIN
    reject(new Error('请在微信小程序中支付'))
    // #endif
  })
}
