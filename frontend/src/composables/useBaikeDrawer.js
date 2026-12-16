import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import api, { ROUTE_REQUEST_TIMEOUT } from '@/services/api'
import { buildAmapUrl, buildBaikeKeyword, buildBaikeUrl } from '@/utils/baike'

export function useBaikeDrawer() {
  const baikeVisible = ref(false)
  const baikeTitle = ref('')
  const baikeUrl = ref('')
  const amapUrl = ref('')
  const guideLoading = ref(false)
  const guideData = ref(null)
  let requestSeq = 0

  async function openBaikeDetail(name, city = '', extra = null) {
    const keyword = buildBaikeKeyword(name)
    const fallbackBaikeUrl = buildBaikeUrl(keyword)
    if (!keyword || !fallbackBaikeUrl) {
      ElMessage.warning('当前景点暂时无法打开详情')
      return false
    }

    const seq = ++requestSeq
    baikeTitle.value = keyword
    baikeUrl.value = fallbackBaikeUrl
    amapUrl.value = buildAmapUrl(keyword, city, extra?.longitude, extra?.latitude)
    guideData.value = {
      attractionId: extra?.attractionId || extra?.id || null,
      name: keyword,
      city: city || extra?.city || '',
      description: extra?.description || '',
      suggestedHours: extra?.suggestedHours || extra?.playTime || null,
      longitude: extra?.longitude ?? null,
      latitude: extra?.latitude ?? null,
      photos: extra?.imageUrl ? [extra.imageUrl] : [],
      highlights: [],
      tips: [],
      nearbyFood: [],
      transportAdvice: '',
      aiGenerated: false,
      baikeUrl: fallbackBaikeUrl,
      amapUrl: amapUrl.value,
    }
    baikeVisible.value = true
    guideLoading.value = true

    try {
      const data = await api.get('/attraction/guide', {
        params: {
          name: keyword,
          city: city || extra?.city || undefined,
          attractionId: extra?.attractionId || extra?.id || undefined,
        },
        timeout: ROUTE_REQUEST_TIMEOUT,
      })
      if (seq !== requestSeq) {
        return true
      }
      if (data) {
        guideData.value = {
          ...guideData.value,
          ...data,
          photos: data.photos?.length ? data.photos : guideData.value.photos,
        }
        if (data.baikeUrl) {
          baikeUrl.value = data.baikeUrl
        }
        if (data.amapUrl) {
          amapUrl.value = data.amapUrl
        }
      }
    } catch {
      // 保留已有本地基础信息，同时底部仍提供外链跳转
    } finally {
      if (seq === requestSeq) {
        guideLoading.value = false
      }
    }
    return true
  }

  return {
    baikeVisible,
    baikeTitle,
    baikeUrl,
    amapUrl,
    guideLoading,
    guideData,
    openBaikeDetail,
  }
}
