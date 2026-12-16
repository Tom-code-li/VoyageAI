<script setup>
import { ArrowRight, Clock, Location, Search, Star } from '@element-plus/icons-vue'
import { reactive, ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useRouter } from 'vue-router'
import api from '@/services/api'
import BaikeDrawer from '@/components/BaikeDrawer.vue'
import { useBaikeDrawer } from '@/composables/useBaikeDrawer'
import { useAuthStore } from '@/stores/auth'

const router = useRouter()
const authStore = useAuthStore()
const { baikeVisible, baikeTitle, baikeUrl, amapUrl, guideLoading, guideData, openBaikeDetail } = useBaikeDrawer()
const loading = ref(false)
const carouselLoading = ref(false)
const total = ref(0)
const records = ref([])
const hotCities = ref([])
const createVisible = ref(false)
const createLoading = ref(false)
const carouselCards = ref([])
const createFormRef = ref(null)

const createForm = reactive({
  city: '',
  name: '',
  description: '',
  imageUrl: '',
  suggestedHours: 2,
  longitude: '',
  latitude: '',
})
const createRules = {
  city: [{ required: true, message: '请输入所属城市', trigger: 'blur' }],
  name: [{ required: true, message: '请输入景点名称', trigger: 'blur' }],
}

const query = reactive({
  current: 1,
  size: 8,
  keyword: '',
  city: '',
})

async function loadData() {
  loading.value = true
  try {
    const data = await api.get('/attraction/page', { params: query })
    records.value = data.records || []
    total.value = data.total || 0
  } finally {
    loading.value = false
  }
}

async function loadCarousel() {
  carouselLoading.value = true
  try {
    const data = await api.get('/attraction/top', { params: { limit: 3 } })
    carouselCards.value = (data || []).map((item) => ({
      ...item,
      title: item.name,
      desc: item.description || `${item.city} 的热门景点，当前引用热度较高，适合优先了解并加入行程安排。`,
      image: item.imageUrl || '',
      referenceCount: item.referenceCount || 0,
    }))
  } finally {
    carouselLoading.value = false
  }
}

async function loadHotCities() {
  try {
    const data = await api.get('/attraction/cityDistribution')
    hotCities.value = (data || []).slice(0, 8)
  } catch {
    hotCities.value = []
  }
}

function handleSearch() {
  query.current = 1
  loadData()
}

function selectCityChip(city) {
  query.city = city
  query.current = 1
  loadData()
}

function resetQuery() {
  query.current = 1
  query.keyword = ''
  query.city = ''
  loadData()
}

function openDetail(row) {
  if (authStore.isAdmin) {
    router.push(`/attractions/edit/${row.id}`)
    return
  }
  openBaikeDetail(row?.name, row?.city, row)
}

function openCreateDialog() {
  createForm.city = query.city || ''
  createForm.name = ''
  createForm.description = ''
  createForm.imageUrl = ''
  createForm.suggestedHours = 2
  createForm.longitude = ''
  createForm.latitude = ''
  createVisible.value = true
}

async function createAttraction() {
  if (createFormRef.value) {
    const valid = await createFormRef.value.validate().catch(() => false)
    if (!valid) {
      return
    }
  }
  createLoading.value = true
  try {
    await api.post('/attraction', {
      city: createForm.city.trim(),
      name: createForm.name.trim(),
      description: createForm.description,
      imageUrl: createForm.imageUrl,
      suggestedHours: createForm.suggestedHours,
      longitude: createForm.longitude !== '' ? Number(createForm.longitude) : null,
      latitude: createForm.latitude !== '' ? Number(createForm.latitude) : null,
      operatorUserId: authStore.user?.id,
    })
    ElMessage.success('景点已添加')
    createVisible.value = false
    query.current = 1
    loadCarousel()
    loadHotCities()
    loadData()
  } finally {
    createLoading.value = false
  }
}

async function removeAttraction(row) {
  await ElMessageBox.confirm(`确认删除「${row.name}」吗？删除后不可恢复。`, '删除景点', {
    type: 'warning',
  })
  await api.delete(`/attraction/${row.id}`, {
    params: { operatorUserId: authStore.user?.id },
  })
  ElMessage.success('景点已删除')
  loadCarousel()
  loadHotCities()
  loadData()
}

