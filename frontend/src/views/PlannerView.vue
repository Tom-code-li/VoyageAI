<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  ArrowDown,
  ArrowUp,
  ChatDotRound,
  Check,
  Clock,
  Delete,
  EditPen,
  Location,
  Picture,
  Plus,
  Promotion,
  Rank,
  RefreshLeft,
  Search,
} from '@element-plus/icons-vue'
import api, { ROUTE_REQUEST_TIMEOUT, streamAiGenerate } from '@/services/api'
import BaikeDrawer from '@/components/BaikeDrawer.vue'
import { useBaikeDrawer } from '@/composables/useBaikeDrawer'
import { useAuthStore } from '@/stores/auth'
import { usePlannerStore } from '@/stores/planner'
import { loadAmap } from '@/utils/amap'

const authStore = useAuthStore()
const plannerStore = usePlannerStore()
const {
  baikeVisible,
  baikeTitle,
  baikeUrl,
  amapUrl,
  guideLoading,
  guideData,
  openBaikeDetail,
} = useBaikeDrawer()

const promptPresets = [
  {
    tag: '家庭慢游',
    city: '北京',
    text: '给我制定四天游玩北京的计划，带老人节奏轻松一些，想吃地道的烤鸭',
  },
  {
    tag: '美食休闲',
    city: '成都',
    text: '帮我规划成都 3 天美食与文化慢游，想逛锦里、宽窄巷子和看大熊猫',
  },
  {
    tag: '周末轻旅',
    city: '杭州',
    text: '周末两天去杭州玩，主打西湖山水与文艺街区，路线尽量顺路不折返',
  },
  {
    tag: '盛唐人文',
    city: '西安',
    text: '计划去西安玩 3 天，想看兵马俑、大唐不夜城并安排周边特色小吃',
  },
]

const userInput = ref('')
const sending = ref(false)
const streamSteps = ref([])
const messageListRef = ref(null)
const chatCollapsed = ref(false)
const stepsExpanded = ref(false)

// 标题行内编辑
const editingTitle = ref(false)
const titleDraft = ref('')

// 地图相关状态
const mapReady = ref(false)
const mapContainer = ref(null)
const map = ref(null)
const markers = ref([])
const routeOverlays = ref([])
let infoWindow = null
const activeDayNumber = ref(null)
const selectedAttractionName = ref('')
const routingMode = ref('driving')
const routingBusy = ref(false)
const routeSummary = ref('')
const routeSteps = ref([])
const routeMetaByDay = ref({})
const imagePreviewVisible = ref(false)
const previewImageUrl = ref('')
const previewImageName = ref('')

// 拖拽排序状态
const draggingIndex = ref(null)
const dragOverIndex = ref(null)

// 手动搜索添加景点弹窗
const addDialogVisible = ref(false)
const searchKeyword = ref('')
const searchLoading = ref(false)
const searchResults = ref([])
const customForm = reactive({
  name: '',
  suggestedHours: 2,
  description: '',
})

const routingModes = [
  { value: 'driving', label: '驾车' },
  { value: 'transit', label: '公交地铁' },
  { value: 'walking', label: '步行' },
  { value: 'bicycling', label: '骑行' },
]

const draft = computed(() => plannerStore.currentDraft)
const requestContext = computed(() => plannerStore.requestContext)
const messages = computed(() => plannerStore.messages)
const aiFallback = computed(() => plannerStore.aiFallback)
const fallbackReason = computed(() => plannerStore.fallbackReason)
const toolTraces = computed(() => plannerStore.toolTraces)
const canSave = computed(() => Boolean(draft.value?.dailySchedules?.some((day) => day.attractions?.length)))
const allDays = computed(() => draft.value?.dailySchedules || [])
const activeDay = computed(() =>
  allDays.value.find((day) => day.dayNumber === activeDayNumber.value) || allDays.value[0] || null,
)
const activeDayRouteMeta = computed(() => {
  if (activeDayNumber.value == null) return null
  return routeMetaByDay.value[activeDayNumber.value] || null
})
const totalAttractionCount = computed(() =>
  allDays.value.reduce((sum, day) => sum + (day.attractions?.length || 0), 0),
)
const saving = ref(false)

function buildRequestContext(message) {
  const base = requestContext.value || {}
  return {
    destination: draft.value?.destination || base.destination || '',
    preference: base.preference || '',
    mustVisit: base.mustVisit || [],
    message,
  }
}

function applyPreset(presetText) {
  if (sending.value) return
  userInput.value = presetText
  sendMessage()
}

async function resetConversation() {
  if (draft.value) {
    try {
      await ElMessageBox.confirm('开启新对话将清空当前未保存的行程草稿，是否继续？', '新建规划对话', {
        type: 'warning',
        confirmButtonText: '确认清空',
        cancelButtonText: '保留当前草稿',
      })
    } catch {
      return
    }
  }
  plannerStore.clearDraft()
  routeMetaByDay.value = {}
  routeSummary.value = ''
  routeSteps.value = []
  selectedAttractionName.value = ''
  chatCollapsed.value = false
  editingTitle.value = false
  clearRouteOverlays()
  plannerStore.setMessages([
    {
      sender: 'BOT',
      content: '告诉我你的目的地、出游天数、同行人和偏好，我会先给出一版可拖拽微调的行程草稿。',
    },
  ])
}

async function sendMessage() {
  const message = userInput.value.trim()
  if (!message || sending.value) {
    return
  }
  userInput.value = ''
  chatCollapsed.value = false
  sending.value = true
  streamSteps.value = [{ stage: 'start', message: '正在连接智能规划服务...' }]
  scrollMessagesToBottom()
  try {
    const payload = {
      ...buildRequestContext(message),
      userId: authStore.user?.id,
      itineraryId: plannerStore.itineraryId,
      currentDraft: draft.value,
      draftTitle: draft.value?.title,
      conversationHistory: messages.value.map((item) => `${(item.sender || item.role) === 'USER' || (item.sender || item.role) === 'user' ? '用户' : '系统'}: ${item.content}`),
    }
    const session = await streamAiGenerate(payload, {
      onProgress: (step) => {
        if (step?.message) {
          streamSteps.value = [...streamSteps.value.slice(-5), step]
        }
      },
    })
    plannerStore.setSession(
      session,
      {
        destination: session.currentDraft?.destination,
        preference: payload.preference,
        mustVisit: payload.mustVisit,
      },
    )
    if (session?.aiFallback && session?.fallbackReason) {
      ElMessage.info(`已自动切换为本地兜底规划：${session.fallbackReason}`)
    }
    await nextTick()
    ensureActiveDay()
  } catch (error) {
    if (!error?.notified) {
      ElMessage.error(error?.message || '生成行程失败，请稍后重试')
    }
  } finally {
    sending.value = false
    streamSteps.value = []
  }
}

