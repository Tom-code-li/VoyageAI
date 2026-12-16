package com.example.travelassistant.service.amap;

import com.example.travelassistant.config.AmapProperties;
import com.example.travelassistant.dto.AiTravelPlanDTO;
import com.example.travelassistant.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 高德 Web Service 统一客户端。
 * 封装 POI 基础/商业详情搜索、多出行方式路径规划（驾车/公交/步行/骑行）、城市编码、距离测算与天气查询，并内置 Caffeine 缓存。
 */
@Slf4j
@Component
public class AmapClient {

    private final RestClient amapRestClient;
    private final AmapProperties amapProperties;
    private final Cache<String, PoiMetadata> poiCache;
    private final Cache<String, List<PoiMetadata>> poiListCache;
    private final Cache<String, PoiDetailInfo> poiDetailCache;
    private final Cache<String, JsonNode> routeCache;
    private final Cache<String, Map<String, Object>> weatherCache;
    private final Cache<String, String> cityCodeCache;

    public AmapClient(@Qualifier("amapRestClient") RestClient amapRestClient, AmapProperties amapProperties) {
        this.amapRestClient = amapRestClient;
        this.amapProperties = amapProperties;
        long poiTtl = Math.max(1, amapProperties.getPoiCacheTtlMinutes());
        this.poiCache = Caffeine.newBuilder()
                .maximumSize(5_000)
                .expireAfterWrite(Duration.ofMinutes(poiTtl))
                .build();
        this.poiListCache = Caffeine.newBuilder()
                .maximumSize(2_000)
                .expireAfterWrite(Duration.ofMinutes(poiTtl))
                .build();
        this.poiDetailCache = Caffeine.newBuilder()
                .maximumSize(2_000)
                .expireAfterWrite(Duration.ofMinutes(poiTtl))
                .build();
        this.routeCache = Caffeine.newBuilder()
                .maximumSize(3_000)
                .expireAfterWrite(Duration.ofMinutes(Math.max(1, amapProperties.getRouteCacheTtlMinutes())))
                .build();
        this.weatherCache = Caffeine.newBuilder()
                .maximumSize(500)
                .expireAfterWrite(Duration.ofMinutes(Math.max(5, amapProperties.getWeatherCacheTtlMinutes())))
                .build();
        this.cityCodeCache = Caffeine.newBuilder()
                .maximumSize(1_000)
                .expireAfterWrite(Duration.ofHours(24))
                .build();
    }

    public boolean isConfigured() {
        return StringUtils.isNotBlank(amapProperties.getWebServiceKey());
    }

