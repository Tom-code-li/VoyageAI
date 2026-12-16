<script setup>
import {
  ArrowDown,
  Compass,
  EditPen,
  Expand,
  Histogram,
  MapLocation,
  SwitchButton,
  User,
} from '@element-plus/icons-vue'
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { usePlannerStore } from '@/stores/planner'

const router = useRouter()
const route = useRoute()
const authStore = useAuthStore()
const plannerStore = usePlannerStore()
const mobileMenuOpen = ref(false)

const menuItems = computed(() => {
  if (authStore.isAdmin) {
    return [
      { index: '/dashboard', label: '系统数据看板', icon: Histogram },
      { index: '/attractions', label: '基础图鉴管理', icon: Compass },
    ]
  }
  return [
    { index: '/attractions', label: '热门景点广场', icon: Compass, desc: '探索城市灵感' },
    { index: '/planner', label: '智能规划', icon: EditPen, desc: 'AI 对话排程' },
    { index: '/itineraries', label: '我的行程', icon: MapLocation, desc: '已保存计划' },
  ]
})

const activeMenu = computed(() => {
  if (route.path.startsWith('/attractions/edit')) return '/attractions'
  if (route.path.startsWith('/planner/draft')) return '/planner'
  if (route.path.startsWith('/itineraries')) return '/itineraries'
  return route.path
})

const roleLabel = computed(() => (authStore.isAdmin ? '管理员' : '旅行者'))

const pageTitle = computed(() => {
  if (authStore.isAdmin && route.name === 'attractions') {
    return '基础图鉴管理'
  }
  return route.meta?.title || 'VoyageAI'
})

const pageSubtitle = computed(() => {
  if (authStore.isAdmin) {
    return '公共图鉴与系统数据监控'
  }
  switch (route.name) {
    case 'planner':
    case 'planner-draft':
      return '自然语言生成专属行程 · 地图路线实时联动'
    case 'attractions':
      return '探索高热度打卡地与实用游玩攻略'
    case 'itineraries':
      return '回顾已保存的旅行计划与单日路线'
    case 'itinerary-detail':
      return '按日查看路线地图、景点图文与游览节奏'
    case 'profile':
      return '管理账号资料与你的旅行探索足迹'
    default:
      return '个人行程规划与图鉴浏览'
  }
})

watch(
  () => route.fullPath,
  () => {
    mobileMenuOpen.value = false
  },
)

function handleDropdown(command) {
  if (command === 'profile') {
    router.push('/profile')
    return
  }
  if (command === 'logout') {
    plannerStore.clearDraft()
    authStore.logout()
    router.push('/login')
  }
}
</script>

