/** 员工断网凭证的本地存储键；public/offline-sw.js 的离线页读同一个键，改名要同时改 */
export const OFFLINE_PASS_KEY = 'MOOZU_OFFLINE_PASS'

/** 退出登录 / 登录失效时清掉凭证与 key */
export const clearOfflinePass = () => {
  localStorage.removeItem(OFFLINE_PASS_KEY)
}