    /**
     * 搜索单个景点最匹配的 POI 元数据（带缓存）。
     */
    public PoiMetadata searchPoi(String city, String attractionName) {
        if (!isConfigured() || StringUtils.isBlank(attractionName)) {
            return PoiMetadata.empty();
        }
        String normalizedCity = StringUtils.trimToEmpty(city);
        String normalizedName = attractionName.trim();
        String cacheKey = normalizedCity + "::" + normalizedName;
        PoiMetadata cached = poiCache.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }
        List<PoiMetadata> candidates = searchPois(normalizedCity, normalizedName, 1);
        PoiMetadata result = candidates.isEmpty() ? PoiMetadata.empty() : candidates.get(0);
        if (result.hasCoordinates() || StringUtils.isNotBlank(result.standardName())) {
            poiCache.put(cacheKey, result);
        }
        return result;
    }

    /**
     * 查询单个景点的完整商业 POI 详情（含评分、人均消费、营业时间、电话、多图），供结构化详情抽屉使用。
     */
    public PoiDetailInfo searchPoiDetail(String city, String attractionName) {
        if (!isConfigured() || StringUtils.isBlank(attractionName)) {
            return PoiDetailInfo.empty();
        }
        String normalizedCity = StringUtils.trimToEmpty(city);
        String normalizedName = attractionName.trim();
        String cacheKey = normalizedCity + "::" + normalizedName;
        PoiDetailInfo cached = poiDetailCache.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }
        try {
            String queryKeyword = normalizedName.startsWith(normalizedCity)
                    ? normalizedName
                    : normalizedCity + normalizedName;
            JsonNode response = amapRestClient.get()
                    .uri("https://restapi.amap.com/v5/place/text?keywords={keywords}&region={region}&key={key}&show_fields={fields}&page_size=1",
                            queryKeyword, normalizedCity, amapProperties.getWebServiceKey(), "business,photos")
                    .retrieve()
                    .body(JsonNode.class);

            if (response == null || !"1".equals(response.path("status").asText())) {
                log.warn("高德 POI 详情查询失败: city={}, name={}, info={}",
                        normalizedCity, normalizedName, response == null ? "空响应" : response.path("info").asText());
                return PoiDetailInfo.empty();
            }
            JsonNode pois = response.path("pois");
            if (!pois.isArray() || pois.isEmpty()) {
                return PoiDetailInfo.empty();
            }
            PoiDetailInfo detail = parsePoiDetailNode(pois.get(0), normalizedCity);
            if (detail.hasData()) {
                poiDetailCache.put(cacheKey, detail);
            }
            return detail;
        } catch (Exception exception) {
            log.warn("高德 POI 详情查询异常: city={}, name={}, error={}", normalizedCity, normalizedName, exception.getMessage());
            return PoiDetailInfo.empty();
        }
    }

    /**
     * 批量搜索城市下的候选 POI（供 AI Tool Calling 与前端手动加点搜索使用，带缓存）。
     */
    public List<PoiMetadata> searchPois(String city, String keyword, int limit) {
        if (!isConfigured() || StringUtils.isBlank(keyword)) {
            return Collections.emptyList();
        }
        int safeLimit = Math.max(1, Math.min(10, limit));
        String normalizedCity = StringUtils.trimToEmpty(city);
        String normalizedKeyword = keyword.trim();
        String cacheKey = normalizedCity + "::" + normalizedKeyword + "::" + safeLimit;
        List<PoiMetadata> cached = poiListCache.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }

        try {
            String queryKeyword = normalizedKeyword.startsWith(normalizedCity)
                    ? normalizedKeyword
                    : normalizedCity + normalizedKeyword;
            JsonNode response = amapRestClient.get()
                    .uri("https://restapi.amap.com/v5/place/text?keywords={keywords}&region={region}&key={key}&show_fields={fields}&page_size={pageSize}",
                            queryKeyword, normalizedCity, amapProperties.getWebServiceKey(), "photos", safeLimit)
                    .retrieve()
                    .body(JsonNode.class);

            if (response == null) {
                log.warn("高德 POI 搜索返回空响应: city={}, keyword={}", normalizedCity, normalizedKeyword);
                return Collections.emptyList();
            }
            if (!"1".equals(response.path("status").asText())) {
                log.warn("高德 POI 搜索失败: city={}, keyword={}, info={}, infocode={}",
                        normalizedCity, normalizedKeyword, response.path("info").asText(), response.path("infocode").asText());
                return Collections.emptyList();
            }

            JsonNode poisNode = response.path("pois");
            if (!poisNode.isArray() || poisNode.isEmpty()) {
                return Collections.emptyList();
            }

            List<PoiMetadata> results = new ArrayList<>();
            for (JsonNode poi : poisNode) {
                results.add(parsePoiNode(poi));
                if (results.size() >= safeLimit) {
                    break;
                }
            }
            poiListCache.put(cacheKey, results);
            return results;
        } catch (Exception exception) {
            log.warn("高德 POI 搜索异常: city={}, keyword={}, error={}", normalizedCity, normalizedKeyword, exception.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * 调高德 v5 驾车路线规划 API（支持多途经点，带缓存）。
     */
    public JsonNode fetchDrivingRoute(List<AiTravelPlanDTO.AttractionPlanItemDTO> attractions) {
        if (!isConfigured()) {
            throw new BusinessException("未配置高德 Web 服务 Key");
        }
        String origin = joinCoordinate(attractions.get(0));
        String destination = joinCoordinate(attractions.get(attractions.size() - 1));
        String waypoints = attractions.size() > 2
                ? attractions.subList(1, attractions.size() - 1).stream()
                .map(this::joinCoordinate)
                .collect(Collectors.joining("|"))
                : "";

        String cacheKey = "driving::" + origin + "->" + destination + "|" + waypoints;
        JsonNode cached = routeCache.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }

        StringBuilder uri = new StringBuilder(
                "https://restapi.amap.com/v5/direction/driving?key={key}&origin={origin}&destination={destination}&show_fields={showFields}");
        String showFields = "cost,navi,polyline";
        JsonNode response;
        if (StringUtils.isNotBlank(waypoints)) {
            uri.append("&waypoints={waypoints}");
            response = amapRestClient.get()
                    .uri(uri.toString(), amapProperties.getWebServiceKey(), origin, destination, showFields, waypoints)
                    .retrieve()
                    .body(JsonNode.class);
        } else {
            response = amapRestClient.get()
                    .uri(uri.toString(), amapProperties.getWebServiceKey(), origin, destination, showFields)
                    .retrieve()
                    .body(JsonNode.class);
        }
        return cacheIfSuccess(cacheKey, response, "驾车");
    }

    /**
     * 调高德 v5 步行路线规划 API（单段起点到终点，带缓存）。
     */
    public JsonNode fetchWalkingSegment(AiTravelPlanDTO.AttractionPlanItemDTO originItem,
                                        AiTravelPlanDTO.AttractionPlanItemDTO destinationItem) {
        if (!isConfigured()) {
            throw new BusinessException("未配置高德 Web 服务 Key");
        }
        String origin = joinCoordinate(originItem);
        String destination = joinCoordinate(destinationItem);
        String cacheKey = "walking::" + origin + "->" + destination;
        JsonNode cached = routeCache.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }
        JsonNode response = amapRestClient.get()
                .uri("https://restapi.amap.com/v5/direction/walking?key={key}&origin={origin}&destination={destination}&show_fields={showFields}",
                        amapProperties.getWebServiceKey(), origin, destination, "cost,navi,polyline")
                .retrieve()
                .body(JsonNode.class);
        return cacheIfSuccess(cacheKey, response, "步行");
    }

    /**
     * 调高德 v5 骑行路线规划 API（单段起点到终点，带缓存）。
     */
    public JsonNode fetchBicyclingSegment(AiTravelPlanDTO.AttractionPlanItemDTO originItem,
                                          AiTravelPlanDTO.AttractionPlanItemDTO destinationItem) {
        if (!isConfigured()) {
            throw new BusinessException("未配置高德 Web 服务 Key");
        }
        String origin = joinCoordinate(originItem);
        String destination = joinCoordinate(destinationItem);
        String cacheKey = "bicycling::" + origin + "->" + destination;
        JsonNode cached = routeCache.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }
        JsonNode response = amapRestClient.get()
                .uri("https://restapi.amap.com/v5/direction/bicycling?key={key}&origin={origin}&destination={destination}&show_fields={showFields}",
                        amapProperties.getWebServiceKey(), origin, destination, "cost,navi,polyline")
                .retrieve()
                .body(JsonNode.class);
        return cacheIfSuccess(cacheKey, response, "骑行");
    }

    /**
     * 调高德 v5 公交地铁综合规划 API（单段起点到终点，需城市编码 citycode，带缓存）。
     */
    public JsonNode fetchTransitSegment(String city,
                                        AiTravelPlanDTO.AttractionPlanItemDTO originItem,
                                        AiTravelPlanDTO.AttractionPlanItemDTO destinationItem) {
        if (!isConfigured()) {
            throw new BusinessException("未配置高德 Web 服务 Key");
        }
        String cityCode = resolveCityCode(city);
        if (StringUtils.isBlank(cityCode)) {
            log.warn("无法解析城市编码（citycode），公交规划将回退: city={}", city);
            return null;
        }
        String origin = joinCoordinate(originItem);
        String destination = joinCoordinate(destinationItem);
        String cacheKey = "transit::" + cityCode + "::" + origin + "->" + destination;
        JsonNode cached = routeCache.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }
        JsonNode response = amapRestClient.get()
                .uri("https://restapi.amap.com/v5/direction/transit/integrated?key={key}&origin={origin}&destination={destination}&city1={city1}&city2={city2}&show_fields={showFields}",
                        amapProperties.getWebServiceKey(), origin, destination, cityCode, cityCode, "cost,polyline")
                .retrieve()
                .body(JsonNode.class);
        return cacheIfSuccess(cacheKey, response, "公交地铁");
    }

    /**
     * 解析城市名称对应的高德 citycode（带 24h 缓存），用于公交路径规划。
     */
    public String resolveCityCode(String city) {
        String normalized = StringUtils.trimToEmpty(city);
        if (!isConfigured() || normalized.isEmpty()) {
            return null;
        }
        String cached = cityCodeCache.getIfPresent(normalized);
        if (cached != null) {
            return cached;
        }
        try {
            JsonNode response = amapRestClient.get()
                    .uri("https://restapi.amap.com/v3/config/district?keywords={city}&subdistrict=0&key={key}",
                            normalized, amapProperties.getWebServiceKey())
                    .retrieve()
                    .body(JsonNode.class);
            if (response != null && "1".equals(response.path("status").asText()) && response.path("districts").isArray()) {
                for (JsonNode district : response.path("districts")) {
                    String citycode = district.path("citycode").asText("");
                    if (StringUtils.isNotBlank(citycode) && !"[]".equals(citycode)) {
                        cityCodeCache.put(normalized, citycode);
                        return citycode;
                    }
                }
            }
        } catch (Exception exception) {
            log.warn("高德行政区划查询 citycode 异常: city={}, error={}", normalized, exception.getMessage());
        }
        return null;
    }

    /**
     * 批量测算多个起点到终点的驾车距离和时长（高德 v3 距离测量 API，失败或无 Key 时降级为 Haversine 球面估算）。
     */
    public List<Map<String, Object>> calculateDistances(String origins, String destination) {
        if (StringUtils.isBlank(origins) || StringUtils.isBlank(destination)) {
            return Collections.emptyList();
        }
        if (isConfigured()) {
            try {
                JsonNode response = amapRestClient.get()
                        .uri("https://restapi.amap.com/v3/distance?origins={origins}&destination={destination}&type=1&key={key}",
                                origins.trim(), destination.trim(), amapProperties.getWebServiceKey())
                        .retrieve()
                        .body(JsonNode.class);
                if (response != null && "1".equals(response.path("status").asText()) && response.path("results").isArray()) {
                    List<Map<String, Object>> results = new ArrayList<>();
                    for (JsonNode item : response.path("results")) {
                        Map<String, Object> entry = new LinkedHashMap<>();
                        entry.put("originId", item.path("origin_id").asText(""));
                        entry.put("distanceMeters", item.path("distance").asLong(0L));
                        entry.put("durationSeconds", item.path("duration").asLong(0L));
                        entry.put("source", "amap_driving");
                        results.add(entry);
                    }
                    if (!results.isEmpty()) {
                        return results;
                    }
                } else if (response != null) {
                    log.warn("高德距离测算返回失败: info={}, infocode={}",
                            response.path("info").asText(), response.path("infocode").asText());
                }
            } catch (Exception exception) {
                log.warn("高德距离测算调用异常，回退球面估算: error={}", exception.getMessage());
            }
        }
        return estimateDistancesByHaversine(origins, destination);
    }

    /**
     * 查询城市未来天气预报（高德 v3 天气接口，带缓存）。
     */
    public Map<String, Object> queryWeatherForecast(String city) {
        String normalizedCity = StringUtils.trimToEmpty(city);
        if (normalizedCity.isEmpty()) {
            return Map.of("available", false, "message", "城市名称为空");
        }
        if (!isConfigured()) {
            return Map.of("available", false, "city", normalizedCity, "message", "未配置高德 Web Service Key，暂无法获取实时天气");
        }

        Map<String, Object> cached = weatherCache.getIfPresent(normalizedCity);
        if (cached != null) {
            return cached;
        }

        try {
            JsonNode response = amapRestClient.get()
                    .uri("https://restapi.amap.com/v3/weather/weatherInfo?city={city}&extensions=all&key={key}",
                            normalizedCity, amapProperties.getWebServiceKey())
                    .retrieve()
                    .body(JsonNode.class);

            if (response == null || !"1".equals(response.path("status").asText())) {
                String info = response == null ? "空响应" : response.path("info").asText("未知错误");
                log.warn("高德天气查询失败: city={}, info={}", normalizedCity, info);
                return Map.of("available", false, "city", normalizedCity, "message", "天气查询失败: " + info);
            }

            JsonNode forecasts = response.path("forecasts");
            if (!forecasts.isArray() || forecasts.isEmpty()) {
                return Map.of("available", false, "city", normalizedCity, "message", "暂无该城市天气预报数据");
            }

            JsonNode first = forecasts.get(0);
            List<Map<String, Object>> casts = new ArrayList<>();
            for (JsonNode cast : first.path("casts")) {
                Map<String, Object> dayWeather = new LinkedHashMap<>();
                dayWeather.put("date", cast.path("date").asText(""));
                dayWeather.put("dayWeather", cast.path("dayweather").asText(""));
                dayWeather.put("nightWeather", cast.path("nightweather").asText(""));
                dayWeather.put("dayTemp", cast.path("daytemp").asText(""));
                dayWeather.put("nightTemp", cast.path("nighttemp").asText(""));
                dayWeather.put("dayWind", cast.path("daywind").asText(""));
                casts.add(dayWeather);
            }

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("available", true);
            result.put("city", first.path("city").asText(normalizedCity));
            result.put("reportTime", first.path("reporttime").asText(""));
            result.put("forecasts", casts);
            weatherCache.put(normalizedCity, result);
            return result;
        } catch (Exception exception) {
            log.warn("高德天气查询异常: city={}, error={}", normalizedCity, exception.getMessage());
            return Map.of("available", false, "city", normalizedCity, "message", "天气接口暂时不可用");
        }
    }

    public static BigDecimal scaleCoordinate(BigDecimal value) {
        if (value == null) {
            return null;
        }
        return value.setScale(6, RoundingMode.HALF_UP);
    }

    private JsonNode cacheIfSuccess(String cacheKey, JsonNode response, String modeLabel) {
        if (response == null) {
            log.warn("高德{}路线接口返回空响应: key={}", modeLabel, cacheKey);
            return null;
        }
        if (!"1".equals(response.path("status").asText())) {
            log.warn("高德{}路线规划失败: info={}, infocode={}",
                    modeLabel, response.path("info").asText(), response.path("infocode").asText());
            return response;
        }
        routeCache.put(cacheKey, response);
        return response;
    }

    private PoiMetadata parsePoiNode(JsonNode poi) {
        String standardName = StringUtils.trimToNull(poi.path("name").asText(""));
        String address = StringUtils.trimToNull(poi.path("address").asText(""));
        String imageUrl = extractPoiImageUrl(poi);
        BigDecimal[] coords = parseLocationCoords(poi.path("location").asText(""));
        return new PoiMetadata(standardName, coords[0], coords[1], imageUrl, address);
    }

    private PoiDetailInfo parsePoiDetailNode(JsonNode poi, String fallbackCity) {
        String standardName = StringUtils.trimToNull(poi.path("name").asText(""));
        String city = StringUtils.defaultIfBlank(poi.path("cityname").asText(""), fallbackCity);
        String address = StringUtils.trimToNull(poi.path("address").asText(""));
        BigDecimal[] coords = parseLocationCoords(poi.path("location").asText(""));

        JsonNode business = poi.path("business");
        String rating = StringUtils.trimToNull(business.path("rating").asText(""));
        String cost = StringUtils.trimToNull(business.path("cost").asText(""));
        String openTime = firstNonBlank(
                business.path("opentime_today").asText(""),
                business.path("opentime_week").asText(""));
        String tel = StringUtils.trimToNull(business.path("tel").asText(""));
        String tag = firstNonBlank(
                business.path("tag").asText(""),
                poi.path("type").asText(""));

        Set<String> photoSet = new LinkedHashSet<>();
        JsonNode photosNode = poi.path("photos");
        if (photosNode.isArray()) {
            for (JsonNode photo : photosNode) {
                String url = StringUtils.trimToNull(photo.path("url").asText(""));
                if (url != null) {
                    photoSet.add(url);
                }
                if (photoSet.size() >= 6) {
                    break;
                }
            }
        }
        return new PoiDetailInfo(
                standardName, city, address, coords[0], coords[1],
                rating, cost, openTime, tel, tag, new ArrayList<>(photoSet));
    }

    private BigDecimal[] parseLocationCoords(String location) {
        if (StringUtils.isBlank(location)) {
            return new BigDecimal[]{null, null};
        }
        String[] parts = location.split(",");
        if (parts.length != 2) {
            return new BigDecimal[]{null, null};
        }
        try {
            return new BigDecimal[]{
                    scaleCoordinate(new BigDecimal(parts[0].trim())),
                    scaleCoordinate(new BigDecimal(parts[1].trim()))
            };
        } catch (NumberFormatException exception) {
            log.warn("解析高德 POI 坐标失败: location={}", location);
            return new BigDecimal[]{null, null};
        }
    }

    private String extractPoiImageUrl(JsonNode poi) {
        JsonNode photos = poi.path("photos");
        if (photos.isArray() && !photos.isEmpty()) {
            String url = photos.get(0).path("url").asText("");
            return StringUtils.isBlank(url) ? null : url;
        }
        return null;
    }

    private String joinCoordinate(AiTravelPlanDTO.AttractionPlanItemDTO item) {
        return scaleCoordinate(item.getLongitude()) + "," + scaleCoordinate(item.getLatitude());
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private List<Map<String, Object>> estimateDistancesByHaversine(String origins, String destination) {
        double[] destCoord = parseCoordinatePair(destination);
        if (destCoord == null) {
            return Collections.emptyList();
        }
        String[] originList = origins.split("\\|");
        List<Map<String, Object>> results = new ArrayList<>();
        for (int i = 0; i < originList.length; i++) {
            double[] origCoord = parseCoordinatePair(originList[i]);
            if (origCoord == null) {
                continue;
            }
            long straightMeters = Math.round(haversineMeters(origCoord[1], origCoord[0], destCoord[1], destCoord[0]));
            long estimatedDriveMeters = Math.round(straightMeters * 1.3);
            long estimatedDurationSec = Math.max(60L, Math.round(estimatedDriveMeters / 8.33));
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("originId", String.valueOf(i + 1));
            entry.put("distanceMeters", estimatedDriveMeters);
            entry.put("durationSeconds", estimatedDurationSec);
            entry.put("source", "haversine_estimate");
            results.add(entry);
        }
        return results;
    }

    private double[] parseCoordinatePair(String pair) {
        if (StringUtils.isBlank(pair)) {
            return null;
        }
        String[] parts = pair.trim().split(",");
        if (parts.length != 2) {
            return null;
        }
        try {
            return new double[]{Double.parseDouble(parts[0].trim()), Double.parseDouble(parts[1].trim())};
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private double haversineMeters(double lat1, double lon1, double lat2, double lon2) {
        final double earthRadiusMeters = 6_371_000.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return earthRadiusMeters * c;
    }
}
