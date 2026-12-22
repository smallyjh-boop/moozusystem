/**
 * 断网自动切换到店内网关员工页（H2，员工不用做任何设置）：
 * - 登录且选了门店时静默获取员工断网凭证（POST /device/staff-offline-pass/issue），定期续签；门店没有网关时返回空，什么都不做；
 * - 请求连续网络失败约 10 秒，或后端返回"门店由网关营业"（1_102_000_000）→ 提示并跳到 http://<网关>/staff/；
 *   https 页面不能 fetch 店内 http 网关（混合内容），所以用顶层跳转；网络恢复、全部同步后网关页自动跳回来；
 * - 断网时刷新 / 重新打开后台：public/offline-sw.js 只在导航失败时给一个离线页，由它读这里存的凭证再跳转。
 */
import type { AxiosError, AxiosInstance, AxiosResponse } from 'axios'
import axios from 'axios'
import { ElButton, ElNotification } from 'element-plus'
import { h } from 'vue'
import {
  getAccessToken,
  getCurrentUserId,
  getStoreId,
  getTenantId,
  getVisitTenantId
} from '@/utils/auth'
import { config } from '@/config/axios/config'
import {
  isLanUrl,
  OfflineDetector,
  REJUMP_AFTER_MS,
  staffPageUrl,
  type StaffPass
} from './detector'
import { clearOfflinePass, OFFLINE_PASS_KEY } from './storage'

const JUMP_KEY = 'MOOZU_OFFLINE_JUMP_AT'
/** 后端：门店由店内网关营业，云端不接受直接写入 */
const STORE_LEASE_HELD_BY_GATEWAY = 1_102_000_000
const RENEW_MS = 30 * 60_000 // 凭证 12 小时有效，半小时续一次，断网那一刻手里总是新的
const RETRY_MS = 5 * 60_000 // 没拿到（没有网关等）时多久再问一次
const TICK_MS = 2000
const IDLE_PROBE_MS = 15_000

const detector = new OfflineDetector()
let lastSeenAt = Date.now()
let lastIssueAt = 0
let lastIssueFor = ''
let switching: false | 'net' | 'lease' = false

function readPass(): StaffPass | null {
  try {
    const p = JSON.parse(localStorage.getItem(OFFLINE_PASS_KEY) || 'null') as StaffPass | null
    if (
      !p ||
      p.expiresAtMs <= Date.now() ||
      !isLanUrl(p.gatewayUrl) ||
      p.userId !== String(getCurrentUserId()) ||
      p.storeId !== String(getStoreId())
    )
      return null
    return p
  } catch {
    return null
  }
}

/** 静默获取 / 续签；失败不提示、不影响页面 */
async function issue() {
  const storeId = getStoreId()
  const userId = String(getCurrentUserId())
  // 平台人员跨租户访问品牌时不取
  if (!getAccessToken() || !storeId || userId === '0' || getVisitTenantId()) return
  const who = `${userId}@${storeId}`
  const have = readPass()
  const age = Date.now() - lastIssueAt
  if (who === lastIssueFor && age < (have ? RENEW_MS : RETRY_MS)) return
  lastIssueAt = Date.now()
  lastIssueFor = who
  try {
    const res = await fetch(`${config.base_url}/device/staff-offline-pass/issue`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: 'Bearer ' + getAccessToken(),
        'tenant-id': String(getTenantId() ?? ''),
        'store-id': storeId
      },
      body: JSON.stringify({ returnOrigin: location.origin })
    })
    const json = await res.json()
    if (json.code === 401) {
      lastIssueAt = 0 // 访问令牌刚过期：业务请求会刷新令牌，下一轮再取
      return
    }
    if (json.code !== 0) return
    if (who !== `${getCurrentUserId()}@${getStoreId()}` || !getAccessToken()) return // 请求期间换了账号 / 门店 / 已退出
    if (!json.data) {
      clearOfflinePass() // 没有网关或没有权限（含账号停用）
      return
    }
    const p: StaffPass = {
      pass: json.data.pass,
      key: json.data.key,
      gatewayUrl: json.data.gatewayUrl,
      issuedAtMs: Number(json.data.issuedAtMs),
      expiresAtMs: Number(json.data.expiresAtMs),
      userId,
      storeId,
      onSite: json.data.onSite === true
    }
    if (!isLanUrl(p.gatewayUrl)) return
    localStorage.setItem(OFFLINE_PASS_KEY, JSON.stringify(p))
    registerOfflinePage()
  } catch {
    // 网络问题：由断网判定处理
  }
}

