import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 后端地址：默认 8000。想临时连别的实例（比如 8010 上的调试后端）就设 LUMO_API：
//   LUMO_API=http://127.0.0.1:8010 npm run dev -- --port 5174
// （用 globalThis 取 process：这里没有装 @types/node，直接写 process 过不了类型检查）
const env = (globalThis as { process?: { env?: Record<string, string | undefined> } }).process?.env
const apiTarget = env?.LUMO_API || 'http://127.0.0.1:8000'

// 前端只连本地后端，走代理避免 CORS 和签名 URL 的跨域麻烦
export default defineConfig({
  plugins: [vue()],
  server: {
    // true = 监听所有网卡（含 ZeroTier 的 10.10.10.7），手机/笔记本从外网经 ZeroTier 访问；
    // 公网与局域网能否进来由系统防火墙按来源限定，不靠这里的绑定地址。
    host: true,
    port: 5173,
    // 编辑器/工具用「临时目录 + 改名」的方式写文件时，chokidar 会在 Windows 上
    // 对这些临时文件抛 EBUSY，整个 dev server 直接崩掉（本机老遇到）。忽略它们。
    watch: {
      ignored: ['**/.*.tmpdir/**', '**/*.tmp', '**/.*.tmp']
    },
    proxy: {
      '/api': {
        target: apiTarget,
        changeOrigin: false
      }
    }
  }
})
