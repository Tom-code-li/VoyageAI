<script setup>
import { computed } from 'vue'
import { Clock, Location, Phone, Star, Ticket } from '@element-plus/icons-vue'

const props = defineProps({
  modelValue: {
    type: Boolean,
    default: false,
  },
  title: {
    type: String,
    default: '景点详情',
  },
  url: {
    type: String,
    default: '',
  },
  amapUrl: {
    type: String,
    default: '',
  },
  loading: {
    type: Boolean,
    default: false,
  },
  guide: {
    type: Object,
    default: null,
  },
})

const emit = defineEmits(['update:modelValue'])

const drawerVisible = computed({
  get: () => props.modelValue,
  set: (value) => emit('update:modelValue', value),
})

const photos = computed(() => (props.guide?.photos || []).filter(Boolean))
const tags = computed(() => {
  const raw = props.guide?.tag || ''
  return raw
    .split(/[;；,，|]/)
    .map((item) => item.trim())
    .filter(Boolean)
    .slice(0, 6)
})

function openExternal(targetUrl) {
  if (!targetUrl) {
    return
  }
  window.open(targetUrl, '_blank', 'noopener,noreferrer')
}
</script>

<template>
  <el-drawer
    v-model="drawerVisible"
    class="guide-drawer"
    direction="rtl"
    size="540px"
    append-to-body
  >
    <template #header>
      <div class="guide-drawer-header">
        <div>
          <div class="guide-title-row">
            <h3>{{ guide?.name || title || '景点详情' }}</h3>
            <el-tag v-if="guide?.city" size="small" effect="plain" type="success">{{ guide.city }}</el-tag>
            <el-tag v-if="guide?.aiGenerated" size="small" effect="light" type="primary">AI 攻略</el-tag>
          </div>
          <p>聚合本地图鉴、高德 POI 实景信息与游玩攻略，不再依赖易受限的外部 iframe。</p>
        </div>
      </div>
    </template>

    <div class="guide-drawer-body" v-loading="loading">
      <div v-if="photos.length" class="guide-media-box">
        <el-carousel v-if="photos.length > 1" height="210px" indicator-position="outside">
          <el-carousel-item v-for="(img, idx) in photos" :key="`${img}-${idx}`">
            <img :src="img" :alt="guide?.name || title" class="guide-photo" />
          </el-carousel-item>
        </el-carousel>
        <img v-else :src="photos[0]" :alt="guide?.name || title" class="guide-photo single" />
      </div>

      <div class="guide-metrics">
        <div v-if="guide?.rating" class="metric-pill">
          <el-icon><Star /></el-icon>
          <span>评分 {{ guide.rating }}</span>
        </div>
        <div v-if="guide?.cost" class="metric-pill">
          <el-icon><Ticket /></el-icon>
          <span>参考消费 ¥{{ guide.cost }}</span>
        </div>
        <div v-if="guide?.suggestedHours" class="metric-pill">
          <el-icon><Clock /></el-icon>
          <span>建议游玩 {{ guide.suggestedHours }} 小时</span>
        </div>
      </div>

      <div v-if="tags.length" class="guide-tags">
        <el-tag v-for="tag in tags" :key="tag" size="small" effect="plain" type="info">{{ tag }}</el-tag>
      </div>

      <section v-if="guide?.description" class="guide-card">
        <h4>景点简介</h4>
        <p>{{ guide.description }}</p>
      </section>

      <section v-if="guide?.address || guide?.openTime || guide?.tel || (guide?.longitude && guide?.latitude)" class="guide-card">
        <h4>高德 POI 实用信息</h4>
        <div class="poi-meta-list">
          <div v-if="guide.address" class="poi-meta-row">
            <el-icon><Location /></el-icon>
            <span><strong>地址：</strong>{{ guide.address }}</span>
          </div>
          <div v-if="guide.openTime" class="poi-meta-row">
            <el-icon><Clock /></el-icon>
            <span><strong>开放时间：</strong>{{ guide.openTime }}</span>
          </div>
          <div v-if="guide.tel" class="poi-meta-row">
            <el-icon><Phone /></el-icon>
            <span><strong>联系电话：</strong>{{ guide.tel }}</span>
          </div>
          <div v-if="guide.longitude && guide.latitude" class="poi-meta-row muted">
            <el-icon><Location /></el-icon>
            <span><strong>经纬度：</strong>{{ guide.longitude }}, {{ guide.latitude }}</span>
          </div>
        </div>
      </section>

      <section v-if="guide?.highlights?.length" class="guide-card">
        <h4>必看亮点</h4>
        <ul class="guide-list">
          <li v-for="(item, idx) in guide.highlights" :key="`hl-${idx}`">{{ item }}</li>
        </ul>
      </section>

      <section v-if="guide?.tips?.length" class="guide-card warn-card">
        <h4>避坑与游览建议</h4>
        <ul class="guide-list">
          <li v-for="(item, idx) in guide.tips" :key="`tip-${idx}`">{{ item }}</li>
        </ul>
      </section>

      <section v-if="guide?.nearbyFood?.length" class="guide-card">
        <h4>周边美食与体验</h4>
        <ul class="guide-list">
          <li v-for="(item, idx) in guide.nearbyFood" :key="`food-${idx}`">{{ item }}</li>
        </ul>
      </section>

      <section v-if="guide?.transportAdvice" class="guide-card">
        <h4>交通抵达建议</h4>
        <p>{{ guide.transportAdvice }}</p>
      </section>

      <div class="guide-footer-actions">
        <el-button type="primary" plain :disabled="!url" @click="openExternal(url)">
          去百度百科查看
        </el-button>
        <el-button type="success" plain :disabled="!amapUrl" @click="openExternal(amapUrl)">
          在高德地图打开
        </el-button>
      </div>
    </div>
  </el-drawer>