onMounted(() => {
  loadCarousel()
  loadData()
  if (!authStore.isAdmin) {
    loadHotCities()
  }
})
</script>

<template>
  <div class="page-shell">
    <!-- 管理员端保持原样 -->
    <template v-if="authStore.isAdmin">
      <section class="page-hero">
        <h1>基础图鉴管理</h1>
        <p>管理员可维护公共景点图鉴，修正 AI 沉淀内容。</p>
      </section>

      <section class="glass-card" style="padding: 10px" v-loading="carouselLoading">
        <el-carousel v-if="carouselCards.length" height="220px" indicator-position="outside">
          <el-carousel-item v-for="(item, index) in carouselCards" :key="item.id">
            <div class="plaza-carousel-card" :style="{ backgroundImage: `linear-gradient(90deg, rgba(15, 118, 110, 0.86), rgba(20, 184, 166, 0.28)), url(${item.image})` }">
              <el-tag effect="dark" type="success">{{ item.city }}</el-tag>
              <h2>{{ item.title }}</h2>
              <p>{{ item.desc }}</p>
              <span class="carousel-rank">当前引用第 {{ index + 1 }} 名 · {{ item.referenceCount }} 次</span>
            </div>
          </el-carousel-item>
        </el-carousel>
        <el-empty v-else description="暂无可展示的热门景点" />
      </section>

      <section class="glass-card" style="padding: 24px">
        <div class="form-grid">
          <el-input v-model="query.keyword" placeholder="按景点名称模糊搜索" clearable @keyup.enter="handleSearch" />
          <el-input v-model="query.city" placeholder="按城市筛选，例如：北京" clearable @keyup.enter="handleSearch" />
        </div>
        <div class="inline-actions" style="margin-top: 16px">
          <el-button type="primary" @click="handleSearch">查询</el-button>
          <el-button @click="resetQuery">重置</el-button>
          <el-button plain type="primary" @click="openCreateDialog">添加景点</el-button>
        </div>
      </section>

      <section class="glass-card" style="padding: 10px 10px 16px" v-loading="loading">
        <el-table :data="records" style="width: 100%">
          <el-table-column prop="id" label="ID" width="80" />
          <el-table-column prop="name" label="景点名称" min-width="180" />
          <el-table-column prop="city" label="城市" width="130" />
          <el-table-column prop="referenceCount" label="引用次数" width="110" />
          <el-table-column label="建议时长" width="120">
            <template #default="{ row }">
              {{ row.playTime || 2 }} 小时
            </template>
          </el-table-column>
          <el-table-column prop="description" label="简介" min-width="320" show-overflow-tooltip />
          <el-table-column label="操作" width="180" fixed="right">
            <template #default="{ row }">
              <el-button text type="primary" @click="openDetail(row)">完善</el-button>
              <el-button text type="danger" @click="removeAttraction(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>

        <div style="display: flex; justify-content: flex-end; margin-top: 16px">
          <el-pagination
            v-model:current-page="query.current"
            v-model:page-size="query.size"
            layout="prev, pager, next, total"
            :total="total"
            @current-change="loadData"
          />
        </div>
      </section>

      <el-dialog v-model="createVisible" title="添加景点" width="640px">
        <el-form ref="createFormRef" :model="createForm" :rules="createRules" label-position="top" class="editor-grid">
          <div class="form-grid">
            <el-form-item label="所属城市" prop="city">
              <el-input v-model="createForm.city" placeholder="请输入城市" />
            </el-form-item>
            <el-form-item label="景点名称" prop="name">
              <el-input v-model="createForm.name" placeholder="请输入景点名称" />
            </el-form-item>
          </div>
          <div class="form-grid">
            <el-form-item label="经度（可选）">
              <el-input v-model="createForm.longitude" placeholder="例如：116.397477" />
            </el-form-item>
            <el-form-item label="纬度（可选）">
              <el-input v-model="createForm.latitude" placeholder="例如：39.908692" />
            </el-form-item>
          </div>
          <el-form-item label="建议游玩时长（小时）">
            <el-input-number v-model="createForm.suggestedHours" :min="0.5" :step="0.5" :max="12" />
          </el-form-item>
          <el-form-item label="景点简介">
            <el-input v-model="createForm.description" type="textarea" :rows="4" placeholder="请输入景点简介" />
          </el-form-item>
          <el-form-item label="景点图片 URL">
            <el-input v-model="createForm.imageUrl" placeholder="请输入图片 URL" />
          </el-form-item>
        </el-form>
        <template #footer>
          <div class="inline-actions" style="justify-content: flex-end">
            <el-button @click="createVisible = false">取消</el-button>
            <el-button type="primary" :loading="createLoading" @click="createAttraction">保存</el-button>
          </div>
        </template>
      </el-dialog>
    </template>

    <!-- 客户端旅行图鉴广场视图 -->
    <template v-else>
      <section class="client-spotlight glass-card" v-loading="carouselLoading">
        <el-carousel v-if="carouselCards.length" height="248px" indicator-position="outside" :interval="5000">
          <el-carousel-item v-for="(item, index) in carouselCards" :key="item.id">
            <div
              class="spotlight-slide"
              :style="item.image
                ? { backgroundImage: `linear-gradient(100deg, rgba(15, 23, 42, 0.78) 0%, rgba(15, 118, 110, 0.52) 52%, rgba(20, 184, 166, 0.16) 100%), url(${item.image})` }
                : {}"
              @click="openDetail(item)"
            >
              <div class="spotlight-badges">
                <span class="rank-pill">HOT TOP {{ index + 1 }}</span>
                <span class="city-glass-pill">
                  <el-icon><Location /></el-icon>
                  {{ item.city }}
                </span>
                <span class="heat-glass-pill">
                  <el-icon><Star /></el-icon>
                  已被规划 {{ item.referenceCount }} 次
                </span>
              </div>
              <h2>{{ item.title }}</h2>
              <p>{{ item.desc }}</p>
              <div class="spotlight-cta">
                <span>探索景点攻略与实用贴士</span>
                <el-icon><ArrowRight /></el-icon>
              </div>
            </div>
          </el-carousel-item>
        </el-carousel>
        <el-empty v-else description="暂无可展示的热门景点" />
      </section>

      <section class="client-filter-bar glass-card">
        <div class="filter-inputs">
          <el-input
            v-model="query.keyword"
            placeholder="搜索你想去的景点，例如：故宫、西湖、宽窄巷子..."
            clearable
            :prefix-icon="Search"
            @keyup.enter="handleSearch"
            @clear="handleSearch"
          />
          <el-input
            v-model="query.city"
            placeholder="按城市筛选"
            clearable
            class="city-input"
            @keyup.enter="handleSearch"
            @clear="handleSearch"
          />
          <el-button type="primary" :icon="Search" @click="handleSearch">搜索</el-button>
          <el-button v-if="query.keyword || query.city" @click="resetQuery">重置</el-button>
        </div>

        <div v-if="hotCities.length" class="city-chips-row">
          <span class="chips-label">热门目的地：</span>
          <button
            type="button"
            class="city-chip"
            :class="{ active: !query.city }"
            @click="selectCityChip('')"
          >
            全部
          </button>
          <button
            v-for="cityItem in hotCities"
            :key="cityItem.name"
            type="button"
            class="city-chip"
            :class="{ active: query.city === cityItem.name }"
            @click="selectCityChip(cityItem.name)"
          >
            <span>{{ cityItem.name }}</span>
            <em>{{ cityItem.value }}</em>
          </button>
        </div>
      </section>

      <section v-if="loading" class="plaza-card-grid">
        <div v-for="n in 8" :key="n" class="glass-card skeleton-card">
          <el-skeleton animated>
            <template #template>
              <el-skeleton-item variant="image" style="width: 100%; height: 170px" />
              <div style="padding: 16px; display: grid; gap: 10px">
                <el-skeleton-item variant="h3" style="width: 58%" />
                <el-skeleton-item variant="text" />
                <el-skeleton-item variant="text" style="width: 78%" />
              </div>
            </template>
          </el-skeleton>
        </div>
      </section>

      <section v-else-if="records.length" class="plaza-card-grid">
        <article
          v-for="item in records"
          :key="item.id"
          class="spot-card glass-card hover-lift"
          @click="openDetail(item)"
        >
          <div class="spot-cover">
            <img v-if="item.imageUrl" :src="item.imageUrl" :alt="item.name" loading="lazy" />
            <div v-else class="spot-cover-fallback">
              <span class="fallback-glyph">{{ item.name?.slice(0, 1) || '景' }}</span>
              <span class="fallback-city">{{ item.city }}</span>
            </div>
            <div class="spot-cover-overlay">
              <span class="cover-city-tag">
                <el-icon><Location /></el-icon>
                {{ item.city }}
              </span>
              <span class="cover-heat-tag">
                <el-icon><Star /></el-icon>
                {{ item.referenceCount || 0 }}
              </span>
            </div>
          </div>

          <div class="spot-body">
            <h3>{{ item.name }}</h3>
            <p>{{ item.description || `${item.city} 精选打卡地，点击查看高德实景信息与 AI 游玩攻略。` }}</p>
            <div class="spot-footer">
              <span class="spot-duration">
                <el-icon><Clock /></el-icon>
                建议 {{ item.playTime || 2 }} 小时
              </span>
              <span class="spot-more">
                查看攻略
                <el-icon><ArrowRight /></el-icon>
              </span>
            </div>
          </div>
        </article>
      </section>

      <section v-else class="glass-card empty-panel">
        <el-empty description="没有找到匹配的景点，试试切换城市或清空关键词吧">
          <el-button type="primary" @click="resetQuery">查看全部景点</el-button>
        </el-empty>
      </section>

      <div v-if="total > query.size" class="plaza-pagination">
        <el-pagination
          v-model:current-page="query.current"
          v-model:page-size="query.size"
          background
          layout="prev, pager, next, total"
          :total="total"
          @current-change="loadData"
        />
      </div>
    </template>

    <BaikeDrawer
      v-model="baikeVisible"
      :title="baikeTitle"
      :url="baikeUrl"
      :amap-url="amapUrl"
      :loading="guideLoading"
      :guide="guideData"
    />
  </div>