/** 只有装了网关的门店才注册；它不缓存任何接口和页面，见 public/offline-sw.js */
function registerOfflinePage() {
  if (import.meta.hot || !('serviceWorker' in navigator)) return // 开发服务器里不注册
  navigator.serviceWorker
    .register(import.meta.env.BASE_URL + 'offline-sw.js', { updateViaCache: 'none' })
    .catch(() => undefined)
}

function jump(p: StaffPass, reason: 'net' | 'lease') {
  sessionStorage.setItem(JUMP_KEY, String(Date.now()))
  location.assign(staffPageUrl(p, location.href, reason))
}

function switchToGateway(reason: 'net' | 'lease') {
  if (switching) return
  const p = readPass()
  if (!p) return // 没有网关的门店：保持原来的报错，不切换
  switching = reason
  const last = Number(sessionStorage.getItem(JUMP_KEY) || 0)
  const jumped = Date.now() - last <= REJUMP_AFTER_MS
  const auto = p.onSite && !jumped
  const what = reason === 'net' ? '网络中断' : '门店目前由店内网关营业'
  const note = ElNotification({
    title: what,
    type: 'warning',
    duration: 0,
    position: 'top-right',
    customClass: 'moozu-offline-notice',
    message: h('div', { 'data-testid': 'offline-notice' }, [
      h(
        'p',
        auto
          ? '正在转到店内收银页面，可继续开台、点单、派钟、收现金。网络恢复后自动回来。'
          : jumped
            ? '刚才没能停留在店内收银页面。请确认本机连着店内网络，再点下面的按钮。'
            : '如果你现在就在店里，可以打开店内收银页面继续营业；不在店里请等网络恢复。'
      ),
      auto
        ? null
        : h(
            ElButton,
            {
              type: 'primary',
              size: 'small',
              'data-testid': 'offline-go',
              onClick: () => jump(p, reason)
            },
            () => '打开店内收银页面'
          )
    ]),
    onClose: () => {
      switching = false
      detector.ok()
    }
  })
  closeNotice = () => note.close()
  if (auto) setTimeout(() => (switching ? jump(p, reason) : undefined), 1500)
}
let closeNotice: (() => void) | undefined

function seen() {
  lastSeenAt = Date.now()
  if (detector.suspicious) detector.ok()
  if (switching === 'net') closeNotice?.() // 提示期间网络自己恢复了：收起提示，继续用
}

function failed() {
  if (detector.fail(Date.now())) switchToGateway('net')
}

const isGatewayDown = (status?: number) => status === 502 || status === 503 || status === 504

/** 挂在 axios 上观察每个请求的结果；不改变原有的报错与重试 */
export function observeAxios(service: AxiosInstance) {
  service.interceptors.response.use(
    (res: AxiosResponse) => {
      seen()
      if (res.data?.code === STORE_LEASE_HELD_BY_GATEWAY) switchToGateway('lease')
      return res
    },
    (err: AxiosError) => {
      if (!axios.isCancel(err)) {
        if (err.response && !isGatewayDown(err.response.status)) seen()
        else failed()
      }
      return Promise.reject(err)
    }
  )
}

/** 任何应答（哪怕"未登录"）都说明网络通 */
async function probe() {
  const ctl = new AbortController()
  const timer = setTimeout(() => ctl.abort(), 5000)
  try {
    const res = await fetch(`${config.base_url}/store/store/my-list`, {
      cache: 'no-store',
      signal: ctl.signal
    })
    if (isGatewayDown(res.status)) failed()
    else seen()
  } catch {
    failed()
  } finally {
    clearTimeout(timer)
  }
}

let probing = false
async function tick() {
  if (probing || document.hidden || !getAccessToken()) return
  await issue()
  // 出现失败后密集探测；平时页面没有请求时偶尔探测一次（只有装了网关的门店）
  if (detector.suspicious || (readPass() && Date.now() - lastSeenAt > IDLE_PROBE_MS)) {
    probing = true
    try {
      await probe()
    } finally {
      probing = false
    }
  }
}

export function setupOfflineSwitch() {
  window.addEventListener('offline', failed)
  // 从网关页按"返回"回来时页面可能是浏览器冻结恢复的
  window.addEventListener('pageshow', (e) => {
    if (e.persisted) {
      closeNotice?.()
      switching = false
      detector.ok()
    }
  })
  setInterval(tick, TICK_MS)
}