function startEditTitle() {
  if (!draft.value) return
  titleDraft.value = draft.value.title || ''
  editingTitle.value = true
}

function confirmEditTitle() {
  if (!draft.value) {
    editingTitle.value = false
    return
  }
  const trimmed = titleDraft.value.trim()
  if (trimmed && trimmed !== draft.value.title) {
    draft.value.title = trimmed
    plannerStore.markModified()
  }
  editingTitle.value = false
}

function normalizeSort(day) {
  ;(day.attractions || []).forEach((item, index) => {
    item.sortOrder = index + 1
  })
}

function removeAttraction(day, index) {
  day.attractions.splice(index, 1)
  normalizeSort(day)
  plannerStore.markModified()
  ensureActiveDay()
}

function moveAttractionStep(day, index, offset) {
  const target = index + offset
  if (target < 0 || target >= day.attractions.length) {
    return
  }
  const [moved] = day.attractions.splice(index, 1)
  day.attractions.splice(target, 0, moved)
  normalizeSort(day)
  plannerStore.markModified()
}

function handleDragStart(index, event) {
  draggingIndex.value = index
  if (event?.dataTransfer) {
    event.dataTransfer.effectAllowed = 'move'
    event.dataTransfer.setData('text/plain', String(index))
  }
}

function handleDragOver(index, event) {
  event.preventDefault()
  if (draggingIndex.value !== null && draggingIndex.value !== index) {
    dragOverIndex.value = index
  }
}

function handleDrop(day, targetIndex) {
  const fromIndex = draggingIndex.value
  draggingIndex.value = null
  dragOverIndex.value = null
  if (fromIndex === null || fromIndex === targetIndex) {
    return
  }
  const [moved] = day.attractions.splice(fromIndex, 1)
  day.attractions.splice(targetIndex, 0, moved)
  normalizeSort(day)
  plannerStore.markModified()
}

function handleDragEnd() {
  draggingIndex.value = null
  dragOverIndex.value = null
}

function moveAttractionToDay(sourceDay, index, targetDayNumber) {
  if (!targetDayNumber || targetDayNumber === sourceDay.dayNumber) {
    return
  }
  const targetDay = allDays.value.find((day) => day.dayNumber === targetDayNumber)
  if (!targetDay) {
    return
  }
  const [moved] = sourceDay.attractions.splice(index, 1)
  if (!targetDay.attractions) {
    targetDay.attractions = []
  }
  targetDay.attractions.push(moved)
  normalizeSort(sourceDay)
  normalizeSort(targetDay)
  plannerStore.markModified()
  ElMessage.success(`已将「${moved.name}」移至第 ${targetDayNumber} 天`)
}

function addNewDay() {
  if (!draft.value) {
    return
  }
  const nextNum = allDays.value.reduce((max, day) => Math.max(max, day.dayNumber || 0), 0) + 1
  draft.value.dailySchedules.push({
    dayNumber: nextNum,
    routeSummary: '',
    routeDistance: '',
    routeDuration: '',
    attractions: [],
  })
  draft.value.totalDays = draft.value.dailySchedules.length
  activeDayNumber.value = nextNum
  plannerStore.markModified()
}

function openAddDialog() {
  if (!activeDay.value) {
    ElMessage.warning('请先生成一份行程草稿')
    return
  }
  searchKeyword.value = ''
  searchResults.value = []
  customForm.name = ''
  customForm.suggestedHours = 2
  customForm.description = ''
  addDialogVisible.value = true
  searchCandidates(draft.value?.destination || '')
}

async function searchCandidates(fallbackKeyword = '') {
  const keyword = (searchKeyword.value || fallbackKeyword || '').trim()
  if (!keyword) {
    searchResults.value = []
    return
  }
  searchLoading.value = true
  try {
    searchResults.value = await api.get('/attraction/search', {
      params: {
        city: draft.value?.destination || undefined,
        keyword,
        limit: 8,
      },
    })
  } finally {
    searchLoading.value = false
  }
}

function addCandidateToActiveDay(candidate) {
  if (!activeDay.value || !candidate?.name) {
    return
  }
  if (!activeDay.value.attractions) {
    activeDay.value.attractions = []
  }
  activeDay.value.attractions.push({
    attractionId: candidate.attractionId || null,
    name: candidate.name,
    description: candidate.description || `${candidate.name}是值得慢慢打卡的精选地点。`,
    suggestedHours: candidate.suggestedHours || 2.0,
    longitude: candidate.longitude ?? null,
    latitude: candidate.latitude ?? null,
    imageUrl: candidate.imageUrl || null,
    sortOrder: activeDay.value.attractions.length + 1,
  })
  normalizeSort(activeDay.value)
  plannerStore.markModified()
  addDialogVisible.value = false
  ElMessage.success(`已添加「${candidate.name}」到第 ${activeDay.value.dayNumber} 天`)
}

function addCustomAttraction() {
  const name = customForm.name.trim()
  if (!name) {
    ElMessage.warning('请输入景点名称')
    return
  }
  addCandidateToActiveDay({
    name,
    suggestedHours: customForm.suggestedHours || 2,
    description: customForm.description.trim() || `${name}是本次行程新增的自定义打卡点。`,
  })
}

function openAttractionImage(item) {
  if (!item?.imageUrl) {
    ElMessage.warning('当前景点暂时没有可预览的图片')
    return
  }
  previewImageUrl.value = item.imageUrl
  previewImageName.value = item.name || '景点图片'
  imagePreviewVisible.value = true
}

function openAttractionDetail(item) {
  openBaikeDetail(item?.name, draft.value?.destination, item)
}

