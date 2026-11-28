import type { CapacitorConfig } from '@capacitor/cli'

// 留光的安卓壳：界面就是 frontend/dist（Web 版原样），不单独维护 App 界面。
// App 版本号不在这个文件里，看 android/app/build.gradle 的 versionName / versionCode。
const config: CapacitorConfig = {
  appId: 'cn.liuguang.app',
  appName: '留光',
  // 相对仓库根目录；构建顺序：frontend 里 vite build → 仓库根 cap copy android
  webDir: 'frontend/dist',
  // 打进 APK 的资源用 https://localhost 打开（Android 9+ 默认禁明文 HTTP）
  server: {
    androidScheme: 'https'
  },
  plugins: {
    // Web 版的接口全是相对路径 /api/...，在 WebView 里会指向壳自己的 origin（localhost），
    // 必须改写成服务器绝对地址再发出去。开启 CapacitorHttp 让改写后的请求走原生 HTTP，
    // 既绕开壳 origin 的 CORS，也能带着 Authorization 头。
    // 改写脚本见 android/scripts/（构建时注入，不改 frontend/ 源码），文档见 docs/安卓端交接.md §15。
    CapacitorHttp: {
      enabled: true
    }
  }
}

export default config