</template>

<style scoped>
.guide-drawer-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.guide-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.guide-drawer-header h3 {
  margin: 0;
  font-size: 20px;
  color: #0f172a;
}

.guide-drawer-header p {
  margin: 6px 0 0;
  font-size: 13px;
  color: #64748b;
  line-height: 1.5;
}

.guide-drawer-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding-bottom: 12px;
}

.guide-media-box {
  border-radius: 12px;
  overflow: hidden;
  background: #f1f5f9;
}

.guide-photo {
  width: 100%;
  height: 210px;
  object-fit: cover;
  display: block;
}

.guide-photo.single {
  border-radius: 12px;
}

.guide-metrics {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.metric-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 12px;
  border-radius: 999px;
  background: rgba(20, 184, 166, 0.1);
  color: #0f766e;
  font-size: 13px;
  font-weight: 500;
}

.guide-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.guide-card {
  padding: 14px 16px;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.18);
  background: #f8fafc;
}

.guide-card.warn-card {
  background: rgba(254, 243, 199, 0.42);
  border-color: rgba(245, 158, 11, 0.24);
}

.guide-card h4 {
  margin: 0 0 8px;
  font-size: 15px;
  color: #0f172a;
}

.guide-card p {
  margin: 0;
  font-size: 14px;
  color: #334155;
  line-height: 1.7;
}

.poi-meta-list {
  display: grid;
  gap: 8px;
}

.poi-meta-row {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  font-size: 13px;
  color: #334155;
  line-height: 1.6;
}

.poi-meta-row .el-icon {
  margin-top: 3px;
  color: #14b8a6;
  flex: none;
}

.poi-meta-row.muted {
  color: #64748b;
}

.guide-list {
  margin: 0;
  padding-left: 18px;
  display: grid;
  gap: 6px;
  font-size: 14px;
  color: #334155;
  line-height: 1.65;
}

.guide-footer-actions {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  padding-top: 4px;
}

.guide-drawer :deep(.el-drawer__header) {
  margin-bottom: 0;
  padding: 20px 24px 12px;
}

.guide-drawer :deep(.el-drawer__body) {
  padding: 8px 24px 20px;
}

@media (max-width: 640px) {
  .guide-drawer {
    width: 92% !important;
  }
}
</style>
