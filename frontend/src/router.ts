import { createRouter, createWebHistory } from 'vue-router'
import { token } from './api'
import LoginView from './views/LoginView.vue'
import TimelineView from './views/TimelineView.vue'
import ComposeView from './views/ComposeView.vue'
import MapView from './views/MapView.vue'
import EntryDetailView from './views/EntryDetailView.vue'
import ReportsView from './views/ReportsView.vue'

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    // 三个模块：记录 / 时间轴 / 地图（时间轴是默认页）
    { path: '/', name: 'timeline', component: TimelineView },
    { path: '/new', name: 'compose', component: ComposeView },
    { path: '/map', name: 'map', component: MapView },
    { path: '/entry/:id', name: 'entry', component: EntryDetailView },
    { path: '/reports', name: 'reports', component: ReportsView },
    { path: '/login', name: 'login', component: LoginView, meta: { bare: true } },
    { path: '/:pathMatch(.*)*', redirect: { name: 'timeline' } }
  ]
})

router.beforeEach((to) => {
  const loggedIn = Boolean(token.get())
  if (!loggedIn && to.name !== 'login') return { name: 'login' }
  if (loggedIn && to.name === 'login') return { name: 'timeline' }
  return true
})
