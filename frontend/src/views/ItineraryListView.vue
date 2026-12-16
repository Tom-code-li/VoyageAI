<script setup>
import { Calendar, Delete, Location, Plus, Search, View } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import api from '@/services/api'
import { useAuthStore } from '@/stores/auth'

const router = useRouter()
const authStore = useAuthStore()
const loading = ref(false)
const records = ref([])
const keyword = ref('')
const selectedCity = ref('')

const cities = computed(() => {
  const set = new Set()
  records.value.forEach((item) => {
    if (item.city) set.add(item.city)
  })
  return Array.from(set)
})

const filteredRecords = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return records.value.filter((item) => {
    if (selectedCity.value && item.city !== selectedCity.value) {
      return false
    }
    if (!kw) return true
    return (
      (item.title || '').toLowerCase().includes(kw) ||
      (item.city || '').toLowerCase().includes(kw) ||
      (item.routeSummary || '').toLowerCase().includes(kw)
    )
  })
})

function formatDate(raw) {
  if (!raw) return '刚刚'
  return raw.replace('T', ' ').slice(0, 16)
}

async function loadData() {
  loading.value = true
  try {
    records.value = await api.get(`/itinerary/user/${authStore.user.id}`)
  } finally {
    loading.value = false
  }
}

async function removeItinerary(item) {
  await ElMessageBox.confirm(`确认删除「${item.title}」吗？删除后将同步移除行程明细。`, '删除行程', {
    type: 'warning',
    confirmButtonText: '确认删除',
    cancelButtonText: '取消',
  })
  await api.delete(`/itinerary/${item.id}`)
  ElMessage.success('行程已删除')
  loadData()
}

function resetFilters() {
  keyword.value = ''
  selectedCity.value = ''
}

onMounted(loadData)
</script>

<template>
  <div class="page-shell">
    <section class="list-toolbar glass-card">
      <div class="toolbar-main">
        <div class="toolbar-stats">
          <span class="stat-pill">已保存 <strong>{{ records.length }}</strong> 份行程</span>
          <span v-if="cities.length" class="stat-pill is-soft">覆盖 <strong>{{ cities.length }}</strong> 座城市</span>
        </div>

        <div class="toolbar-actions">
          <el-input
            v-if="records.length"
            v-model="keyword"
            placeholder="搜索标题、城市或路线摘要..."
            clearable
            :prefix-icon="Search"
            class="search-input"
          />
          <el-button type="primary" :icon="Plus" @click="router.push('/planner')">
            智能规划新行程
          </el-button>
        </div>
      </div>

      <div v-if="cities.length > 1" class="city-filter-row">
        <button
          type="button"
          class="filter-chip"
          :class="{ active: !selectedCity }"
          @click="selectedCity = ''"
        >
          全部城市
        </button>
        <button
          v-for="city in cities"
          :key="city"
          type="button"
          class="filter-chip"
          :class="{ active: selectedCity === city }"
          @click="selectedCity = city"
        >
          {{ city }}
        </button>
      </div>
    </section>

    <section v-if="loading" class="itinerary-grid">
      <div v-for="n in 3" :key="n" class="glass-card skeleton-card">
        <el-skeleton animated>
          <template #template>
            <el-skeleton-item variant="image" style="width: 100%; height: 186px" />
            <div style="padding: 18px; display: grid; gap: 10px">
              <el-skeleton-item variant="h3" style="width: 65%" />
              <el-skeleton-item variant="text" />
              <el-skeleton-item variant="text" style="width: 80%" />
            </div>
          </template>
        </el-skeleton>
      </div>
    </section>

    <section v-else-if="filteredRecords.length" class="itinerary-grid">
      <article
        v-for="item in filteredRecords"
        :key="item.id"
        class="itinerary-card glass-card hover-lift"
      >
        <div class="card-cover" @click="router.push(`/itineraries/${item.id}`)">
          <img v-if="item.coverImageUrl" :src="item.coverImageUrl" :alt="item.title" loading="lazy" />
          <div v-else class="card-cover-fallback">
            <span class="cover-city-watermark">{{ item.city || '旅行' }}</span>
            <span class="cover-sub-label">VoyageAI 专属行程</span>
          </div>

          <div class="cover-top-tags">
            <span class="cover-pill">
              <el-icon><Location /></el-icon>
              {{ item.city }}
            </span>
            <span class="cover-pill is-accent">
              {{ item.totalDays || 1 }} 天 · {{ item.attractionCount || 0 }} 景点
            </span>
          </div>
        </div>

        <div class="card-body">
          <h3 class="card-title" @click="router.push(`/itineraries/${item.id}`)">{{ item.title }}</h3>
          <p class="card-summary">
            {{ item.routeSummary || '行程已妥善保存，进入详情可查看每天的路线地图、打卡顺序与景点攻略。' }}
          </p>

          <div class="card-meta">
            <span class="meta-time">
              <el-icon><Calendar /></el-icon>
              {{ formatDate(item.createTime) }}
            </span>
          </div>

          <div class="card-footer">
            <el-button type="primary" :icon="View" style="flex: 1" @click="router.push(`/itineraries/${item.id}`)">
              查看行程详情
            </el-button>
            <el-button type="danger" plain :icon="Delete" @click="removeItinerary(item)">
              删除
            </el-button>
          </div>
        </div>
      </article>
    </section>

    <section v-else-if="records.length" class="glass-card empty-panel">
      <el-empty description="没有找到符合条件的行程">
        <el-button type="primary" plain @click="resetFilters">清空筛选条件</el-button>
      </el-empty>
    </section>

    <section v-else class="glass-card empty-panel">
      <el-empty description="还没有保存过行程，让 AI 为你规划第一趟旅程吧">
        <el-button type="primary" :icon="Plus" @click="router.push('/planner')">
          立即开始智能规划
        </el-button>
      </el-empty>
    </section>
  </div>
