import request from '@/config/axios'
import type { StoreSetupReq } from './storeBase'
import type { Id } from './index'

// 平台运营（moozu-module-platform）：套餐权益、品牌订阅与账单、代理商与分成、代登录、平台看板；品牌侧订阅与权益、代理商门户。
// 都是平台级 / 品牌级接口，不带 store-id。

const noStore = { isStore: false }

export const FEATURE_KEYS: Record<string, string> = {
  clock: '钟房',
  karaoke: '点歌',
  marketing: '营销',
  'ai-report': 'AI 日报',
  'self-service': '自助'
}

export interface PlanVO {
  id: Id
  code: string
  name: string
  tenantPackageId?: Id
  features: string
  quotaStores?: number
  quotaRooms?: number
  quotaAccounts?: number
  quotaSms?: number
  quotaAiCalls?: number
  currency: string
  monthlyBasePrice: number
  monthlyStorePrice: number
  monthlyRoomPrice: number
  monthlyRoomOveragePrice: number
  smsOveragePrice: number
  aiOveragePrice: number
  yearlyMonthsCharged: number
  trialDays: number
  graceDays: number
  status: number
}

export const listPlans = (): Promise<PlanVO[]> =>
  request.get({ url: '/platform/plan/list', headers: noStore })

export const savePlan = (data: Record<string, any>): Promise<Id> =>
  request.post({ url: '/platform/plan/save', data, headers: noStore })

export interface SubscriptionVO {
  id: Id
  brandTenantId: Id
  brandName: string
  planId: Id
  planCode: string
  billingCycle: string
  currency: string
  storedStatus: string
  status: string
  inTrial: boolean
  periodStartUtc: number
  paidUntilUtc: number
  graceEndUtc?: number
  readonlyEffectiveAtUtc?: number
  storeQuota?: number
  roomQuota?: number
  accountQuota?: number
  smsQuota?: number
  aiQuota?: number
  features: string[]
  storeCount?: number
  roomCount?: number
}

export const listSubscriptions = (): Promise<SubscriptionVO[]> =>
  request.get({ url: '/platform/subscription/list', headers: noStore })

export const getSubscription = (brandTenantId: Id): Promise<SubscriptionVO> =>
  request.get({ url: '/platform/subscription/get', params: { brandTenantId }, headers: noStore })

export const openSubscription = (data: {
  brandTenantId: Id
  planId: Id
  billingCycle: string
  trial: boolean
  markFirstBillPaid: boolean
  payRef?: string
}): Promise<SubscriptionVO> =>
  request.post({ url: '/platform/subscription/open', data, headers: noStore })

export const changeSubscriptionQuantity = (data: {
  subscriptionId: Id
  storeQuota?: number
  roomQuota?: number
  accountQuota?: number
  smsQuota?: number
  aiQuota?: number
}): Promise<SubscriptionVO> =>
  request.post({ url: '/platform/subscription/change-quantity', data, headers: noStore })

export const setSubscriptionFeatures = (data: {
  subscriptionId: Id
  extraFeatures: string[]
  disabledFeatures: string[]
}): Promise<SubscriptionVO> =>
  request.post({ url: '/platform/subscription/set-features', data, headers: noStore })

export interface PlatformBillVO {
  id: Id
  billNo: string
  brandTenantId: Id
  subscriptionId: Id
  billType: string
  periodStartUtc?: number
  periodEndUtc?: number
  currency: string
  amount: number
  status: string
  dueAtUtc?: number
  paidAtUtc?: number
  payRef?: string
}

export interface PlatformBillItemVO {
  id: Id
  billId: Id
  itemType: string
  description: string
  quantity: number
  unitPrice: number
  amount: number
}

export const listPlatformBills = (brandTenantId?: Id): Promise<PlatformBillVO[]> =>
  request.get({
    url: '/platform/bill/list',
    params: { brandTenantId: brandTenantId || undefined },
    headers: noStore
  })

export const listPlatformBillItems = (billId: Id): Promise<PlatformBillItemVO[]> =>
  request.get({ url: '/platform/bill/items', params: { billId }, headers: noStore })

export const payPlatformBill = (data: { billId: Id; payRef?: string }): Promise<SubscriptionVO> =>
  request.post({ url: '/platform/bill/pay', data, headers: noStore })

export const runBillingCycle = (): Promise<{
  subscriptions: number
  billsGenerated: number
  statusChanged: number
  errors: string[]
}> => request.post({ url: '/platform/bill/run-cycle', headers: noStore })

export interface AgentVO {
  id: Id
  code: string
  name: string
  contactName?: string
  contactMobile?: string
  defaultCommissionBps: number
  canImplement: boolean
  status: number
}

export interface AgentCommissionVO {
  id: Id
  agentId: Id
  brandTenantId: Id
  billId: Id
  currency: string
  billAmount: number
  commissionBps: number
  commissionAmount: number
  status: string
}

export const listAgents = (): Promise<AgentVO[]> =>
  request.get({ url: '/platform/agent/list', headers: noStore })

export const saveAgent = (data: Partial<AgentVO>): Promise<Id> =>
  request.post({ url: '/platform/agent/save', data, headers: noStore })

export const bindAgentBrand = (data: {
  agentId: Id
  brandTenantId: Id
  commissionBps?: number
  effectiveFromUtc?: string
}): Promise<Id> => request.post({ url: '/platform/agent/bind-brand', data, headers: noStore })

export const bindAgentUser = (data: { agentId: Id; userId: Id }): Promise<Id> =>
  request.post({ url: '/platform/agent/bind-user', data, headers: noStore })

export const listAgentCommissions = (agentId?: Id): Promise<AgentCommissionVO[]> =>
  request.get({
    url: '/platform/agent/commission-list',
    params: { agentId: agentId || undefined },
    headers: noStore
  })