function escapeHtml(text) {
  return String(text || '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

function focusAttractionOnMap(item) {
  selectedAttractionName.value = item?.name || ''
  if (!mapReady.value || !map.value || !window.AMap || item?.longitude == null || item?.latitude == null) {
    return
  }
  const position = [Number(item.longitude), Number(item.latitude)]
  map.value.setZoomAndCenter(14, position, false, 300)
  if (!infoWindow) {
    infoWindow = new window.AMap.InfoWindow({
      offset: new window.AMap.Pixel(0, -34),
    })
  }
  const hours = item.suggestedHours ? `建议游玩 ${item.suggestedHours} 小时` : '行程节点'
  infoWindow.setContent(
    `<div class="voyage-map-info"><h5>${escapeHtml(item.name)}</h5><p>${escapeHtml(hours)}</p></div>`,
  )
  infoWindow.open(map.value, position)
}

async function saveToDatabase() {
  if (!authStore.user?.id || !draft.value) {
    ElMessage.warning('当前草稿信息不完整，暂时无法保存')
    return
  }
  const dailySchedules = (draft.value.dailySchedules || []).map((day) => ({
    ...day,
    routeSummary: routeMetaByDay.value[day.dayNumber]?.routeSummary || day.routeSummary || '',
    routeDistance: routeMetaByDay.value[day.dayNumber]?.routeDistance || day.routeDistance || '',
    routeDuration: routeMetaByDay.value[day.dayNumber]?.routeDuration || day.routeDuration || '',
    attractions: (day.attractions || []).map((item) => ({ ...item })),
  }))
  const payload = {
    itineraryId: plannerStore.itineraryId,
    userId: authStore.user.id,
    title: draft.value.title,
    city: draft.value.destination || requestContext.value?.destination || '',
    dailySchedules,
    modified: plannerStore.isModified,
  }
  saving.value = true
  try {
    await api.post('/itinerary/save', payload)
    plannerStore.clearDraft()
    routeMetaByDay.value = {}
    selectedAttractionName.value = ''
    clearRouteOverlays()
    ElMessage.success('行程已保存至「我的行程」')
  } finally {
    saving.value = false
  }
}

function ensureActiveDay() {
  if (!allDays.value.length) {
    activeDayNumber.value = null
    return
  }
  const exists = allDays.value.some((day) => day.dayNumber === activeDayNumber.value)
  if (!exists) {
    const firstNonEmpty = allDays.value.find((day) => day.attractions?.length)
    activeDayNumber.value = (firstNonEmpty || allDays.value[0]).dayNumber
  }
}

function selectDay(dayNumber) {
  activeDayNumber.value = dayNumber
  selectedAttractionName.value = ''
  stepsExpanded.value = false
}

function clearRouteOverlays() {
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
  routeSummary.value = ''
  routeSteps.value = []
}

async function initMap() {
  if (map.value || !mapContainer.value) {
    return
  }
  const AMap = await loadAmap()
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
  ensureActiveDay()
  await renderMap()
}

function getActiveDayPoints() {
  return (activeDay.value?.attractions || [])
    .filter((item) => item.longitude != null && item.latitude != null)
    .map((item, index) => ({
      ...item,
      position: [Number(item.longitude), Number(item.latitude)],
      orderLabel: `${activeDay.value.dayNumber}-${index + 1}`,
    }))
}

function buildDayMarkers(points) {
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
    marker.setExtData(point)
    marker.on('click', () => {
      focusAttractionOnMap(point)
    })
    return marker
  })
  map.value.add(markers.value)
}

function drawFallbackPolyline(points) {
  const AMap = window.AMap
  const polyline = new AMap.Polyline({
    path: points.map((point) => point.position),
    strokeColor: '#14b8a6',
    strokeWeight: 5,
    strokeOpacity: 0.9,
    lineJoin: 'round',
    lineCap: 'round',
    showDir: true,
  })
  routeOverlays.value = [polyline]
  map.value.add(polyline)
  map.value.setFitView([...markers.value, polyline], false, [80, 80, 80, 80])
}

async function fetchRouteFromBackend() {
  return api.post(
    '/itinerary/route/day',
    {
      draft: draft.value,
      dayNumber: activeDayNumber.value,
      mode: routingMode.value,
    },
    { timeout: ROUTE_REQUEST_TIMEOUT },
  )
}

function drawBackendRoute(paths) {
  const AMap = window.AMap
  const overlays = []
  paths.forEach((path) => {
    const coords = (path.polyline || []).map((point) => [Number(point.longitude), Number(point.latitude)])
    if (!coords.length) {
      return
    }
    const polyline = new AMap.Polyline({
      path: coords,
      strokeColor: '#14b8a6',
      strokeWeight: 5,
      strokeOpacity: 0.9,
      lineJoin: 'round',
      lineCap: 'round',
      showDir: true,
    })
    overlays.push(polyline)
  })
  routeOverlays.value = overlays
  if (overlays.length) {
    map.value.add(overlays)
    map.value.setFitView([...markers.value, ...overlays], false, [80, 80, 80, 80])
  }
}

async function renderMap() {
  if (!mapReady.value || !map.value) {
    return
  }
  clearRouteOverlays()
  const points = getActiveDayPoints()
  if (!points.length) {
    return
  }
  buildDayMarkers(points)
  if (points.length === 1) {
    map.value.setFitView(markers.value, false, [80, 80, 80, 80])
    return
  }
  routingBusy.value = true
  try {
    const routeData = await fetchRouteFromBackend()
    const routes = routeData?.routes?.length ? routeData.routes : routeData?.paths
    routeSummary.value = routeData?.summary || ''
    routeSteps.value = routes?.[0]?.steps?.slice(0, 6) || []
    if (routes?.length && routes.some((r) => r.polyline?.length)) {
      drawBackendRoute(routes)
    } else {
      drawFallbackPolyline(points)
    }
    if (activeDayNumber.value != null) {
      routeMetaByDay.value = {
        ...routeMetaByDay.value,
        [activeDayNumber.value]: {
          routeSummary: routeData?.summary || '',
          routeDistance: routes?.[0]?.distance || '',
          routeDuration: routes?.[0]?.duration || '',
        },
      }
    }
    if (routeData?.message && routeData.fallback) {
      ElMessage.warning(routeData.message)
    }
  } catch {
    drawFallbackPolyline(points)
    ElMessage.warning('高德实际路线暂时获取失败，当前先用顺序连线展示该天行程')
  } finally {
    routingBusy.value = false
  }
}

function scrollMessagesToBottom() {
  nextTick(() => {
    if (messageListRef.value) {
      messageListRef.value.scrollTop = messageListRef.value.scrollHeight
    }
  })
}