</template>

<style scoped>
.list-toolbar {
  padding: 16px 20px;
  display: grid;
  gap: 12px;
}

.toolbar-main {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
}

.toolbar-stats {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.stat-pill {
  padding: 6px 12px;
  border-radius: 999px;
  background: rgba(20, 184, 166, 0.1);
  color: #0f766e;
  font-size: 13px;
}

.stat-pill.is-soft {
  background: #f1f5f9;
  color: #475569;
}

.toolbar-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.search-input {
  width: 240px;
}

.city-filter-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding-top: 4px;
  border-top: 1px solid rgba(148, 163, 184, 0.14);
}

.filter-chip {
  height: 28px;
  padding: 0 12px;
  border-radius: 999px;
  border: 1px solid rgba(15, 118, 110, 0.16);
  background: #ffffff;
  color: #475569;
  font-size: 12.5px;
  cursor: pointer;
  transition: all 0.18s ease;
}

.filter-chip:hover {
  border-color: #14b8a6;
  color: #0f766e;
}

.filter-chip.active {
  border-color: #14b8a6;
  background: linear-gradient(135deg, #14b8a6, #0f766e);
  color: #ffffff;
}

.itinerary-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(320px, 1fr));
  gap: 20px;
}

.skeleton-card {
  overflow: hidden;
}

.itinerary-card {
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.card-cover {
  position: relative;
  aspect-ratio: 16 / 9;
  overflow: hidden;
  cursor: pointer;
  background: linear-gradient(135deg, #0f766e 0%, #14b8a6 62%, #5eead4 100%);
}

.card-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
  transition: transform 0.36s ease;
}

.itinerary-card:hover .card-cover img {
  transform: scale(1.05);
}

.card-cover-fallback {
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  color: #ffffff;
  background:
    radial-gradient(circle at 20% 20%, rgba(255, 255, 255, 0.22), transparent 50%),
    linear-gradient(135deg, #0f766e 0%, #14b8a6 65%, #2dd4bf 100%);
}

.cover-city-watermark {
  font-size: 32px;
  font-weight: 800;
  letter-spacing: 0.08em;
}

.cover-sub-label {
  font-size: 12px;
  opacity: 0.85;
}

.cover-top-tags {
  position: absolute;
  inset: 12px 12px auto 12px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.cover-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 10px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.56);
  backdrop-filter: blur(8px);
  color: #ffffff;
  font-size: 12px;
  font-weight: 500;
}

.cover-pill.is-accent {
  background: rgba(15, 118, 110, 0.86);
}

.card-body {
  padding: 18px 20px 20px;
  display: flex;
  flex-direction: column;
  flex: 1;
  gap: 10px;
}

.card-title {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  color: #0f172a;
  line-height: 1.35;
  cursor: pointer;
  transition: color 0.16s ease;
}

.card-title:hover {
  color: #0f766e;
}

.card-summary {
  font-size: 13.5px;
  line-height: 1.68;
  color: #64748b;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  min-height: 45px;
  flex: 1;
}

.card-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-top: 8px;
  border-top: 1px solid rgba(148, 163, 184, 0.16);
}

.meta-time {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  color: #64748b;
}

.card-footer {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 2px;
}

@media (max-width: 640px) {
  .search-input {
    width: 100%;
  }

  .toolbar-actions {
    width: 100%;
  }
}
</style>