export interface PlatformDashboardVO {
  brandCount: number
  subscribedBrandCount: number
  storeCount: number
  onlineStoreCount: number
  todayRevenue: Record<string, number>
  subscriptionStatusCounts: Record<string, number>
  expiring: {
    brandTenantId: Id
    brandName: string
    status: string
    paidUntilUtc?: number
    graceEndUtc?: number
  }[]
}

export const getPlatformDashboard = (): Promise<PlatformDashboardVO> =>
  request.get({ url: '/platform/dashboard', headers: noStore })

export interface ImpersonationVO {
  id: Id
  brandTenantId: Id
  requesterUserId: Id
  requesterName?: string
  reason: string
  approvalMode: string
  status: string
  durationMinutes: number
  maskMobile?: boolean
  targetUserId?: Id
  approverUserId?: Id
  approvedAtUtc?: number
  startedAtUtc?: number
  expiresAtUtc?: number
  endedAtUtc?: number
  endReason?: string
}

export interface ImpersonationAuditVO {
  id: Id
  impersonationId: Id
  operatorName?: string
  httpMethod: string
  path: string
  queryString?: string
  resultCode?: number
  denied?: boolean
  denyReason?: string
  clientIp?: string
  occurredAtUtc: number
}

export const requestImpersonation = (data: {
  brandTenantId: Id
  reason: string
  durationMinutes?: number
}): Promise<ImpersonationVO> =>
  request.post({ url: '/platform/impersonation/request', data, headers: noStore })

export const approveImpersonationPlatform = (data: {
  id: Id
  approve: boolean
}): Promise<ImpersonationVO> =>
  request.post({ url: '/platform/impersonation/approve', data, headers: noStore })

export const startImpersonation = (
  id: Id
): Promise<{
  impersonationId: Id
  brandTenantId: Id
  targetUserId: Id
  accessToken: string
  expiresAtUtc: number
}> => request.post({ url: '/platform/impersonation/start?id=' + id, headers: noStore })

export const endImpersonation = (id: Id): Promise<ImpersonationVO> =>
  request.post({ url: '/platform/impersonation/end?id=' + id, headers: noStore })

export const listImpersonations = (brandTenantId?: Id): Promise<ImpersonationVO[]> =>
  request.get({
    url: '/platform/impersonation/list',
    params: { brandTenantId: brandTenantId || undefined },
    headers: noStore
  })

export const getImpersonationApprovalMode = (): Promise<string> =>
  request.get({ url: '/platform/impersonation/approval-mode', headers: noStore })

// ==================== 品牌侧 ====================

export const getBrandSubscription = (): Promise<SubscriptionVO | null> =>
  request.get({ url: '/platform/brand/subscription', headers: noStore })

export const listBrandBills = (): Promise<PlatformBillVO[]> =>
  request.get({ url: '/platform/brand/bill/list', headers: noStore })

export const listBrandBillItems = (billId: Id): Promise<PlatformBillItemVO[]> =>
  request.get({ url: '/platform/brand/bill/items', params: { billId }, headers: noStore })

export const listBrandOverages = (): Promise<any[]> =>
  request.get({ url: '/platform/brand/overage/list', headers: noStore })

export const getBrandAiUsage = (): Promise<Record<string, any>> =>
  request.get({ url: '/platform/brand/ai-usage', headers: noStore })

export const listBrandImpersonations = (): Promise<ImpersonationVO[]> =>
  request.get({ url: '/platform/brand/impersonation/list', headers: noStore })

export const approveImpersonationBrand = (data: {
  id: Id
  approve: boolean
}): Promise<ImpersonationVO> =>
  request.post({ url: '/platform/brand/impersonation/approve', data, headers: noStore })

export const listBrandImpersonationAudits = (
  impersonationId?: Id
): Promise<ImpersonationAuditVO[]> =>
  request.get({
    url: '/platform/brand/impersonation/audit-list',
    params: { impersonationId: impersonationId || undefined },
    headers: noStore
  })

// ==================== 代理商门户 ====================

export const listAgentPortalBrands = (): Promise<any[]> =>
  request.get({ url: '/platform/agent-portal/brands', headers: noStore })

export const listAgentPortalCommissions = (): Promise<AgentCommissionVO[]> =>
  request.get({ url: '/platform/agent-portal/commissions', headers: noStore })

/** 实施：名下品牌的经营主体（需 platform:agent-portal:implement） */
export const listAgentPortalLegalEntities = (
  brandTenantId: Id
): Promise<{ id: Id; name: string; countryCode?: string; status?: number }[]> =>
  request.get({ url: '/platform/agent-portal/legal-entities', params: { brandTenantId }, headers: noStore })

/** 实施：为名下品牌登记经营主体，返回主体编号 */
export const agentPortalSaveLegalEntity = (data: {
  brandTenantId: Id
  entity: { name: string; entityType: number; creditCode?: string; countryCode?: string; merchantNo?: string }
}): Promise<Id> => request.post({ url: '/platform/agent-portal/legal-entity', data, headers: noStore })

/** 实施：为名下品牌开店（开店向导，品牌门店配额照常生效），返回门店编号 */
export const agentPortalSetupStore = (data: { brandTenantId: Id; setup: StoreSetupReq }): Promise<Id> =>
  request.post({ url: '/platform/agent-portal/store-setup', data, headers: noStore })

/** 租户（品牌）列表（芋道系统接口，平台超管用来选品牌） */
export const getTenantList = async (): Promise<{ id: Id; name: string }[]> => {
  const page = await request.get({
    url: '/system/tenant/page',
    params: { pageNo: 1, pageSize: 100 },
    headers: noStore
  })
  return (page?.list || []).map((t: any) => ({ id: t.id, name: t.name }))
}