watch(
  () => [messages.value.length, streamSteps.value.length],
  () => {
    scrollMessagesToBottom()
  },
)

watch(
  () => plannerStore.currentDraft,
  async () => {
    ensureActiveDay()
    await nextTick()
    await renderMap()
  },
  { deep: true },
)

watch(activeDayNumber, async () => {
  await nextTick()
  await renderMap()
})

watch(routingMode, async () => {
  await nextTick()
  await renderMap()
})

onMounted(async () => {
  ensureActiveDay()
  await initMap()
  if (!messages.value.length) {
    plannerStore.setMessages([
      {
        sender: 'BOT',
        content: '告诉我你的目的地、出游天数、同行人和偏好，我会先给出一版可拖拽微调的行程草稿。',
      },
    ])
  }
})

onBeforeUnmount(() => {
  clearRouteOverlays()
  if (map.value) {
    map.value.destroy()
    map.value = null
  }
  infoWindow = null
})
</script>

<template>
  <div class="agent-page">
    <section class="agent-layout glass-card">
      <div class="chat-panel">
        <div class="panel-top-bar">
          <div class="panel-title-wrap">
            <span class="panel-dot"></span>
            <div>
              <h3>AI 规划工作台</h3>
              <p class="muted">支持多轮对话微调、拖拽排序、跨天调整与地图双向联动</p>
            </div>
          </div>
          <div class="panel-top-actions">
            <el-button
              v-if="draft"
              size="small"
              text
              @click="chatCollapsed = !chatCollapsed"
            >
              <el-icon><ChatDotRound /></el-icon>
              {{ chatCollapsed ? `展开对话 (${messages.length})` : '收起对话' }}
            </el-button>
            <el-button
              v-if="draft || messages.length > 1"
              size="small"
              plain
              :icon="RefreshLeft"
              @click="resetConversation"
            >
              新建对话
            </el-button>
          </div>
        </div>

        <div class="panel-scroll-body">
          <div v-show="!chatCollapsed" ref="messageListRef" class="message-list">
            <div
              v-for="(message, index) in messages"
              :key="`${message.sender || message.role}-${index}`"
              class="bubble-row"
              :class="(message.sender || message.role || '').toLowerCase() === 'user' ? 'is-user' : 'is-assistant'"
            >
              <span
                v-if="(message.sender || message.role || '').toLowerCase() !== 'user'"
                class="bubble-avatar"
              >
                AI
              </span>
              <div class="bubble-content">
                <p>{{ message.content }}</p>
              </div>
            </div>

            <div v-if="sending && streamSteps.length" class="bubble-row is-assistant">
              <span class="bubble-avatar is-pulsing">AI</span>
              <div class="bubble-content stream-progress">
                <div class="stream-head">
                  <span class="pulse-dot"></span>
                  <span>AI 正在实时规划行程</span>
                </div>
                <ul class="stream-step-list">
                  <li v-for="(step, idx) in streamSteps" :key="`${step.stage}-${idx}`">
                    {{ step.message }}
                  </li>
                </ul>
              </div>
            </div>
          </div>

          <div v-if="!draft && !sending" class="preset-section">
            <div class="preset-label">试试这些热门灵感，一键开始规划：</div>
            <div class="preset-grid">
              <button
                v-for="preset in promptPresets"
                :key="preset.text"
                type="button"
                class="preset-card"
                @click="applyPreset(preset.text)"
              >
                <div class="preset-card-head">
                  <strong>{{ preset.city }}</strong>
                  <span>{{ preset.tag }}</span>
                </div>
                <p>{{ preset.text }}</p>
              </button>
            </div>
          </div>

          <div v-if="draft" class="draft-board">
            <div class="draft-summary">
              <div class="draft-summary-top">
                <div class="draft-title-block">
                  <div v-if="editingTitle" class="title-edit-row">
                    <el-input
                      v-model="titleDraft"
                      size="small"
                      maxlength="60"
                      placeholder="输入行程标题"
                      @keyup.enter="confirmEditTitle"
                      @blur="confirmEditTitle"
                    />
                    <el-button size="small" type="primary" :icon="Check" @mousedown.prevent="confirmEditTitle" />
                  </div>
                  <div v-else class="title-display-row" @dblclick="startEditTitle">
                    <h3>{{ draft.title }}</h3>
                    <el-tooltip content="修改行程标题" placement="top">
                      <button type="button" class="icon-ghost-btn" @click="startEditTitle">
                        <el-icon><EditPen /></el-icon>
                      </button>
                    </el-tooltip>
                  </div>
                  <div class="draft-meta-pills">
                    <span>{{ draft.destination }}</span>
                    <span>共 {{ draft.totalDays }} 天</span>
                    <span>{{ totalAttractionCount }} 个打卡点</span>
                  </div>
                </div>
                <el-tag :type="aiFallback ? 'warning' : 'success'" effect="light" size="small" round>
                  {{ aiFallback ? '本地兜底' : 'AI 实时规划' }}
                </el-tag>
              </div>
              <p v-if="aiFallback && fallbackReason" class="fallback-notice">
                兜底说明：{{ fallbackReason }}
              </p>
              <div v-if="toolTraces.length" class="tool-trace-list">
                <span v-for="(trace, idx) in toolTraces" :key="`${trace}-${idx}`" class="trace-chip">
                  {{ trace }}
                </span>
              </div>
            </div>

            <div class="day-filter">
              <button
                v-for="day in allDays"
                :key="day.dayNumber"
                type="button"
                class="day-chip"
                :class="{ active: day.dayNumber === activeDayNumber }"
                @click="selectDay(day.dayNumber)"
              >
                <span>第 {{ day.dayNumber }} 天</span>
                <em class="day-count">{{ day.attractions?.length || 0 }}</em>
              </button>
              <button type="button" class="day-chip add-day-chip" @click="addNewDay">
                + 新增一天
              </button>
            </div>

            <div class="day-stack">
              <div
                v-for="day in allDays"
                v-show="day.dayNumber === activeDayNumber"
                :key="day.dayNumber"
                class="day-card agent-day-card"
              >
                <div class="day-card-header">
                  <div class="day-card-top">
                    <div class="day-heading-left">
                      <h4>第 {{ day.dayNumber }} 天行程</h4>
                      <span v-if="activeDayRouteMeta?.distance || activeDayRouteMeta?.duration" class="day-route-pill">
                        {{ activeDayRouteMeta.distance }} · {{ activeDayRouteMeta.duration }}
                      </span>
                    </div>
                    <el-button size="small" type="primary" plain :icon="Plus" @click="openAddDialog">
                      添加景点
                    </el-button>
                  </div>

                  <div v-if="routeSummary || routeSteps.length" class="route-digest-box">
                    <p v-if="routeSummary" class="route-summary-text">{{ routeSummary }}</p>
                    <div v-if="routeSteps.length" class="route-steps-wrap">
                      <button
                        type="button"
                        class="steps-toggle-btn"
                        @click="stepsExpanded = !stepsExpanded"
                      >
                        {{ stepsExpanded ? '收起关键导航步骤' : `查看关键导航步骤 (${routeSteps.length})` }}
                      </button>
                      <ol v-if="stepsExpanded" class="route-steps-list">
                        <li v-for="(step, idx) in routeSteps" :key="idx">{{ step.instruction }}</li>
                      </ol>
                    </div>
                  </div>
                </div>

                <div v-if="!day.attractions?.length" class="empty-day">
                  <p class="muted">这一天还没有安排，可以点击右上角“添加景点”或在下方继续输入你的要求。</p>
                </div>

                <div class="attraction-list">
                  <div
                    v-for="(item, index) in day.attractions"
                    :key="`${day.dayNumber}-${item.name}-${index}`"
                    class="agent-attraction"
                    :class="{
                      'is-selected': selectedAttractionName === item.name,
                      'is-dragging': draggingIndex === index,
                      'is-drag-over': dragOverIndex === index,
                    }"
                    draggable="true"
                    @click="focusAttractionOnMap(item)"
                    @dragstart="handleDragStart(index, $event)"
                    @dragover="handleDragOver(index, $event)"
                    @drop="handleDrop(day, index)"
                    @dragend="handleDragEnd"
                  >
                    <div class="attraction-main">
                      <div class="drag-column" @click.stop>
                        <div class="drag-handle" title="按住拖拽排序">
                          <el-icon><Rank /></el-icon>
                        </div>
                        <div class="attraction-order">{{ index + 1 }}</div>
                      </div>

                      <div
                        class="attraction-thumb"
                        :class="{ 'has-image': Boolean(item.imageUrl) }"
                        @click.stop="item.imageUrl ? openAttractionImage(item) : focusAttractionOnMap(item)"
                      >
                        <img v-if="item.imageUrl" :src="item.imageUrl" :alt="item.name" />
                        <div v-else class="thumb-placeholder">
                          <el-icon :size="20"><Location /></el-icon>
                        </div>
                      </div>

                      <div class="attraction-copy">
                        <div class="attraction-heading">
                          <strong>{{ item.name }}</strong>
                          <el-button text type="primary" size="small" @click.stop="openAttractionDetail(item)">
                            攻略详情
                          </el-button>
                        </div>
                        <p>{{ item.description }}</p>
                        <div class="attraction-meta-row">
                          <span class="meta-badge">
                            <el-icon><Clock /></el-icon>
                            建议 {{ item.suggestedHours || 2 }} 小时
                          </span>
                          <span v-if="item.longitude && item.latitude" class="meta-badge is-located">
                            <el-icon><Location /></el-icon>
                            地图已定位
                          </span>
                          <span v-else class="meta-badge is-unlocated">待补全坐标</span>
                        </div>
                        <div v-if="allDays.length > 1" class="cross-day-row" @click.stop>
                          <span class="mini-meta">移至：</span>
                          <el-select
                            size="small"
                            :model-value="day.dayNumber"
                            style="width: 104px"
                            @change="(val) => moveAttractionToDay(day, index, val)"
                          >
                            <el-option
                              v-for="target in allDays"
                              :key="target.dayNumber"
                              :label="`第 ${target.dayNumber} 天`"
                              :value="target.dayNumber"
                            />
                          </el-select>
                        </div>
                      </div>
                    </div>

                    <div class="attraction-tools" @click.stop>
                      <el-tooltip content="上移" placement="top">
                        <el-button circle size="small" :disabled="index === 0" :icon="ArrowUp" @click="moveAttractionStep(day, index, -1)" />
                      </el-tooltip>
                      <el-tooltip content="下移" placement="top">
                        <el-button
                          circle
                          size="small"
                          :disabled="index === day.attractions.length - 1"
                          :icon="ArrowDown"
                          @click="moveAttractionStep(day, index, 1)"
                        />
                      </el-tooltip>
                      <el-tooltip v-if="item.imageUrl" content="查看大图" placement="top">
                        <el-button circle size="small" :icon="Picture" @click="openAttractionImage(item)" />
                      </el-tooltip>
                      <el-tooltip content="删除景点" placement="top">
                        <el-button circle size="small" type="danger" plain :icon="Delete" @click="removeAttraction(day, index)" />
                      </el-tooltip>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </div>

        <div class="input-area">
          <div class="composer-box">
            <el-input
              v-model="userInput"
              type="textarea"
              :rows="2"
              resize="none"
              placeholder="输入你的旅行想法或修改要求，Enter 发送，Shift+Enter 换行..."
              @keyup.enter.exact.prevent="sendMessage"
            />
            <div class="input-toolbar">
              <span class="muted composer-tip">支持局部微调，例如「把第 2 天换成轻松一点的室内景点」</span>
              <el-button type="primary" :loading="sending" :icon="Promotion" @click="sendMessage">
                发送规划
              </el-button>
            </div>
          </div>
        </div>
      </div>

      <div class="map-panel">
        <div class="map-toolbar">
          <div class="map-toolbar-title">
            <h3>实时地图联动</h3>
            <p class="muted">
              <template v-if="activeDay">
                第 {{ activeDay.dayNumber }} 天路线
                <template v-if="activeDayRouteMeta?.distance || activeDayRouteMeta?.duration">
                  · {{ activeDayRouteMeta.distance }} · {{ activeDayRouteMeta.duration }}
                </template>
              </template>
              <template v-else>点击左侧景点可与地图双向定位</template>
            </p>
          </div>
          <div class="map-toolbar-actions">
            <el-radio-group v-if="draft" v-model="routingMode" size="small" :disabled="routingBusy">
              <el-radio-button v-for="m in routingModes" :key="m.value" :value="m.value">
                {{ m.label }}
              </el-radio-button>
            </el-radio-group>
            <el-button class="save-btn" type="primary" :loading="saving" :disabled="!canSave || saving" @click="saveToDatabase">
              保存至我的行程
            </el-button>
          </div>
        </div>

        <div ref="mapContainer" class="map-surface">
          <div v-if="routingBusy" class="map-floating-status">
            <span class="pulse-dot"></span>
            正在计算{{ routingModes.find((m) => m.value === routingMode)?.label }}路线...
          </div>
          <div v-if="!draft" class="map-empty">
            <div class="map-empty-inner">
              <el-icon :size="32" color="#14b8a6"><Location /></el-icon>
              <strong>地图等待点亮</strong>
              <p>在左侧选择灵感示例或输入旅行需求，单日打卡点与真实路线将自动呈现。</p>
            </div>
          </div>
          <div v-else-if="!mapReady" class="map-empty">
            <div class="map-empty-inner">
              <el-icon :size="28" color="#64748b"><Location /></el-icon>
              <strong>地图组件暂未就绪</strong>
              <p>未配置高德地图 JS Key 或加载失败，你仍可正常编辑左侧草稿并保存行程。</p>
            </div>
          </div>
        </div>
      </div>
    </section>

    <el-dialog v-model="addDialogVisible" :title="`添加景点到第 ${activeDayNumber || 1} 天`" width="640px">
      <div class="add-search-bar">
        <el-input
          v-model="searchKeyword"
          :placeholder="`搜索${draft?.destination || ''}景点（融合本地图鉴与高德 POI）`"
          clearable
          @keyup.enter="searchCandidates()"
        />
        <el-button type="primary" :icon="Search" :loading="searchLoading" @click="searchCandidates()">搜索</el-button>
      </div>

      <div v-loading="searchLoading" class="candidate-list">
        <div v-for="(cand, idx) in searchResults" :key="`${cand.name}-${idx}`" class="candidate-item">
          <div class="candidate-info">
            <div class="candidate-head">
              <strong>{{ cand.name }}</strong>
              <el-tag size="small" :type="cand.source === 'LOCAL' ? 'success' : 'primary'" effect="plain">
                {{ cand.source === 'LOCAL' ? '本地图鉴' : '高德 POI' }}
              </el-tag>
            </div>
            <p class="muted">{{ cand.address || cand.description }}</p>
          </div>
          <el-button size="small" type="primary" plain @click="addCandidateToActiveDay(cand)">加入当天</el-button>
        </div>
        <el-empty v-if="!searchLoading && !searchResults.length" description="暂无匹配结果，可直接通过下方自定义添加" :image-size="60" />
      </div>

      <el-divider content-position="left">或手动自定义添加</el-divider>
      <el-form label-position="top">
        <div class="custom-grid">
          <el-form-item label="景点名称">
            <el-input v-model="customForm.name" placeholder="例如：景山公园" />
          </el-form-item>
          <el-form-item label="建议游玩时长（小时）">
            <el-input-number v-model="customForm.suggestedHours" :min="0.5" :step="0.5" :max="12" style="width: 100%" />
          </el-form-item>
        </div>
        <el-form-item label="简介备注（可选）">
          <el-input v-model="customForm.description" type="textarea" :rows="2" placeholder="可选填写游玩亮点或注意事项" />
        </el-form-item>
        <div style="display: flex; justify-content: flex-end">
          <el-button type="primary" @click="addCustomAttraction">添加自定义景点</el-button>
        </div>
      </el-form>
    </el-dialog>

    <el-dialog v-model="imagePreviewVisible" :title="previewImageName" width="720px">
      <img
        v-if="previewImageUrl"
        :src="previewImageUrl"
        :alt="previewImageName"
        style="display: block; width: 100%; max-height: 70vh; object-fit: cover; border-radius: 12px"
      />
    </el-dialog>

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
.agent-page {
  display: flex;
  flex-direction: column;
}

