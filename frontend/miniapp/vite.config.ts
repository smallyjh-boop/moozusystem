import { defineConfig } from 'vite'
import uni from '@dcloudio/vite-plugin-uni'

// H5 开发时把 /admin-api、/app-api 代理到后端（默认本任务分配的 48088）；小程序端用 VITE_API_BASE 直连
const target = process.env.MOOZU_PROXY_TARGET || 'http://localhost:48088'

export default defineConfig({
  plugins: [uni()],
  server: {
    host: '0.0.0.0',
    port: Number(process.env.MINIAPP_PORT || 48098),
    strictPort: true,
    proxy: {
      '/admin-api': { target, changeOrigin: true },
      '/app-api': { target, changeOrigin: true }
    }
  }
})