</template>

<style scoped>
/* 管理员端保留轮播样式 */
.plaza-carousel-card {
  height: 100%;
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 10px;
  padding: 28px;
  border-radius: 14px;
  background-size: cover;
  background-position: center;
  color: #fff;
  overflow: hidden;
}

.plaza-carousel-card h2 {
  margin: 0;
  font-size: 28px;
  letter-spacing: -0.02em;
}

.plaza-carousel-card p {
  max-width: 520px;
  margin: 0;
  line-height: 1.7;
  color: rgba(255, 255, 255, 0.86);
}

.carousel-rank {
  margin-top: 8px;
  font-size: 13px;
  color: rgba(255, 255, 255, 0.92);
}

/* 客户端精选轮播 */
.client-spotlight {
  padding: 12px 12px 6px;
}

.spotlight-slide {
  height: 100%;
  border-radius: 14px;
  padding: 28px 34px;
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 12px;
  color: #ffffff;
  background: linear-gradient(125deg, #0f766e 0%, #14b8a6 60%, #2dd4bf 100%);
  background-size: cover;
  background-position: center;
  cursor: pointer;
  overflow: hidden;
}

.spotlight-badges {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.rank-pill {
  padding: 4px 11px;
  border-radius: 999px;
  background: linear-gradient(135deg, #f59e0b, #ea580c);
  color: #fff;
  font-size: 11.5px;
  font-weight: 700;
  letter-spacing: 0.04em;
}

.city-glass-pill,
.heat-glass-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 11px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.18);
  backdrop-filter: blur(8px);
  color: #ffffff;
  font-size: 12px;
  font-weight: 500;
}

.spotlight-slide h2 {
  margin: 0;
  font-size: 30px;
  font-weight: 800;
  letter-spacing: -0.02em;
}

.spotlight-slide p {
  max-width: 580px;
  font-size: 14px;
  line-height: 1.7;
  color: rgba(255, 255, 255, 0.9);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.spotlight-cta {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  width: fit-content;
  margin-top: 2px;
  padding: 6px 14px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.94);
  color: #0f766e;
  font-size: 12.5px;
  font-weight: 700;
  transition: transform 0.2s ease;
}

.spotlight-slide:hover .spotlight-cta {
  transform: translateX(4px);
}

/* 客户端筛选栏 */
.client-filter-bar {
  padding: 16px 20px;
  display: grid;
  gap: 14px;
}

.filter-inputs {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.filter-inputs > :first-child {
  flex: 1;
  min-width: 240px;
}

.city-input {
  width: 170px;
}

.city-chips-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.chips-label {
  font-size: 12.5px;
  color: #64748b;
  font-weight: 500;
}

.city-chip {
  height: 30px;
  padding: 0 12px;
  border: 1px solid rgba(15, 118, 110, 0.14);
  border-radius: 999px;
  background: #ffffff;
  color: #334155;
  font-size: 12.5px;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  transition: all 0.18s ease;
}

.city-chip:hover {
  border-color: #14b8a6;
  color: #0f766e;
}

.city-chip.active {
  border-color: #14b8a6;
  background: linear-gradient(135deg, #14b8a6, #0f766e);
  color: #ffffff;
}

.city-chip em {
  font-style: normal;
  font-size: 11px;
  opacity: 0.75;
}

/* 客户端卡片网格 */
.plaza-card-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(276px, 1fr));
  gap: 18px;
}

.skeleton-card {
  overflow: hidden;
}

.spot-card {
  overflow: hidden;
  display: flex;
  flex-direction: column;
  cursor: pointer;
}

.spot-cover {
  position: relative;
  aspect-ratio: 16 / 10;
  overflow: hidden;
  background: linear-gradient(135deg, #0f766e, #14b8a6);
}

.spot-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
  transition: transform 0.36s ease;
}

.spot-card:hover .spot-cover img {
  transform: scale(1.06);
}

.spot-cover-fallback {
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  background: linear-gradient(135deg, #0f766e 0%, #14b8a6 60%, #5eead4 100%);
  color: #ffffff;
}

.fallback-glyph {
  font-size: 40px;
  font-weight: 800;
  line-height: 1;
  opacity: 0.92;
}

.fallback-city {
  font-size: 12px;
  letter-spacing: 0.12em;
  opacity: 0.8;
}

.spot-cover-overlay {
  position: absolute;
  inset: 12px 12px auto 12px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  pointer-events: none;
}

.cover-city-tag,
.cover-heat-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 10px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.52);
  backdrop-filter: blur(8px);
  color: #ffffff;
  font-size: 12px;
  font-weight: 500;
}

.cover-heat-tag {
  color: #fde68a;
}

.spot-body {
  padding: 16px 18px 16px;
  display: flex;
  flex-direction: column;
  flex: 1;
  gap: 8px;
}

.spot-body h3 {
  margin: 0;
  font-size: 17px;
  font-weight: 700;
  color: #0f172a;
  line-height: 1.35;
}

.spot-body p {
  font-size: 13px;
  line-height: 1.65;
  color: #64748b;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  flex: 1;
}

.spot-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding-top: 10px;
  margin-top: 2px;
  border-top: 1px solid rgba(148, 163, 184, 0.16);
}

.spot-duration {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12.5px;
  color: #475569;
  font-weight: 500;
}

.spot-more {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12.5px;
  font-weight: 700;
  color: #0f766e;
  transition: transform 0.18s ease;
}

.spot-card:hover .spot-more {
  transform: translateX(3px);
}

.plaza-pagination {
  display: flex;
  justify-content: center;
  padding-top: 4px;
}

@media (max-width: 640px) {
  .spotlight-slide {
    padding: 20px;
  }

  .spotlight-slide h2 {
    font-size: 22px;
  }

  .city-input {
    width: 100%;
  }
}
</style>
