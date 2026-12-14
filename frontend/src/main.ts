import { createApp } from 'vue'
import App from './App.vue'
import { watchSession } from './api'
import { router } from './router'
import './style.css'

const app = createApp(App).use(router)
app.mount('#app')

// 先卸载旧页面（草稿、地图在卸载时保存），再用新文档隔离图库、偏好和未完成的异步操作。
watchSession(() => {
  const bare = router.currentRoute.value.meta.bare
  app.unmount()
  if (bare) window.location.reload()
  else window.location.replace('/login')
})