<template>
  <el-container class="layout-root">
    <el-aside width="244px" class="layout-aside">
      <div class="brand-box" @click="router.push(authStore.isAdmin ? '/dashboard' : '/itineraries')">
        <div class="brand-icon" aria-hidden="true">
          <svg viewBox="0 0 64 64" fill="none" width="26" height="26">
            <circle cx="32" cy="32" r="22" stroke="#ffffff" stroke-opacity="0.36" stroke-width="3" />
            <path d="M44 20L36 36L20 44L28 28L44 20Z" fill="#ffffff" />
            <circle cx="32" cy="32" r="3.5" fill="#0f766e" />
          </svg>
        </div>
        <div class="brand-copy">
          <strong>VoyageAI</strong>
          <p>{{ authStore.isAdmin ? '管理控制台' : '智能伴旅引擎' }}</p>
        </div>
      </div>

      <el-menu :default-active="activeMenu" router class="layout-menu">
        <el-menu-item v-for="item in menuItems" :key="item.index" :index="item.index">
          <el-icon><component :is="item.icon" /></el-icon>
          <span class="menu-label">{{ item.label }}</span>
        </el-menu-item>
      </el-menu>

      <div v-if="!authStore.isAdmin" class="aside-promo">
        <div class="promo-badge">AI Agent</div>
        <p>一句话描述天数、同行人与偏好，自动规划不折返路线。</p>
        <el-button
          v-if="activeMenu !== '/planner'"
          type="primary"
          size="small"
          style="width: 100%"
          @click="router.push('/planner')"
        >
          立即开始规划
        </el-button>
      </div>
    </el-aside>

    <el-container class="layout-body">
      <el-header class="layout-header">
        <div class="header-left">
          <button
            class="mobile-menu-trigger"
            type="button"
            aria-label="打开导航菜单"
            @click="mobileMenuOpen = true"
          >
            <el-icon :size="20"><Expand /></el-icon>
          </button>
          <div class="header-titles">
            <h2>{{ pageTitle }}</h2>
            <p class="muted">{{ pageSubtitle }}</p>
          </div>
        </div>

        <div class="header-right">
          <el-dropdown trigger="click" @command="handleDropdown">
            <button class="avatar-button" type="button">
              <span class="avatar-dot">{{ authStore.user?.username?.slice(0, 1)?.toUpperCase() || 'U' }}</span>
              <span class="avatar-name">{{ authStore.user?.username }}</span>
              <el-tag size="small" effect="plain" type="success" class="avatar-role">{{ roleLabel }}</el-tag>
              <el-icon class="avatar-caret"><ArrowDown /></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="profile">
                  <el-icon><User /></el-icon>
                  个人资料
                </el-dropdown-item>
                <el-dropdown-item divided command="logout">
                  <el-icon><SwitchButton /></el-icon>
                  退出登录
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>

      <el-main class="layout-main">
        <router-view />
      </el-main>
    </el-container>

    <el-drawer
      v-model="mobileMenuOpen"
      direction="ltr"
      size="260px"
      :with-header="false"
      class="mobile-nav-drawer"
    >
      <div class="mobile-nav-content">
        <div class="brand-box">
          <div class="brand-icon" aria-hidden="true">
            <svg viewBox="0 0 64 64" fill="none" width="24" height="24">
              <circle cx="32" cy="32" r="22" stroke="#ffffff" stroke-opacity="0.36" stroke-width="3" />
              <path d="M44 20L36 36L20 44L28 28L44 20Z" fill="#ffffff" />
              <circle cx="32" cy="32" r="3.5" fill="#0f766e" />
            </svg>
          </div>
          <div class="brand-copy">
            <strong>VoyageAI</strong>
            <p>{{ roleLabel }}</p>
          </div>
        </div>
        <el-menu :default-active="activeMenu" router class="layout-menu" @select="mobileMenuOpen = false">
          <el-menu-item v-for="item in menuItems" :key="item.index" :index="item.index">
            <el-icon><component :is="item.icon" /></el-icon>
            <span>{{ item.label }}</span>
          </el-menu-item>
        </el-menu>
      </div>
    </el-drawer>
  </el-container>
</template>

<style scoped>
.layout-root {
  min-height: 100vh;
}

.layout-aside {
  position: sticky;
  top: 0;
  height: 100vh;
  display: flex;
  flex-direction: column;
  padding: 20px 14px;
  background: rgba(255, 255, 255, 0.78);
  backdrop-filter: blur(14px);
  -webkit-backdrop-filter: blur(14px);
  border-right: 1px solid rgba(15, 118, 110, 0.1);
}

.brand-box {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 6px 10px 22px;
  cursor: pointer;
}

