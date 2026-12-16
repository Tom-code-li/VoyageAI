<script setup>
import { Location, Search } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import api from '@/services/api'
import { useAuthStore } from '@/stores/auth'
import { loadAmap } from '@/utils/amap'

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const loading = ref(false)
const locating = ref(false)
const formRef = ref(null)
const mapContainer = ref(null)
const mapReady = ref(false)
let mapInstance = null
let pickerMarker = null

const form = reactive({
  id: '',
  city: '',
  name: '',
  description: '',
  imageUrl: '',
  suggestedHours: 2,
  longitude: '',
  latitude: '',
})

const validateCoordinate = (min, max, label) => (_, value, callback) => {
  if (value === '' || value === null || value === undefined) {
    callback()
    return
  }
  const num = Number(value)
  if (Number.isNaN(num) || num < min || num > max) {
    callback(new Error(`${label}需在 ${min} 到 ${max} 之间`))
    return
  }
  callback()
}

const validateUrl = (_, value, callback) => {
  if (!value || !`${value}`.trim()) {
    callback()
    return
  }
  if (!/^https?:\/\/.+/i.test(`${value}`.trim())) {
    callback(new Error('图片 URL 需以 http:// 或 https:// 开头'))
    return
  }
  callback()
}

const rules = {
  city: [{ required: true, message: '请输入所属城市', trigger: 'blur' }],
  name: [{ required: true, message: '请输入景点名称', trigger: 'blur' }],
  longitude: [{ validator: validateCoordinate(-180, 180, '经度'), trigger: 'blur' }],
  latitude: [{ validator: validateCoordinate(-90, 90, '纬度'), trigger: 'blur' }],
  imageUrl: [{ validator: validateUrl, trigger: 'blur' }],
}

function getValidCoords() {
  if (form.longitude === '' || form.latitude === '' || form.longitude == null || form.latitude == null) {
    return null
  }
  const lng = Number(form.longitude)
  const lat = Number(form.latitude)
  if (Number.isNaN(lng) || Number.isNaN(lat) || lng < -180 || lng > 180 || lat < -90 || lat > 90) {
    return null
  }
  return [lng, lat]
}

function syncMarkerToFormCoords(recenter = false) {
  if (!mapReady.value || !mapInstance || !window.AMap) {
    return
  }
  const coords = getValidCoords()
  if (!coords) {
    if (pickerMarker) {
      mapInstance.remove(pickerMarker)
      pickerMarker = null
    }
    return
  }
  if (!pickerMarker) {
    pickerMarker = new window.AMap.Marker({
      position: coords,
      draggable: true,
      title: form.name || '景点位置',
    })
    pickerMarker.on('dragend', (event) => {
      const lnglat = event?.lnglat
      if (lnglat) {
        form.longitude = Number(lnglat.getLng()).toFixed(6)
        form.latitude = Number(lnglat.getLat()).toFixed(6)
      }
    })
    mapInstance.add(pickerMarker)
  } else {
    pickerMarker.setPosition(coords)
  }
  if (recenter) {
    mapInstance.setZoomAndCenter(14, coords)
  }
}

async function initPickerMap() {
  if (mapInstance || !mapContainer.value) {
    return
  }
  const AMap = await loadAmap({ silent: true })
  if (!AMap || !mapContainer.value) {
    return
  }
  const coords = getValidCoords()
  mapInstance = new AMap.Map(mapContainer.value, {
    viewMode: '2D',
    zoom: coords ? 14 : 11,
    center: coords || [116.397428, 39.90923],
    mapStyle: 'amap://styles/whitesmoke',
  })
  mapInstance.addControl(new AMap.Scale())
  mapInstance.addControl(new AMap.ToolBar({ position: 'RB' }))
  mapInstance.on('click', (event) => {
    const lnglat = event?.lnglat
    if (!lnglat) {
      return
    }
    form.longitude = Number(lnglat.getLng()).toFixed(6)
    form.latitude = Number(lnglat.getLat()).toFixed(6)
    syncMarkerToFormCoords(false)
  })
  mapReady.value = true
  syncMarkerToFormCoords(true)
}

async function autoFillFromAmap() {
  if (!form.name.trim()) {
    ElMessage.warning('请先填写景点名称')
    return
  }
  locating.value = true
  try {
    const candidates = await api.get('/attraction/search', {
      params: {
        city: form.city.trim() || undefined,
        keyword: form.name.trim(),
        limit: 5,
      },
    })
    const matched = (candidates || []).find((c) => c.source === 'AMAP' && c.longitude != null && c.latitude != null)
      || (candidates || []).find((c) => c.longitude != null && c.latitude != null)
    if (!matched) {
      ElMessage.warning('未在高德 POI 中查到坐标，请检查 Web Service Key 或在右侧地图点击选点')
      return
    }
    form.longitude = Number(matched.longitude).toFixed(6)
    form.latitude = Number(matched.latitude).toFixed(6)
    if (!form.imageUrl && matched.imageUrl) {
      form.imageUrl = matched.imageUrl
    }
    syncMarkerToFormCoords(true)
    ElMessage.success(`已匹配「${matched.name}」的坐标信息`)
  } finally {
    locating.value = false
  }
}

async function loadDetail() {
  if (!route.params.id) {
    return
  }
  loading.value = true
  try {
    const data = await api.get(`/attraction/${route.params.id}`)
    form.id = data.id
    form.city = data.city || ''
    form.name = data.name || ''
    form.description = data.description || ''
    form.imageUrl = data.imageUrl || ''
    form.suggestedHours = data.playTime || 2
    form.longitude = data.longitude != null ? String(data.longitude) : ''
    form.latitude = data.latitude != null ? String(data.latitude) : ''
    await nextTick()
    await initPickerMap()
    syncMarkerToFormCoords(true)
  } finally {
    loading.value = false
  }
}