.agent-layout {
  display: grid;
  grid-template-columns: minmax(440px, 0.96fr) minmax(420px, 1.04fr);
  height: calc(100vh - 118px);
  min-height: 620px;
  overflow: hidden;
  border-radius: 16px;
}

.chat-panel,
.map-panel {
  min-height: 0;
}

.chat-panel {
  display: flex;
  flex-direction: column;
  background: rgba(255, 255, 255, 0.9);
  border-right: 1px solid rgba(15, 118, 110, 0.1);
}

.panel-top-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 16px 20px 14px;
  border-bottom: 1px solid rgba(15, 118, 110, 0.08);
  flex: none;
}

.panel-title-wrap {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.panel-dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  background: #14b8a6;
  box-shadow: 0 0 0 4px rgba(20, 184, 166, 0.16);
  flex: none;
}

.panel-title-wrap h3 {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: #0f172a;
}

.panel-title-wrap p {
  margin: 2px 0 0;
  font-size: 12px;
}

.panel-top-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: none;
}

.panel-scroll-body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 16px 20px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

/* 气泡对话样式 */
.message-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-height: 220px;
  overflow-y: auto;
  padding: 2px 4px 2px 0;
}

.bubble-row {
  display: flex;
  align-items: flex-start;
  gap: 8px;
}

