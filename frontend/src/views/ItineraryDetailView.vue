<script setup>
import {
  Aim,
  Back,
  Clock,
  CopyDocument,
  Delete,
  EditPen,
  Location,
} from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import api, { ROUTE_REQUEST_TIMEOUT } from '@/services/api'
import BaikeDrawer from '@/components/BaikeDrawer.vue'
import { useBaikeDrawer } from '@/composables/useBaikeDrawer'
import { usePlannerStore } from '@/stores/planner'
import { loadAmap } from '@/utils/amap'

const route = useRoute()
const router = useRouter()
const plannerStore = usePlannerStore()
const loading = ref(false)
const continuing = ref(false)
const detail = ref(null)

const {
  baikeVisible,
  baikeTitle,
  baikeUrl,
  amapUrl,
  guideLoading,
  guideData,
  openBaikeDetail,
} = useBaikeDrawer()

// 详情页高德地图预览状态
const mapContainer = ref(null)
const mapCardRef = ref(null)
const map = ref(null)
const mapReady = ref(false)
const markers = ref([])
const routeOverlays = ref([])
let infoWindow = null
const activeDayNumber = ref(null)
const highlightedDetailId = ref(null)
const routingMode = ref('driving')
const routingBusy = ref(false)
const liveRouteMeta = ref(null)

const routingModes = [
  { value: 'driving', label: '驾车' },
  { value: 'transit', label: '公交地铁' },
  { value: 'walking', label: '步行' },
  { value: 'bicycling', label: '骑行' },
]

const availableDays = computed(() => detail.value?.dailySchedules || [])
const activeDay = computed(() =>
  availableDays.value.find((day) => day.dayNumber === activeDayNumber.value) || availableDays.value[0] || null,
)
const totalAttractions = computed(() =>
  availableDays.value.reduce((sum, day) => sum + (day.attractions?.length || 0), 0),
)
const totalHours = computed(() => {
  const sum = availableDays.value.reduce(
    (acc, day) =>
      acc + (day.attractions || []).reduce((daySum, item) => daySum + Number(item.suggestedHours || 2), 0),
    0,
  )
  return Number.isInteger(sum) ? sum : sum.toFixed(1)
})