async function saveAttraction() {
  if (formRef.value) {
    const valid = await formRef.value.validate().catch(() => false)
    if (!valid) {
      return
    }
  }
  loading.value = true
  try {
    await api.put('/attraction', {
      id: form.id,
      city: form.city.trim(),
      name: form.name.trim(),
      description: form.description,
      imageUrl: form.imageUrl.trim(),
      suggestedHours: form.suggestedHours,
      longitude: form.longitude !== '' ? Number(form.longitude) : null,
      latitude: form.latitude !== '' ? Number(form.latitude) : null,
      operatorUserId: authStore.user?.id,
    })
    ElMessage.success('景点信息已保存')
    router.push('/attractions')
  } finally {
    loading.value = false
  }
}

watch(
  () => [form.longitude, form.latitude],
  () => {
    syncMarkerToFormCoords(false)
  },
)

onMounted(loadDetail)

onBeforeUnmount(() => {
  if (mapInstance) {
    mapInstance.destroy()
    mapInstance = null
    pickerMarker = null
  }
})
</script>

<template>
  <div class="page-shell" v-loading="loading">
    <section class="page-hero">
      <h1>基础图鉴管理（管理员控制台）</h1>
      <p>管理员对 AI 生成和本地沉淀的公共景点数据进行人工修正，并支持地图点击选点与坐标校对。</p>
    </section>

    <section class="glass-card" style="padding: 24px">
      <el-empty v-if="!route.params.id" description="请从景点广场选择一个景点进行编辑">
        <el-button type="primary" @click="router.push('/attractions')">返回景点广场</el-button>
      </el-empty>

      <div v-else class="edit-layout">
        <el-form ref="formRef" :model="form" :rules="rules" label-position="top" class="editor-grid">
          <div class="form-grid">
            <el-form-item label="景点 ID">
              <el-input v-model="form.id" disabled />
            </el-form-item>
            <el-form-item label="所属城市" prop="city">
              <el-input v-model="form.city" placeholder="请输入城市" />
            </el-form-item>
          </div>
          <el-form-item label="景点名称" prop="name">
            <el-input v-model="form.name" placeholder="请输入景点名称" />
          </el-form-item>
          <div class="form-grid">
            <el-form-item label="经度（Longitude）" prop="longitude">
              <el-input v-model="form.longitude" placeholder="例如：116.397477" clearable />
            </el-form-item>
            <el-form-item label="纬度（Latitude）" prop="latitude">
              <el-input v-model="form.latitude" placeholder="例如：39.908692" clearable />
            </el-form-item>
          </div>
          <div class="coord-helper-bar">
            <el-button size="small" type="primary" plain :icon="Search" :loading="locating" @click="autoFillFromAmap">
              按名称从高德补全坐标与图片
            </el-button>
            <span class="muted">也可以直接在右侧地图上点击或拖拽标记微调坐标</span>
          </div>
          <el-form-item label="景点图片 URL" prop="imageUrl">
            <el-input v-model="form.imageUrl" placeholder="请输入以 http:// 或 https:// 开头的图片 URL" clearable />
          </el-form-item>
          <el-form-item label="建议游玩时长（小时）">
            <el-input-number v-model="form.suggestedHours" :min="0.5" :step="0.5" :max="12" />
          </el-form-item>
          <el-form-item label="景点简介">
            <el-input v-model="form.description" type="textarea" :rows="5" placeholder="请输入更准确、更完整的景点介绍" />
          </el-form-item>
          <div class="inline-actions">
            <el-button type="primary" @click="saveAttraction">保存修改</el-button>
            <el-button @click="router.push('/attractions')">返回</el-button>
          </div>
        </el-form>

        <div class="picker-panel">
          <div class="picker-header">
            <h4>
              <el-icon><Location /></el-icon>
              地图点击选点
            </h4>
            <p class="muted">点击地图任意位置落点，或拖拽图标精确调整经纬度。</p>
          </div>
          <div ref="mapContainer" class="picker-map">
            <div v-if="!mapReady" class="picker-placeholder">
              配置高德 JS Key 与安全密钥后可启用交互式地图选点，也可在左侧直接手动输入经纬度。
            </div>
          </div>
          <div v-if="form.imageUrl" class="image-preview-box">
            <span class="muted">封面图预览</span>
            <img :src="form.imageUrl" :alt="form.name" class="preview-thumb" />
          </div>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.edit-layout {
  display: grid;
  grid-template-columns: minmax(360px, 1.1fr) minmax(320px, 0.9fr);
  gap: 24px;
  align-items: start;
}

.coord-helper-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 12px;
  font-size: 12px;
}

.picker-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.picker-header h4 {
  margin: 0 0 6px;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: #0f172a;
}

.picker-header p {
  margin: 0;
  font-size: 13px;
}

.picker-map {
  position: relative;
  width: 100%;
  height: 360px;
  border-radius: 12px;
  overflow: hidden;
  border: 1px solid rgba(20, 184, 166, 0.2);
  background: rgba(240, 253, 250, 0.6);
}

.picker-placeholder {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  padding: 20px;
  text-align: center;
  color: #64748b;
  font-size: 13px;
}

.image-preview-box {
  display: grid;
  gap: 6px;
  font-size: 12px;
}

.preview-thumb {
  width: 100%;
  height: 150px;
  object-fit: cover;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.2);
}

@media (max-width: 1080px) {
  .edit-layout {
    grid-template-columns: 1fr;
  }
}
</style>
