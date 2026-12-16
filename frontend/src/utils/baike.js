export function buildBaikeKeyword(name) {
  return `${name || ''}`.trim()
}

export function buildBaikeUrl(name) {
  const keyword = buildBaikeKeyword(name)
  return keyword
    ? `https://baike.baidu.com/item/${encodeURIComponent(keyword)}`
    : ''
}

export function buildAmapUrl(name, city = '', longitude = null, latitude = null) {
  const keyword = buildBaikeKeyword(name)
  if (!keyword) {
    return ''
  }
  if (longitude != null && latitude != null && `${longitude}` !== '' && `${latitude}` !== '') {
    return `https://uri.amap.com/marker?position=${encodeURIComponent(`${longitude},${latitude}`)}&name=${encodeURIComponent(keyword)}`
  }
  return `https://ditu.amap.com/search?query=${encodeURIComponent(`${city || ''}${keyword}`)}`
}

export function openBaikePage(name) {
  const url = buildBaikeUrl(name)
  if (!url) {
    return false
  }
  window.open(url, '_blank', 'noopener,noreferrer')
  return true
}
