/// <reference types="vite/client" />

declare module '*.vue' {
  import { DefineComponent } from 'vue'
  // eslint-disable-next-line @typescript-eslint/no-explicit-any, @typescript-eslint/ban-types
  const component: DefineComponent<{}, {}, any>
  export default component
}

interface ImportMetaEnv {
  /** 接口根地址：H5 留空走同源代理 /admin-api；小程序填完整 https 地址 */
  readonly VITE_API_BASE?: string
  /**
   * 顾客端"员工令牌桥接"开关（仅开发 / 冒烟）：后端顾客令牌接口未上线前，扫码 URL 可带 st=员工令牌 代顾客调用员工接口。
   * 生产构建必须为 false。TODO 后端提供 /app-api 顾客扫码会话令牌后删除。
   */
  readonly VITE_CUSTOMER_STAFF_BRIDGE?: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}
