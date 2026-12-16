<script setup>
import { Calendar, EditPen, MapLocation, User } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import api from '@/services/api'
import { useAuthStore } from '@/stores/auth'

const router = useRouter()
const authStore = useAuthStore()
const loading = ref(false)
const saving = ref(false)
const formRef = ref(null)

const profile = reactive({
  id: '',
  username: '',
  itineraryCount: 0,
  role: '',
  createTime: '',
})

const form = reactive({
  id: '',
  username: '',
  password: '',
})

const rules = {
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    { min: 2, max: 30, message: '用户名长度需在 2 到 30 个字符之间', trigger: 'blur' },
  ],
}

async function loadData() {
  loading.value = true
  try {
    const profileRes = await api.get(`/user/${authStore.user.id}`)
    Object.assign(profile, profileRes)
    Object.assign(form, {
      id: profileRes.id,
      username: profileRes.username,
      password: '',
    })
  } finally {
    loading.value = false
  }
}

async function saveProfile() {
  if (formRef.value) {
    const valid = await formRef.value.validate().catch(() => false)
    if (!valid) return
  }
  saving.value = true
  try {
    const data = await api.put('/user', {
      id: form.id,
      username: form.username.trim(),
      password: form.password,
    })
    authStore.setUser({ id: data.id, username: data.username, role: data.role })
    ElMessage.success('个人资料已更新')
    await loadData()
  } finally {
    saving.value = false
  }
}

onMounted(loadData)
</script>

<template>
  <div class="page-shell" v-loading="loading">
    <section class="profile-banner glass-card">
      <div class="profile-identity">
        <div class="profile-avatar">
          {{ profile.username?.slice(0, 1)?.toUpperCase() || 'U' }}
        </div>
        <div class="identity-copy">
          <div class="identity-title-row">
            <h2>{{ profile.username || '加载中...' }}</h2>
            <el-tag type="success" effect="light" round size="small">
              {{ profile.role === 'ADMIN' ? '管理员' : 'VoyageAI 旅行者' }}
            </el-tag>
          </div>
          <p class="muted identity-meta">
            <span>
              <el-icon><User /></el-icon>
              ID #{{ profile.id || '-' }}
            </span>
            <span>
              <el-icon><Calendar /></el-icon>
              加入于 {{ profile.createTime?.replace('T', ' ').slice(0, 16) || '-' }}
            </span>
          </p>
        </div>
      </div>

      <div v-if="!authStore.isAdmin" class="profile-quick-stats">
        <div class="quick-metric" @click="router.push('/itineraries')">
          <strong>{{ profile.itineraryCount || 0 }}</strong>
          <span>已保存行程</span>
        </div>
        <div class="inline-actions">
          <el-button type="primary" :icon="EditPen" @click="router.push('/planner')">
            去规划新行程
          </el-button>
          <el-button plain :icon="MapLocation" @click="router.push('/itineraries')">
            我的行程
          </el-button>
        </div>
      </div>
    </section>

    <section class="two-column">
      <div class="glass-card panel-card">
        <div class="panel-head">
          <h3>账号概览</h3>
          <p class="muted">你的基础账号信息与角色标识</p>
        </div>
        <el-descriptions :column="1" border class="profile-desc">
          <el-descriptions-item label="用户 ID">{{ profile.id }}</el-descriptions-item>
          <el-descriptions-item label="用户名">{{ profile.username }}</el-descriptions-item>
          <el-descriptions-item label="账号角色">
            <el-tag type="success" effect="plain">{{ profile.role === 'ADMIN' ? '管理员' : '普通用户' }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="注册时间">{{ profile.createTime?.replace('T', ' ') }}</el-descriptions-item>
          <el-descriptions-item v-if="!authStore.isAdmin" label="已保存行程数">
            <strong class="accent-number">{{ profile.itineraryCount || 0 }}</strong> 份
          </el-descriptions-item>
        </el-descriptions>
      </div>

      <div class="glass-card panel-card">
        <div class="panel-head">
          <h3>更新个人资料</h3>
          <p class="muted">修改用户名或重置登录密码，留空密码则保持不变</p>
        </div>
        <el-form
          ref="formRef"
          :model="form"
          :rules="rules"
          label-position="top"
          class="editor-grid"
          @submit.prevent="saveProfile"
        >
          <el-form-item label="用户名" prop="username">
            <el-input v-model="form.username" placeholder="请输入新的用户名" />
          </el-form-item>
          <el-form-item label="新密码（可选）">
            <el-input
              v-model="form.password"
              type="password"
              show-password
              placeholder="不修改密码请留空"
              @keyup.enter="saveProfile"
            />
          </el-form-item>
          <div class="inline-actions">
            <el-button type="primary" :loading="saving" @click="saveProfile">保存修改</el-button>
            <el-button plain @click="loadData">还原</el-button>
          </div>
        </el-form>
      </div>
    </section>
  </div>
</template>

<style scoped>
.profile-banner {
  padding: 22px 26px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  flex-wrap: wrap;
  background: linear-gradient(135deg, rgba(240, 253, 250, 0.96) 0%, rgba(255, 255, 255, 0.92) 100%);
}

.profile-identity {
  display: flex;
  align-items: center;
  gap: 16px;
}

.profile-avatar {
  width: 64px;
  height: 64px;
  border-radius: 18px;
  display: grid;
  place-items: center;
  background: linear-gradient(135deg, #14b8a6, #0f766e);
  color: #ffffff;
  font-size: 26px;
  font-weight: 800;
  box-shadow: 0 10px 22px rgba(15, 118, 110, 0.24);
  flex: none;
}

.identity-copy {
  display: grid;
  gap: 6px;
}

.identity-title-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.identity-title-row h2 {
  margin: 0;
  font-size: 22px;
  font-weight: 800;
  color: #0f172a;
}

.identity-meta {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
  font-size: 13px;
}

.identity-meta span {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.profile-quick-stats {
  display: flex;
  align-items: center;
  gap: 18px;
  flex-wrap: wrap;
}

.quick-metric {
  padding: 10px 18px;
  border-radius: 14px;
  background: rgba(20, 184, 166, 0.1);
  border: 1px solid rgba(20, 184, 166, 0.18);
  text-align: center;
  cursor: pointer;
  transition: transform 0.18s ease, background-color 0.18s ease;
}

.quick-metric:hover {
  transform: translateY(-2px);
  background: rgba(20, 184, 166, 0.16);
}

.quick-metric strong {
  display: block;
  font-size: 22px;
  font-weight: 800;
  color: #0f766e;
  line-height: 1.2;
}

.quick-metric span {
  font-size: 12px;
  color: #475569;
}

.panel-card {
  padding: 24px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.panel-head h3 {
  margin: 0 0 4px;
  font-size: 17px;
  color: #0f172a;
}

.panel-head p {
  font-size: 13px;
}

.accent-number {
  color: #0f766e;
  font-size: 16px;
}
</style>
