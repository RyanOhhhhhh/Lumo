<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, token, type User } from './api'

const route = useRoute()
const router = useRouter()
const user = ref<User | null>(null)

/** 登录页不要导航栏 */
const bare = computed(() => Boolean(route.meta.bare))

async function loadMe() {
  if (!token.get()) {
    user.value = null
    return
  }
  try {
    user.value = await api.me()
  } catch {
    user.value = null
  }
}

function logout() {
  token.clear()
  user.value = null
  router.push({ name: 'login' })
}

onMounted(loadMe)
watch(() => route.fullPath, loadMe)
</script>

<template>
  <router-view v-if="bare" />

  <div v-else class="shell">
    <aside class="sidebar">
      <router-link :to="{ name: 'timeline' }" class="brand">
        <span class="brand-name">留光</span>
        <span class="brand-slogan">把日子留下来</span>
      </router-link>

      <nav class="nav">
        <router-link :to="{ name: 'compose' }" class="nav-item" active-class="active">
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <path d="M12 20h9" />
            <path d="M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4Z" />
          </svg>
          <span>记录</span>
        </router-link>
        <router-link
          :to="{ name: 'timeline' }"
          class="nav-item"
          active-class="active"
          exact-active-class="active"
        >
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <circle cx="12" cy="12" r="9" />
            <path d="M12 7v5l3 2" />
          </svg>
          <span>时间轴</span>
        </router-link>
        <router-link :to="{ name: 'map' }" class="nav-item" active-class="active">
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <path d="M20 10c0 5-8 11-8 11S4 15 4 10a8 8 0 1 1 16 0Z" />
            <circle cx="12" cy="10" r="2.6" />
          </svg>
          <span>地图</span>
        </router-link>
        <router-link :to="{ name: 'reports' }" class="nav-item" active-class="active">
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <path d="M12 3v3M12 18v3M3 12h3M18 12h3M5.6 5.6l2.1 2.1M16.3 16.3l2.1 2.1M18.4 5.6l-2.1 2.1M7.7 16.3l-2.1 2.1" />
            <circle cx="12" cy="12" r="3.4" />
          </svg>
          <span>报告</span>
        </router-link>
      </nav>

      <div class="me">
        <div class="avatar">{{ (user?.nickname || user?.username || '我').slice(0, 1) }}</div>
        <div class="who">
          <b>{{ user?.nickname || '…' }}</b>
          <span v-if="user?.username">@{{ user.username }}</span>
        </div>
        <button class="exit" title="退出登录" @click="logout">退出</button>
      </div>
    </aside>

    <main class="main">
      <router-view />
    </main>
  </div>
</template>

<style scoped>
.shell {
  display: flex;
  min-height: 100dvh;
  background: #fdfbf8;
}

.sidebar {
  position: sticky;
  top: 0;
  display: flex;
  flex-direction: column;
  gap: 26px;
  width: 216px;
  flex: 0 0 216px;
  height: 100dvh;
  padding: 22px 14px 16px;
  background: #fffdfb;
  border-right: 1px solid #f0e8de;
}

.brand {
  display: grid;
  gap: 2px;
  padding: 0 8px;
}
.brand-name {
  font-size: 24px;
  letter-spacing: 6px;
  color: #3d2c1e;
}
.brand-slogan {
  font-size: 11px;
  color: #b0a294;
  letter-spacing: 1px;
}

.nav {
  display: grid;
  gap: 4px;
}
.nav-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 12px;
  font-size: 15px;
  color: #6f6053;
  transition: background 0.15s, color 0.15s;
}
.nav-item svg {
  width: 18px;
  height: 18px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.7;
  stroke-linecap: round;
  stroke-linejoin: round;
}
.nav-item:hover {
  background: #f7f1e9;
  color: #3d2c1e;
}
.nav-item.active {
  background: #3d2c1e;
  color: #fff7ee;
}

.me {
  margin-top: auto;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 8px 0;
  border-top: 1px solid #f3ece4;
}
.avatar {
  width: 32px;
  height: 32px;
  flex: 0 0 32px;
  display: grid;
  place-items: center;
  border-radius: 50%;
  background: #f3e3d1;
  color: #8a6a4a;
  font-size: 14px;
}
.who {
  display: grid;
  min-width: 0;
  flex: 1;
}
.who b {
  font-size: 13px;
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.who span {
  font-size: 11px;
  color: #b0a294;
}
.exit {
  border: none;
  background: transparent;
  color: #b0a294;
  font-size: 12px;
  cursor: pointer;
  padding: 4px;
}
.exit:hover {
  color: #c0392b;
}

.main {
  flex: 1;
  min-width: 0;
  height: 100dvh;
  overflow-y: auto;
}

@media (max-width: 760px) {
  .shell {
    flex-direction: column;
  }
  .sidebar {
    position: sticky;
    z-index: 20;
    width: 100%;
    flex: 0 0 auto;
    height: auto;
    flex-direction: row;
    align-items: center;
    gap: 12px;
    padding: 10px 12px;
    border-right: none;
    border-bottom: 1px solid #f0e8de;
    overflow-x: auto;
  }
  .brand {
    padding: 0;
  }
  .brand-slogan {
    display: none;
  }
  .nav {
    display: flex;
    gap: 2px;
  }
  .nav-item {
    padding: 8px 10px;
    font-size: 14px;
  }
  .me {
    margin: 0 0 0 auto;
    border: none;
    padding: 0;
  }
  .who {
    display: none;
  }
  .main {
    height: auto;
    overflow: visible;
  }
}
</style>