.bubble-row.is-user {
  justify-content: flex-end;
}

.bubble-avatar {
  width: 28px;
  height: 28px;
  border-radius: 9px;
  background: linear-gradient(135deg, #14b8a6, #0f766e);
  color: #fff;
  font-size: 11px;
  font-weight: 700;
  display: grid;
  place-items: center;
  flex: none;
  margin-top: 2px;
}

.bubble-avatar.is-pulsing {
  animation: soft-pulse 1.5s infinite;
}

.bubble-content {
  max-width: 84%;
  padding: 10px 14px;
  border-radius: 14px;
  font-size: 13.5px;
  line-height: 1.6;
}

.bubble-row.is-user .bubble-content {
  background: linear-gradient(135deg, #14b8a6, #0f766e);
  color: #ffffff;
  border-bottom-right-radius: 4px;
  box-shadow: 0 6px 14px rgba(15, 118, 110, 0.18);
}

.bubble-row.is-assistant .bubble-content {
  background: #f1f5f9;
  color: #1e293b;
  border-top-left-radius: 4px;
  border: 1px solid rgba(148, 163, 184, 0.16);
}

.stream-progress {
  background: rgba(240, 253, 250, 0.92) !important;
  border: 1px dashed rgba(20, 184, 166, 0.48) !important;
}

.stream-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  font-weight: 700;
  color: #0f766e;
  margin-bottom: 6px;
}

.pulse-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #14b8a6;
  display: inline-block;
  animation: soft-pulse 1.2s infinite;
}

