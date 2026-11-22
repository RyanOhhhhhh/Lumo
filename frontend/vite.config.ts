import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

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
        target: 'http://127.0.0.1:8000',
        changeOrigin: false
      }
    }
  }
})
