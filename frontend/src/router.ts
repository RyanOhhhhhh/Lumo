import { createRouter, createWebHistory } from 'vue-router'
import { token } from './api'
import { adminToken } from './admin'
const LoginView = () => import('./views/LoginView.vue')
const DownloadView = () => import('./views/DownloadView.vue')
const DiagView = () => import('./views/DiagView.vue')
const TimelineView = () => import('./views/TimelineView.vue')
const ComposeView = () => import('./views/ComposeView.vue')
const MapView = () => import('./views/MapView.vue')
const EntryDetailView = () => import('./views/EntryDetailView.vue')
const ReportsView = () => import('./views/ReportsView.vue')
const SettingsView = () => import('./views/SettingsView.vue')
const GalleryView = () => import('./views/GalleryView.vue')
const AdminLayout = () => import('./views/admin/AdminLayout.vue')
const AdminLoginView = () => import('./views/admin/AdminLoginView.vue')
const AdminOverviewView = () => import('./views/admin/AdminOverviewView.vue')
const AdminUsersView = () => import('./views/admin/AdminUsersView.vue')
const AdminEntriesView = () => import('./views/admin/AdminEntriesView.vue')
const AdminMediaView = () => import('./views/admin/AdminMediaView.vue')
const AdminReportsView = () => import('./views/admin/AdminReportsView.vue')
const AdminSystemView = () => import('./views/admin/AdminSystemView.vue')
const AdminRestoreView = () => import('./views/admin/AdminRestoreView.vue')

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    // 三个模块：记录 / 时间轴 / 地图（时间轴是默认页），图库是照片的集合视图
    { path: '/review', name: 'review', component: () => import('./views/ReviewView.vue') },
    { path: '/', name: 'timeline', component: TimelineView },
    { path: '/new', name: 'compose', component: ComposeView },
    { path: '/gallery', name: 'gallery', component: GalleryView },
    { path: '/map', name: 'map', component: MapView },
    { path: '/entry/:id', name: 'entry', component: EntryDetailView },
    { path: '/reports', name: 'reports', component: ReportsView },
    { path: '/settings', name: 'settings', component: SettingsView },
    { path: '/login', name: 'login', component: LoginView, meta: { bare: true } },
    // 下载页不套侧栏、不需要登录：没账号的人（家人朋友）也能自己装 App
    { path: '/download', name: 'download', component: DownloadView, meta: { bare: true, public: true } },
    // /download/* 由 Caddy 直接提供安装包，原生下载页使用独立的前端路径。
    { path: '/download-native', name: 'download-native', component: DownloadView, props: { native: true }, meta: { bare: true, public: true } },
    // 网络诊断：只在「手机连不上、浏览器却正常」时用，入口藏在设置页底部
    { path: '/diag', name: 'diag', component: DiagView, meta: { bare: true, public: true } },

    // 管理后台：自己的布局、自己的 token（localStorage 里的 liuguang.admin.token），
    // 所以和前台登录互不影响；`meta.bare` 让 App.vue 不套前台侧栏
    {
      path: '/admin/login',
      name: 'admin-login',
      component: AdminLoginView,
      meta: { bare: true, adminPublic: true }
    },
    {
      path: '/admin',
      component: AdminLayout,
      meta: { bare: true, admin: true },
      children: [
        { path: '', name: 'admin-overview', component: AdminOverviewView },
        { path: 'users', name: 'admin-users', component: AdminUsersView },
        { path: 'entries', name: 'admin-entries', component: AdminEntriesView },
        { path: 'media', name: 'admin-media', component: AdminMediaView },
        { path: 'reports', name: 'admin-reports', component: AdminReportsView },
        { path: 'system', name: 'admin-system', component: AdminSystemView },
        { path: 'restore', name: 'admin-restore', component: AdminRestoreView }
      ]
    },

    { path: '/:pathMatch(.*)*', redirect: { name: 'timeline' } }
  ]
})

router.beforeEach((to) => {
  // 管理后台自己的一套守卫：先于前台判断，否则会被前台登录态拦走
  if (to.meta.adminPublic) {
    if (adminToken.get()) return { name: 'admin-overview' }
    return true
  }
  if (to.meta.admin) {
    if (!adminToken.get()) return { name: 'admin-login', query: to.name === 'admin-entries' && to.query.state === 'deleted' ? { trash: '1' } : {} }
    return true
  }

  // 公开页（下载页）：登录与否都放行，且不能被下面的前台逻辑弹回登录页
  if (to.meta.public) return true

  const loggedIn = Boolean(token.get())
  if (!loggedIn && to.name !== 'login') return { name: 'login' }
  if (loggedIn && to.name === 'login') return { name: 'timeline' }
  return true
})