@keyframes soft-pulse {
  0%, 100% {
    opacity: 1;
    transform: scale(1);
  }
  50% {
    opacity: 0.45;
    transform: scale(0.82);
  }
}

.stream-step-list {
  margin: 0;
  padding-left: 16px;
  color: #0f766e;
  font-size: 12.5px;
  line-height: 1.65;
}

/* 冷启动灵感卡片 */
.preset-section {
  display: grid;
  gap: 10px;
  margin-top: 4px;
}

.preset-label {
  font-size: 13px;
  font-weight: 600;
  color: #334155;
}

.preset-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.preset-card {
  text-align: left;
  padding: 12px 14px;
  border-radius: 12px;
  border: 1px solid rgba(20, 184, 166, 0.18);
  background: linear-gradient(155deg, #ffffff 0%, #f0fdfa 100%);
  cursor: pointer;
  display: grid;
  gap: 6px;
  transition: all 0.2s ease;
}

.preset-card:hover {
  border-color: #14b8a6;
  transform: translateY(-2px);
  box-shadow: 0 10px 20px rgba(15, 118, 110, 0.09);
}

.preset-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.preset-card-head strong {
  font-size: 14px;
  color: #0f172a;
}

.preset-card-head span {
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(20, 184, 166, 0.12);
  color: #0f766e;
  font-size: 11px;
  font-weight: 600;
}

.preset-card p {
  font-size: 12.5px;
  line-height: 1.55;
  color: #475569;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

/* 草稿板区域 */
.draft-board {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.draft-summary {
  padding: 15px 16px;
  border-radius: 14px;
  background: linear-gradient(135deg, rgba(20, 184, 166, 0.11), rgba(15, 118, 110, 0.04));
  border: 1px solid rgba(20, 184, 166, 0.16);
}

.draft-summary-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.draft-title-block {
  min-width: 0;
  flex: 1;
}

.title-display-row {
  display: flex;
  align-items: center;
  gap: 6px;
}

.title-display-row h3 {
  margin: 0;
  font-size: 17px;
  font-weight: 700;
  color: #0f172a;
  line-height: 1.35;
}

.icon-ghost-btn {
  width: 26px;
  height: 26px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: #64748b;
  display: grid;
  place-items: center;
  cursor: pointer;
  flex: none;
  transition: all 0.16s ease;
}

.icon-ghost-btn:hover {
  background: rgba(20, 184, 166, 0.14);
  color: #0f766e;
}

.title-edit-row {
  display: flex;
  align-items: center;
  gap: 6px;
}

.draft-meta-pills {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}

.draft-meta-pills span {
  padding: 2px 9px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.85);
  color: #0f766e;
  font-size: 12px;
  font-weight: 500;
}

.fallback-notice {
  margin: 8px 0 0;
  font-size: 12px;
  color: #b45309;
  line-height: 1.5;
}

.tool-trace-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
}

.trace-chip {
  padding: 2px 8px;
  border-radius: 6px;
  background: rgba(15, 23, 42, 0.05);
  color: #475569;
  font-size: 11.5px;
}

/* 天数切换条 */
.day-filter {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.day-chip {
  height: 34px;
  padding: 0 12px;
  border: 1px solid rgba(15, 118, 110, 0.16);
  border-radius: 999px;
  background: #ffffff;
  color: #334155;
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  transition: all 0.18s ease;
}

.day-chip:hover {
  border-color: #14b8a6;
  color: #0f766e;
}

.day-chip.active {
  border-color: #14b8a6;
  background: linear-gradient(135deg, #14b8a6, #0f766e);
  color: #fff;
  box-shadow: 0 4px 12px rgba(20, 184, 166, 0.28);
}

.day-count {
  font-style: normal;
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.08);
}

.day-chip.active .day-count {
  background: rgba(255, 255, 255, 0.24);
}

.add-day-chip {
  border-style: dashed;
  color: #0f766e;
  background: rgba(240, 253, 250, 0.6);
}

/* 当天卡片 */
.agent-day-card {
  padding: 16px;
  border-radius: 14px;
  border: 1px solid rgba(15, 118, 110, 0.12);
  background: #ffffff;
}

.agent-day-card .day-card-header {
  flex-direction: column;
  align-items: stretch;
  gap: 10px;
  margin-bottom: 12px;
}

.day-card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.day-heading-left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.day-heading-left h4 {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
  color: #0f172a;
}

.day-route-pill {
  padding: 2px 9px;
  border-radius: 999px;
  background: rgba(20, 184, 166, 0.1);
  color: #0f766e;
  font-size: 12px;
  font-weight: 600;
}

.route-digest-box {
  padding: 10px 12px;
  border-radius: 10px;
  background: #f8fafc;
  border: 1px solid rgba(148, 163, 184, 0.16);
  display: grid;
  gap: 6px;
}

.route-summary-text {
  font-size: 13px;
  line-height: 1.6;
  color: #334155;
}

.steps-toggle-btn {
  border: none;
  padding: 0;
  background: transparent;
  color: #0f766e;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.steps-toggle-btn:hover {
  text-decoration: underline;
}

.route-steps-list {
  margin: 6px 0 0;
  padding-left: 18px;
  font-size: 12px;
  color: #64748b;
  line-height: 1.65;
}

.attraction-list {
  display: grid;
  gap: 10px;
}

/* 景点卡片 */
.agent-attraction {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  padding: 12px;
  border-radius: 12px;
  border: 1px solid rgba(148, 163, 184, 0.2);
  background: #ffffff;
  cursor: pointer;
  transition: all 0.18s ease;
}

.agent-attraction:hover {
  border-color: rgba(20, 184, 166, 0.42);
  background: rgba(240, 253, 250, 0.45);
}

.agent-attraction.is-selected {
  border-color: #14b8a6;
  background: rgba(240, 253, 250, 0.78);
  box-shadow: 0 6px 16px rgba(20, 184, 166, 0.12);
}

.agent-attraction.is-dragging {
  opacity: 0.48;
}

.agent-attraction.is-drag-over {
  background: rgba(20, 184, 166, 0.12);
  outline: 1.5px dashed #14b8a6;
}

.attraction-main {
  display: flex;
  gap: 10px;
  min-width: 0;
  flex: 1;
}

.drag-column {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  flex: none;
}

.drag-handle {
  display: grid;
  place-items: center;
  height: 20px;
  color: #94a3b8;
  cursor: grab;
}

.drag-handle:active {
  cursor: grabbing;
}

.attraction-order {
  width: 24px;
  height: 24px;
  display: grid;
  place-items: center;
  border-radius: 8px;
  background: linear-gradient(135deg, #14b8a6, #0f766e);
  color: #fff;
  font-size: 12px;
  font-weight: 700;
}

.attraction-thumb {
  width: 64px;
  height: 64px;
  border-radius: 10px;
  overflow: hidden;
  flex: none;
  background: linear-gradient(135deg, #ccfbf1, #e0f2fe);
  border: 1px solid rgba(15, 118, 110, 0.1);
}

.attraction-thumb.has-image {
  cursor: zoom-in;
}

.attraction-thumb img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.thumb-placeholder {
  width: 100%;
  height: 100%;
  display: grid;
  place-items: center;
  color: #0f766e;
}

.attraction-copy {
  display: grid;
  gap: 5px;
  min-width: 0;
  flex: 1;
}

.attraction-heading {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.attraction-heading strong {
  font-size: 14.5px;
  color: #0f172a;
}

.attraction-copy p {
  margin: 0;
  font-size: 12.5px;
  color: #475569;
  line-height: 1.55;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.attraction-meta-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  margin-top: 2px;
}

.meta-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: 6px;
  background: #f1f5f9;
  color: #475569;
  font-size: 11.5px;
}

.meta-badge.is-located {
  background: rgba(20, 184, 166, 0.1);
  color: #0f766e;
}

.meta-badge.is-unlocated {
  background: rgba(245, 158, 11, 0.12);
  color: #b45309;
}

.mini-meta {
  font-size: 12px;
  color: #64748b;
}

.cross-day-row {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 2px;
}

.attraction-tools {
  display: flex;
  flex-direction: column;
  gap: 5px;
  flex: none;
}

.attraction-tools :deep(.el-button + .el-button) {
  margin-left: 0;
}

/* 底部输入区 */
.input-area {
  padding: 12px 20px 16px;
  border-top: 1px solid rgba(15, 118, 110, 0.08);
  background: rgba(248, 250, 252, 0.85);
  flex: none;
}

.composer-box {
  border: 1px solid rgba(15, 118, 110, 0.18);
  border-radius: 12px;
  padding: 8px 10px;
  background: #ffffff;
  transition: border-color 0.2s ease, box-shadow 0.2s ease;
}

.composer-box:focus-within {
  border-color: #14b8a6;
  box-shadow: 0 0 0 3px rgba(20, 184, 166, 0.12);
}

.composer-box :deep(.el-textarea__inner) {
  box-shadow: none !important;
  padding: 4px 2px;
  background: transparent;
}

.input-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 6px;
}

.composer-tip {
  font-size: 12px;
}

/* 右侧地图区 */
.map-panel {
  position: relative;
  display: flex;
  flex-direction: column;
  background: rgba(240, 253, 250, 0.56);
}

.map-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 14px 20px;
  background: rgba(255, 255, 255, 0.88);
  border-bottom: 1px solid rgba(15, 118, 110, 0.08);
  flex: none;
}

.map-toolbar-title h3 {
  margin: 0;
  font-size: 15.5px;
  font-weight: 700;
  color: #0f172a;
}

.map-toolbar-title p {
  margin: 2px 0 0;
  font-size: 12px;
}

.map-toolbar-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.map-surface {
  position: relative;
  flex: 1;
  min-height: 460px;
}

.map-floating-status {
  position: absolute;
  top: 14px;
  left: 14px;
  z-index: 5;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 7px 14px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.94);
  backdrop-filter: blur(8px);
  border: 1px solid rgba(20, 184, 166, 0.25);
  color: #0f766e;
  font-size: 12.5px;
  font-weight: 600;
  box-shadow: 0 8px 20px rgba(15, 23, 42, 0.08);
}

.map-empty {
  position: absolute;
  inset: 22px;
  display: grid;
  place-items: center;
  border: 1.5px dashed rgba(20, 184, 166, 0.3);
  border-radius: 14px;
  z-index: 2;
  pointer-events: none;
  background: rgba(255, 255, 255, 0.72);
  backdrop-filter: blur(6px);
}

.map-empty-inner {
  max-width: 300px;
  text-align: center;
  display: grid;
  justify-items: center;
  gap: 8px;
  padding: 16px;
}

.map-empty-inner strong {
  font-size: 16px;
  color: #0f172a;
}

.map-empty-inner p {
  font-size: 13px;
  line-height: 1.65;
  color: #64748b;
}

.empty-day {
  padding: 14px 0 4px;
}

/* 添加景点弹窗 */
.add-search-bar {
  display: flex;
  gap: 10px;
  margin-bottom: 14px;
}

.candidate-list {
  display: grid;
  gap: 10px;
  max-height: 240px;
  overflow: auto;
  padding-right: 4px;
}

.candidate-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 12px;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.22);
  background: #f8fafc;
}

.candidate-info {
  min-width: 0;
}

.candidate-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
}

.candidate-info p {
  margin: 0;
  font-size: 12px;
  line-height: 1.5;
}

.custom-grid {
  display: grid;
  grid-template-columns: 1fr 180px;
  gap: 12px;
}

@media (max-width: 1240px) {
  .agent-layout {
    grid-template-columns: 1fr;
    height: auto;
    min-height: 0;
  }

  .chat-panel {
    border-right: none;
    border-bottom: 1px solid rgba(15, 118, 110, 0.1);
  }

  .panel-scroll-body {
    max-height: 62vh;
  }

  .map-surface {
    min-height: 440px;
  }
}

@media (max-width: 760px) {
  .panel-top-bar,
  .panel-scroll-body,
  .input-area,
  .map-toolbar {
    padding-left: 14px;
    padding-right: 14px;
  }

  .preset-grid,
  .custom-grid {
    grid-template-columns: 1fr;
  }

  .composer-tip {
    display: none;
  }

  .agent-attraction {
    flex-direction: column;
  }

  .attraction-tools {
    width: 100%;
    flex-direction: row;
    justify-content: flex-end;
  }

  .map-toolbar-actions {
    width: 100%;
    justify-content: space-between;
  }
}
</style>