function escapeHtml(text) {
  return String(text || '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

async function loadData() {
  loading.value = true
  try {
    detail.value = await api.get(`/itinerary/${route.params.id}`)
    ensureActiveDay()
    await nextTick()
    if (!map.value && detail.value) {
      await initMap()
    } else {
      await renderMap()
    }
  } finally {
    loading.value = false
  }
}

function ensureActiveDay() {
  if (!availableDays.value.length) {
    activeDayNumber.value = null
    return
  }
  const exists = availableDays.value.some((day) => day.dayNumber === activeDayNumber.value)
  if (!exists) {
    activeDayNumber.value = availableDays.value[0].dayNumber
  }
}

function toPlannerDraft(itineraryDetail) {
  return {
    title: itineraryDetail.title,
    destination: itineraryDetail.city,
    totalDays: itineraryDetail.totalDays || itineraryDetail.dailySchedules?.length || 1,
    dailySchedules: (itineraryDetail.dailySchedules || []).map((day) => ({
      dayNumber: day.dayNumber,
      routeSummary: day.routeSummary || '',
      routeDistance: day.routeDistance || '',
      routeDuration: day.routeDuration || '',
      attractions: (day.attractions || []).map((item, idx) => ({
        attractionId: item.attractionId,
        name: item.name,
        description: item.description,
        suggestedHours: item.suggestedHours || 2,
        sortOrder: item.sortOrder || idx + 1,
        longitude: item.longitude,
        latitude: item.latitude,
        imageUrl: item.imageUrl,
      })),
    })),
  }
}

async function copyItineraryText() {
  if (!detail.value) return
  const lines = [
    `【${detail.value.title}】`,
    `目的地：${detail.value.city} | 共 ${detail.value.totalDays} 天 · ${totalAttractions.value} 个景点`,
    '',
  ]
  for (const day of availableDays.value) {
    lines.push(`第 ${day.dayNumber} 天${day.routeDistance ? `（${day.routeDistance}${day.routeDuration ? ` / ${day.routeDuration}` : ''}）` : ''}`)
    if (day.routeSummary) {
      lines.push(`路线摘要：${day.routeSummary}`)
    }
    ;(day.attractions || []).forEach((item, idx) => {
      lines.push(`  ${idx + 1}. ${item.name}（建议 ${item.suggestedHours || 2} 小时）`)
      if (item.description) {
        lines.push(`     ${item.description}`)
      }
    })
    lines.push('')
  }
  const content = lines.join('\n').trim()
  try {
    await navigator.clipboard.writeText(content)
    ElMessage.success('行程纯文本已复制到剪贴板')
  } catch {
    ElMessage.warning('当前浏览器不支持自动复制，请手动选择复制')
  }
}

async function continueEditInPlanner() {
  if (!detail.value) {
    return
  }
  continuing.value = true
  try {
    let historyMessages = []
    try {
      historyMessages = await api.get(`/itinerary/${detail.value.id}/messages`)
    } catch {
      historyMessages = []
    }
    const messages = historyMessages?.length
      ? historyMessages
      : [
          {
            sender: 'BOT',
            content: `已为你载入行程「${detail.value.title}」，你可以继续通过对话修改、拖拽调整顺序或增删景点。`,
          },
        ]
    plannerStore.setSession(
      {
        itineraryId: detail.value.id,
        currentDraft: toPlannerDraft(detail.value),
        messages,
        aiFallback: false,
        fallbackReason: '',
        toolTraces: [],
      },
      {
        destination: detail.value.city,
        preference: '',
        mustVisit: [],
      },
    )
    ElMessage.success('已载入智能规划工作台，可继续修改')
    router.push('/planner')
  } finally {
    continuing.value = false
  }
}

async function removeDetail(detailId) {
  await ElMessageBox.confirm('确认移除这个景点安排吗？', '移除景点', { type: 'warning' })
  await api.delete(`/itinerary/detail/${detailId}`)
  ElMessage.success('已移除该景点安排')
  loadData()
}

function openAttractionDetail(item) {
  openBaikeDetail(item?.name, detail.value?.city, item)
}

async function locateOnMap(dayNumber, item) {
  highlightedDetailId.value = item.detailId
  const needSwitchDay = activeDayNumber.value !== dayNumber
  if (needSwitchDay) {
    activeDayNumber.value = dayNumber
  }
  mapCardRef.value?.scrollIntoView({ behavior: 'smooth', block: 'nearest' })
  if (!mapReady.value || !map.value || !window.AMap || item.longitude == null || item.latitude == null) {
    if (item.longitude == null || item.latitude == null) {
      ElMessage.info('该景点暂无经纬度坐标')
    }
    return
  }
  if (needSwitchDay) {
    await nextTick()
  }
  openMarkerInfo(item)
}

function openMarkerInfo(item) {
  if (!map.value || !window.AMap || item?.longitude == null || item?.latitude == null) {
    return
  }
  const position = [Number(item.longitude), Number(item.latitude)]
  map.value.setZoomAndCenter(14, position, false, 300)
  if (!infoWindow) {
    infoWindow = new window.AMap.InfoWindow({
      offset: new window.AMap.Pixel(0, -34),
    })
  }
  const hours = `建议游玩 ${item.suggestedHours || 2} 小时`
  infoWindow.setContent(
    `<div class="voyage-map-info"><h5>${escapeHtml(item.name)}</h5><p>${escapeHtml(hours)}</p></div>`,
  )
  infoWindow.open(map.value, position)
}

function clearOverlays() {
  if (!map.value) {
    return
  }
  if (infoWindow) {
    infoWindow.close()
  }
  if (markers.value.length) {
    map.value.remove(markers.value)
    markers.value = []
  }
  if (routeOverlays.value.length) {
    map.value.remove(routeOverlays.value)
    routeOverlays.value = []
  }
  liveRouteMeta.value = null
}

async function initMap() {
  if (map.value || !mapContainer.value) {
    return
  }
  const AMap = await loadAmap({ silent: true })
  if (!AMap || !mapContainer.value) {
    return
  }
  map.value = new AMap.Map(mapContainer.value, {
    viewMode: '2D',
    zoom: 11,
    center: [116.397428, 39.90923],
    mapStyle: 'amap://styles/whitesmoke',
  })
  map.value.addControl(new AMap.Scale())
  map.value.addControl(new AMap.ToolBar({ position: 'RB' }))
  mapReady.value = true
  await renderMap()
}

function getActivePoints() {
  return (activeDay.value?.attractions || [])
    .filter((item) => item.longitude != null && item.latitude != null)
    .map((item, idx) => ({
      ...item,
      position: [Number(item.longitude), Number(item.latitude)],
      orderLabel: `${activeDay.value.dayNumber}-${idx + 1}`,
    }))
}

async function renderMap() {
  if (!mapReady.value || !map.value || !detail.value) {
    return
  }
  clearOverlays()
  const points = getActivePoints()
  if (!points.length) {
    return
  }
  const AMap = window.AMap
  markers.value = points.map((point) => {
    const marker = new AMap.Marker({
      position: point.position,
      offset: new AMap.Pixel(-14, -28),
      label: {
        content: `<div class="agent-marker">${point.orderLabel}</div>`,
        direction: 'top',
      },
      title: point.name,
    })
    marker.on('click', () => {
      highlightedDetailId.value = point.detailId
      openMarkerInfo(point)
    })
    return marker
  })
  map.value.add(markers.value)

  if (points.length === 1) {
    map.value.setFitView(markers.value, false, [60, 60, 60, 60])
    return
  }

  routingBusy.value = true
  try {
    const routeData = await api.post(
      '/itinerary/route/day',
      {
        draft: toPlannerDraft(detail.value),
        dayNumber: activeDay.value.dayNumber,
        mode: routingMode.value,
      },
      { timeout: ROUTE_REQUEST_TIMEOUT },
    )
    const routes = routeData?.routes?.length ? routeData.routes : routeData?.paths
    if (routes?.length && routes.some((r) => r.polyline?.length)) {
      const overlays = routes
        .filter((r) => r.polyline?.length)
        .map((r) => new AMap.Polyline({
          path: r.polyline.map((p) => [Number(p.longitude), Number(p.latitude)]),
          strokeColor: '#14b8a6',
          strokeWeight: 5,
          strokeOpacity: 0.9,
          lineJoin: 'round',
          lineCap: 'round',
          showDir: true,
        }))
      routeOverlays.value = overlays
      map.value.add(overlays)
      map.value.setFitView([...markers.value, ...overlays], false, [60, 60, 60, 60])
      liveRouteMeta.value = {
        distance: routes[0].distance,
        duration: routes[0].duration,
        summary: routeData.summary,
      }
    } else {
      drawFallbackPolyline(points)
    }
  } catch {
    drawFallbackPolyline(points)
  } finally {
    routingBusy.value = false
  }
}

function drawFallbackPolyline(points) {
  const AMap = window.AMap
  const polyline = new AMap.Polyline({
    path: points.map((p) => p.position),
    strokeColor: '#14b8a6',
    strokeWeight: 5,
    strokeOpacity: 0.85,
    lineJoin: 'round',
    lineCap: 'round',
    showDir: true,
  })
  routeOverlays.value = [polyline]
  map.value.add(polyline)
  map.value.setFitView([...markers.value, polyline], false, [60, 60, 60, 60])
}

watch([activeDayNumber, routingMode], async () => {
  await nextTick()
  await renderMap()
})

onMounted(loadData)

onBeforeUnmount(() => {
  clearOverlays()
  if (map.value) {
    map.value.destroy()
    map.value = null
  }
  infoWindow = null
})
</script>

<template>
  <div class="page-shell">
    <section v-if="loading && !detail" class="glass-card" style="padding: 24px">
      <el-skeleton :rows="6" animated />
    </section>

    <template v-else-if="detail">
      <section class="detail-summary-card glass-card">
        <div class="summary-left">
          <div class="summary-kicker">
            <span class="city-badge">
              <el-icon><Location /></el-icon>
              {{ detail.city }}
            </span>
            <span class="metric-chip">共 {{ detail.totalDays }} 天</span>
            <span class="metric-chip">{{ totalAttractions }} 个打卡点</span>
            <span class="metric-chip">预计游玩 {{ totalHours }} 小时</span>
          </div>
          <h1>{{ detail.title }}</h1>
        </div>

        <div class="inline-actions">
          <el-button type="primary" :loading="continuing" :icon="EditPen" @click="continueEditInPlanner">
            继续在工作台编辑
          </el-button>
          <el-button plain :icon="CopyDocument" @click="copyItineraryText">
            复制文字行程
          </el-button>
          <el-button plain :icon="Back" @click="router.back()">
            返回
          </el-button>
        </div>
      </section>

      <section v-if="availableDays.length" ref="mapCardRef" class="glass-card detail-map-card">
        <div class="detail-map-header">
          <div>
            <h3 style="margin: 0 0 4px">单日行程地图预览</h3>
            <p class="muted" style="margin: 0; font-size: 13px">
              <template v-if="liveRouteMeta?.distance || liveRouteMeta?.duration">
                第 {{ activeDayNumber }} 天实测：{{ liveRouteMeta.distance }} · {{ liveRouteMeta.duration }}
              </template>
              <template v-else>
                切换天数与出行方式，或点击下方景点即可高亮定位。
              </template>
            </p>
          </div>
          <div class="detail-map-controls">
            <div class="day-switch">
              <button
                v-for="day in availableDays"
                :key="day.dayNumber"
                type="button"
                class="day-tab-btn"
                :class="{ active: day.dayNumber === activeDayNumber }"
                @click="activeDayNumber = day.dayNumber"
              >
                第 {{ day.dayNumber }} 天
              </button>
            </div>
            <el-radio-group v-model="routingMode" size="small" :disabled="routingBusy">
              <el-radio-button v-for="m in routingModes" :key="m.value" :value="m.value">
                {{ m.label }}
              </el-radio-button>
            </el-radio-group>
          </div>
        </div>
        <div ref="mapContainer" class="detail-map-surface" v-loading="routingBusy">
          <div v-if="!mapReady" class="detail-map-placeholder">
            <span>配置高德地图 JS Key 与安全密钥后，可在此实时预览单日行程地图与轨迹。</span>
          </div>
        </div>
      </section>

      <section class="day-stack">
        <div v-for="day in detail.dailySchedules" :key="day.dayNumber" class="glass-card timeline-card">
          <div class="day-section-head">
            <div class="day-badge-title">
              <span class="day-pill">DAY {{ day.dayNumber }}</span>
              <h3>第 {{ day.dayNumber }} 天行程</h3>
              <span v-if="day.routeDistance || day.routeDuration" class="day-distance-tag">
                {{ day.routeDistance || '距离待补充' }} · {{ day.routeDuration || '时长待补充' }}
              </span>
            </div>
            <p class="muted day-summary-copy">{{ day.routeSummary || '这一天暂未生成路线摘要。' }}</p>
          </div>

          <el-timeline v-if="day.attractions?.length" class="voyage-timeline">
            <el-timeline-item
              v-for="(item, idx) in day.attractions"
              :key="item.detailId"
              :timestamp="`第 ${idx + 1} 站 · 建议游玩 ${item.suggestedHours || 2} 小时`"
              placement="top"
              color="#14b8a6"
            >
              <div
                class="spot-row-card"
                :class="{ 'is-highlighted': highlightedDetailId === item.detailId }"
              >
                <div v-if="item.imageUrl" class="spot-row-thumb" @click="openAttractionDetail(item)">
                  <img :src="item.imageUrl" :alt="item.name" loading="lazy" />
                </div>

                <div class="spot-row-body">
                  <div class="spot-row-top">
                    <div class="spot-row-title">
                      <span class="spot-seq">{{ idx + 1 }}</span>
                      <strong>{{ item.name }}</strong>
                    </div>
                    <div class="inline-actions">
                      <el-button
                        v-if="item.longitude != null && item.latitude != null"
                        text
                        size="small"
                        :icon="Aim"
                        @click="locateOnMap(day.dayNumber, item)"
                      >
                        地图定位
                      </el-button>
                      <el-button text type="primary" size="small" @click="openAttractionDetail(item)">
                        查看攻略
                      </el-button>
                      <el-button text type="danger" size="small" :icon="Delete" @click="removeDetail(item.detailId)">
                        移除
                      </el-button>
                    </div>
                  </div>

                  <p class="spot-row-desc">{{ item.description }}</p>

                  <div class="spot-row-meta">
                    <span class="meta-chip">
                      <el-icon><Clock /></el-icon>
                      建议 {{ item.suggestedHours || 2 }} 小时
                    </span>
                    <span v-if="item.longitude != null && item.latitude != null" class="meta-chip is-green">
                      <el-icon><Location /></el-icon>
                      已关联地图坐标
                    </span>
                  </div>
                </div>
              </div>
            </el-timeline-item>
          </el-timeline>
          <el-empty v-else description="这一天还没有景点安排" :image-size="64" />
        </div>
      </section>
    </template>

    <section v-else class="glass-card empty-panel">
      <el-empty description="没有找到这个行程，可能已经被删除。">
        <el-button type="primary" @click="router.push('/itineraries')">返回我的行程</el-button>
      </el-empty>
    </section>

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
.detail-summary-card {
  padding: 20px 24px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  background: linear-gradient(135deg, rgba(240, 253, 250, 0.95) 0%, rgba(255, 255, 255, 0.92) 100%);
}

.summary-left {
  display: grid;
  gap: 8px;
}

.summary-left h1 {
  margin: 0;
  font-size: 24px;
  font-weight: 800;
  color: #0f172a;
  line-height: 1.3;
}

.summary-kicker {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.city-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 11px;
  border-radius: 999px;
  background: linear-gradient(135deg, #14b8a6, #0f766e);
  color: #ffffff;
  font-size: 12.5px;
  font-weight: 600;
}

.metric-chip {
  padding: 4px 10px;
  border-radius: 999px;
  background: rgba(15, 118, 110, 0.08);
  color: #0f766e;
  font-size: 12.5px;
  font-weight: 500;
}

.detail-map-card {
  padding: 18px 22px 20px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.detail-map-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.detail-map-controls {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.day-switch {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.day-tab-btn {
  height: 30px;
  padding: 0 12px;
  border-radius: 999px;
  border: 1px solid rgba(15, 118, 110, 0.18);
  background: #ffffff;
  color: #334155;
  font-size: 12.5px;
  cursor: pointer;
  transition: all 0.18s ease;
}

.day-tab-btn:hover {
  border-color: #14b8a6;
  color: #0f766e;
}

.day-tab-btn.active {
  border-color: #14b8a6;
  background: linear-gradient(135deg, #14b8a6, #0f766e);
  color: #ffffff;
}

.detail-map-surface {
  position: relative;
  width: 100%;
  height: 360px;
  border-radius: 12px;
  overflow: hidden;
  border: 1px solid rgba(20, 184, 166, 0.16);
  background: rgba(240, 253, 250, 0.6);
}

.detail-map-placeholder {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  padding: 20px;
  color: #64748b;
  font-size: 14px;
  text-align: center;
}

.day-section-head {
  display: grid;
  gap: 8px;
  margin-bottom: 18px;
  padding-bottom: 14px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.16);
}

.day-badge-title {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.day-badge-title h3 {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  color: #0f172a;
}

.day-pill {
  padding: 3px 10px;
  border-radius: 999px;
  background: linear-gradient(135deg, #14b8a6, #0f766e);
  color: #ffffff;
  font-size: 11.5px;
  font-weight: 700;
  letter-spacing: 0.04em;
}

.day-distance-tag {
  padding: 3px 10px;
  border-radius: 999px;
  background: rgba(20, 184, 166, 0.1);
  color: #0f766e;
  font-size: 12.5px;
  font-weight: 600;
}

.day-summary-copy {
  font-size: 13.5px;
  line-height: 1.7;
}

.voyage-timeline {
  padding-left: 6px;
}

/* 左图右文水平景点卡片 */
.spot-row-card {
  display: flex;
  gap: 16px;
  padding: 14px;
  border-radius: 12px;
  background: #f8fafc;
  border: 1px solid rgba(148, 163, 184, 0.2);
  transition: all 0.2s ease;
}

.spot-row-card:hover {
  border-color: rgba(20, 184, 166, 0.36);
  background: rgba(240, 253, 250, 0.45);
}

.spot-row-card.is-highlighted {
  border-color: #14b8a6;
  background: rgba(240, 253, 250, 0.78);
  box-shadow: 0 8px 20px rgba(20, 184, 166, 0.12);
}

.spot-row-thumb {
  width: 210px;
  height: 136px;
  border-radius: 10px;
  overflow: hidden;
  flex: none;
  cursor: pointer;
  background: #e2e8f0;
}

.spot-row-thumb img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
  transition: transform 0.3s ease;
}

.spot-row-thumb:hover img {
  transform: scale(1.05);
}

.spot-row-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.spot-row-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.spot-row-title {
  display: flex;
  align-items: center;
  gap: 8px;
}

.spot-seq {
  width: 22px;
  height: 22px;
  border-radius: 6px;
  background: #14b8a6;
  color: #ffffff;
  font-size: 12px;
  font-weight: 700;
  display: grid;
  place-items: center;
}

.spot-row-title strong {
  font-size: 16px;
  color: #0f172a;
}

.spot-row-desc {
  margin: 0;
  font-size: 13.5px;
  line-height: 1.7;
  color: #475569;
  flex: 1;
}

.spot-row-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.meta-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 9px;
  border-radius: 6px;
  background: #ffffff;
  border: 1px solid rgba(148, 163, 184, 0.22);
  color: #475569;
  font-size: 12px;
}

.meta-chip.is-green {
  background: rgba(20, 184, 166, 0.08);
  border-color: rgba(20, 184, 166, 0.2);
  color: #0f766e;
}

@media (max-width: 720px) {
  .spot-row-card {
    flex-direction: column;
  }

  .spot-row-thumb {
    width: 100%;
    height: 170px;
  }
}
</style>
