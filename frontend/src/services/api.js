import axios from 'axios'
import { ElMessage } from 'element-plus'

export const API_BASE_URL = import.meta.env.VITE_API_BASE_URL || '/api'
export const AI_REQUEST_TIMEOUT = 120000
export const ROUTE_REQUEST_TIMEOUT = 60000

const api = axios.create({
  baseURL: API_BASE_URL,
  timeout: 30000,
})

api.interceptors.response.use(
  (response) => {
    const payload = response.data
    if (payload?.code === 200) {
      return payload.data
    }
    const err = new Error(payload?.message || '请求失败')
    err.notified = true
    ElMessage.error(err.message)
    return Promise.reject(err)
  },
  (error) => {
    const message = error.response?.data?.message || error.message || '网络异常'
    error.notified = true
    ElMessage.error(message)
    return Promise.reject(error)
  },
)

/**
 * 通过 POST + SSE 流式获取 AI 行程规划进度与结果；若服务端不支持流式则自动降级到同步接口。
 */
export async function streamAiGenerate(payload, { onProgress, timeout = AI_REQUEST_TIMEOUT } = {}) {
  const controller = new AbortController()
  const timer = window.setTimeout(() => controller.abort(), timeout)

  try {
    const base = API_BASE_URL.replace(/\/+$/, '')
    const response = await fetch(`${base}/itinerary/ai/generate/stream`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Accept: 'text/event-stream',
      },
      body: JSON.stringify(payload),
      signal: controller.signal,
    })

    if (response.status === 404 || response.status === 405) {
      return api.post('/itinerary/ai/generate', payload, { timeout })
    }

    if (!response.ok || !response.body) {
      let message = `请求失败（HTTP ${response.status}）`
      try {
        const text = await response.text()
        const parsed = JSON.parse(text)
        if (parsed?.message) {
          message = parsed.message
        }
      } catch {
        // ignore non-json error response
      }
      throw new Error(message)
    }

    const contentType = response.headers.get('content-type') || ''
    if (!contentType.includes('text/event-stream')) {
      const json = await response.json()
      if (json?.code === 200) {
        return json.data
      }
      throw new Error(json?.message || '生成行程失败')
    }

    const reader = response.body.getReader()
    const decoder = new TextDecoder('utf-8')
    let buffer = ''
    let finalResult = null
    let streamError = null

    const processBlock = (rawBlock) => {
      const block = rawBlock.replace(/\r\n/g, '\n').trim()
      if (!block) {
        return
      }
      let eventName = 'message'
      const dataLines = []
      for (const line of block.split('\n')) {
        if (line.startsWith('event:')) {
          eventName = line.slice(6).trim()
        } else if (line.startsWith('data:')) {
          dataLines.push(line.slice(5).trim())
        }
      }
      if (!dataLines.length) {
        return
      }
      const rawData = dataLines.join('\n')
      let parsedData = rawData
      try {
        parsedData = JSON.parse(rawData)
      } catch {
        // keep plain string
      }

      if (eventName === 'progress') {
        onProgress?.(parsedData)
      } else if (eventName === 'result') {
        finalResult = parsedData
      } else if (eventName === 'error') {
        streamError = new Error(parsedData?.message || '生成行程失败')
      }
    }

    while (true) {
      const { value, done } = await reader.read()
      if (done) {
        buffer += decoder.decode()
        break
      }
      buffer += decoder.decode(value, { stream: true })
      const normalized = buffer.replace(/\r\n/g, '\n')
      const parts = normalized.split('\n\n')
      buffer = parts.pop() || ''
      for (const part of parts) {
        processBlock(part)
      }
    }

    if (buffer.trim()) {
      processBlock(buffer)
    }

    if (streamError) {
      throw streamError
    }
    if (!finalResult) {
      throw new Error('流式响应提前结束，未收到行程结果')
    }
    return finalResult
  } catch (error) {
    if (error.name === 'AbortError') {
      throw new Error('AI 规划响应超时，请稍后重试')
    }
    throw error
  } finally {
    window.clearTimeout(timer)
  }
}

export default api