.brand-icon {
  width: 42px;
  height: 42px;
  display: grid;
  place-items: center;
  border-radius: 13px;
  background: linear-gradient(135deg, #14b8a6 0%, #0f766e 100%);
  box-shadow: 0 8px 18px rgba(15, 118, 110, 0.24);
  flex: none;
}

.brand-copy strong {
  display: block;
  font-size: 18px;
  font-weight: 800;
  letter-spacing: -0.02em;
  color: #0f172a;
}

.brand-copy p {
  margin: 2px 0 0;
  color: #64748b;
  font-size: 12px;
}

.layout-menu {
  border-right: none;
  background: transparent;
  flex: 1;
}

.layout-menu :deep(.el-menu-item) {
  height: 46px;
  margin: 5px 0;
  border-radius: 12px;
  color: #334155;
  font-weight: 500;
  transition: all 0.18s ease;
}

.layout-menu :deep(.el-menu-item:hover) {
  background: rgba(20, 184, 166, 0.08);
  color: #0f766e;
}

.layout-menu :deep(.el-menu-item.is-active) {
  background: linear-gradient(135deg, rgba(20, 184, 166, 0.16), rgba(15, 118, 110, 0.08));
  color: #0f766e;
  font-weight: 700;
  box-shadow: inset 3px 0 0 #14b8a6;
}

.aside-promo {
  margin-top: auto;
  padding: 16px;
  border-radius: 14px;
  background: linear-gradient(155deg, rgba(240, 253, 250, 0.95), rgba(204, 251, 241, 0.55));
  border: 1px solid rgba(20, 184, 166, 0.18);
  display: grid;
  gap: 10px;
}

.promo-badge {
  display: inline-flex;
  align-items: center;
  width: fit-content;
  padding: 3px 9px;
  border-radius: 999px;
  background: #14b8a6;
  color: #ffffff;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.02em;
}

.aside-promo p {
  font-size: 12px;
  line-height: 1.6;
  color: #475569;
}

.layout-body {
  min-width: 0;
}

.layout-header {
  height: auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 16px 26px 12px;
  position: sticky;
  top: 0;
  z-index: 20;
  background: rgba(248, 250, 252, 0.78);
  backdrop-filter: blur(12px);
  -webkit-backdrop-filter: blur(12px);
  border-bottom: 1px solid rgba(15, 118, 110, 0.07);
}

.header-left {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.header-titles {
  min-width: 0;
}

.header-titles h2 {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: #0f172a;
  line-height: 1.3;
}

.header-titles p {
  margin: 2px 0 0;
  font-size: 13px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.header-right {
  flex: none;
}

.mobile-menu-trigger {
  display: none;
  width: 38px;
  height: 38px;
  padding: 0;
  place-items: center;
  border: 1px solid rgba(20, 184, 166, 0.24);
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.9);
  color: #0f766e;
  cursor: pointer;
  flex: none;
}

.mobile-nav-content {
  height: 100%;
  padding: 18px 14px;
  background: linear-gradient(180deg, #f0fdfa 0%, #ffffff 100%);
}

:global(.mobile-nav-drawer .el-drawer__body) {
  padding: 0;
}

.layout-main {
  padding: 18px 26px 32px;
}

.avatar-button {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  height: 40px;
  padding: 0 12px 0 8px;
  border: 1px solid rgba(15, 118, 110, 0.14);
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.92);
  color: #0f172a;
  cursor: pointer;
  box-shadow: 0 2px 8px rgba(15, 23, 42, 0.04);
  transition: all 0.18s ease;
}

.avatar-button:hover {
  border-color: rgba(20, 184, 166, 0.4);
  box-shadow: 0 6px 14px rgba(15, 118, 110, 0.1);
}

.avatar-dot {
  width: 28px;
  height: 28px;
  display: grid;
  place-items: center;
  border-radius: 50%;
  background: linear-gradient(135deg, #14b8a6, #0f766e);
  color: #fff;
  font-size: 13px;
  font-weight: 700;
}

.avatar-name {
  font-size: 13px;
  font-weight: 600;
  max-width: 110px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.avatar-caret {
  color: #94a3b8;
  font-size: 12px;
}

@media (max-width: 960px) {
  .layout-aside {
    display: none;
  }

  .mobile-menu-trigger {
    display: grid;
  }

  .layout-header {
    padding: 14px 16px 12px;
  }

  .layout-main {
    padding: 14px 16px 28px;
  }

  .avatar-role {
    display: none;
  }
}

@media (max-width: 560px) {
  .header-titles p,
  .avatar-name {
    display: none;
  }
}
</style>
