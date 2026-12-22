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
  /** 单品牌小程序：品牌（租户）编号，不扫码也能进预订；多品牌共用时留空，靠入口参数 brand */
  readonly VITE_BRAND_TENANT?: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}
