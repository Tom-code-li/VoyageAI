import AMapLoader from '@amap/amap-jsapi-loader'
import { ElMessage } from 'element-plus'

let cachedAmapPromise = null

/**
 * 统一加载高德 JSAPI 2.0，自动注入安全密钥（securityJsCode 或代理 serviceHost）。
 */
export async function loadAmap({ plugins = ['AMap.Scale', 'AMap.ToolBar'], silent = false } = {}) {
  const key = import.meta.env.VITE_AMAP_JS_KEY
  if (!key) {
    if (!silent) {
      ElMessage.warning('未配置高德地图 JS Key，地图区域暂不可用')
    }
    return null
  }

  const serviceHost = import.meta.env.VITE_AMAP_SERVICE_HOST
  const securityJsCode = import.meta.env.VITE_AMAP_SECURITY_JS_CODE
  if (serviceHost) {
    window._AMapSecurityConfig = { serviceHost }
  } else if (securityJsCode) {
    window._AMapSecurityConfig = { securityJsCode }
  } else {
    console.warn('[VoyageAI] 未配置 VITE_AMAP_SECURITY_JS_CODE 或 VITE_AMAP_SERVICE_HOST，高德 JS API 2.0 新申请 Key 可能鉴权失败')
  }

  if (window.AMap) {
    return window.AMap
  }
  if (!cachedAmapPromise) {
    cachedAmapPromise = AMapLoader.load({
      key,
      version: '2.0',
      plugins,
    }).catch((error) => {
      cachedAmapPromise = null
      console.error('[VoyageAI] 高德地图加载失败:', error)
      if (!silent) {
        ElMessage.warning('高德地图加载失败，请检查 JS Key 与安全密钥配置')
      }
      return null
    })
  }
  return cachedAmapPromise
}
