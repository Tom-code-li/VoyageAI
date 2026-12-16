package com.example.travelassistant.service.attraction;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.travelassistant.dto.AttractionCandidateVO;
import com.example.travelassistant.dto.AttractionGuideResponse;
import com.example.travelassistant.entity.Attraction;
import com.example.travelassistant.mapper.AttractionMapper;
import com.example.travelassistant.service.ai.AiTravelClient;
import com.example.travelassistant.service.amap.AmapClient;
import com.example.travelassistant.service.amap.PoiDetailInfo;
import com.example.travelassistant.service.amap.PoiMetadata;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 景点结构化详情抽屉与混合搜索服务。
 * 整合本地知识库、高德 POI 商业详情与 AI 攻略卡片（带 Caffeine 缓存），替代容易被拦截的百度百科 iframe。
 */
@Service
public class AttractionGuideService {

    private final AttractionMapper attractionMapper;
    private final AmapClient amapClient;
    private final AiTravelClient aiTravelClient;
    private final Cache<String, AttractionGuideResponse> guideCache;

    public AttractionGuideService(AttractionMapper attractionMapper,
                                  AmapClient amapClient,
                                  AiTravelClient aiTravelClient) {
        this.attractionMapper = attractionMapper;
        this.amapClient = amapClient;
        this.aiTravelClient = aiTravelClient;
        this.guideCache = Caffeine.newBuilder()
                .maximumSize(2_000)
                .expireAfterWrite(Duration.ofHours(6))
                .build();
    }

    /**
     * 获取景点结构化详情与攻略卡片（优先命中缓存）。
     */
    public AttractionGuideResponse getAttractionGuide(String name, String city, Long attractionId) {
        Attraction local = resolveLocalAttraction(name, city, attractionId);
        String resolvedName = firstNonBlank(name, local == null ? null : local.getName());
        String resolvedCity = firstNonBlank(city, local == null ? null : local.getCity());
        if (StringUtils.isBlank(resolvedName)) {
            return new AttractionGuideResponse();
        }

        String cacheKey = StringUtils.trimToEmpty(resolvedCity) + "::" + resolvedName.trim() + "::" + aiTravelClient.isAiReady();
        AttractionGuideResponse cached = guideCache.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }

        PoiDetailInfo poiDetail = amapClient.searchPoiDetail(resolvedCity, resolvedName);
        String displayName = firstNonBlank(local == null ? null : local.getName(), poiDetail.standardName(), resolvedName);
        String displayCity = firstNonBlank(resolvedCity, poiDetail.city());
        String description = firstNonBlank(
                local == null ? null : local.getDescription(),
                AttractionSyncService.buildDefaultDescription(StringUtils.defaultIfBlank(displayCity, "当地"), displayName));

        AttractionGuideResponse response = new AttractionGuideResponse();
        response.setAttractionId(local == null ? attractionId : local.getId());
        response.setName(displayName);
        response.setCity(displayCity);
        response.setDescription(description);
        response.setSuggestedHours(local != null && local.getPlayTime() != null ? local.getPlayTime() : new BigDecimal("2.0"));
        response.setReferenceCount(local == null ? null : local.getReferenceCount());
        response.setLongitude(firstNonNull(local == null ? null : local.getLongitude(), poiDetail.longitude()));
        response.setLatitude(firstNonNull(local == null ? null : local.getLatitude(), poiDetail.latitude()));

        response.setAddress(poiDetail.address());
        response.setRating(poiDetail.rating());
        response.setCost(poiDetail.cost());
        response.setOpenTime(poiDetail.openTime());
        response.setTel(poiDetail.tel());
        response.setTag(poiDetail.tag());

        Set<String> photoSet = new LinkedHashSet<>();
        if (local != null && StringUtils.isNotBlank(local.getImageUrl())) {
            photoSet.add(local.getImageUrl().trim());
        }
        if (poiDetail.photos() != null) {
            photoSet.addAll(poiDetail.photos());
        }
        response.setPhotos(new ArrayList<>(photoSet));

        Optional<JsonNode> aiGuide = aiTravelClient.generateAttractionGuide(displayCity, displayName, description, poiDetail);
        if (aiGuide.isPresent()) {
            applyAiGuide(response, aiGuide.get(), displayCity, displayName, poiDetail);
            response.setAiGenerated(true);
        } else {
            applyLocalFallbackGuide(response, displayCity, displayName, poiDetail);
            response.setAiGenerated(false);
        }

        response.setBaikeUrl(buildBaikeUrl(displayName));
        response.setAmapUrl(buildAmapUrl(displayName, displayCity, response.getLongitude(), response.getLatitude()));

        guideCache.put(cacheKey, response);
        return response;
    }

    /**
     * 融合本地图鉴与高德 POI 搜索候选景点，供规划工作台手动加点与编辑页快速补全。
     */
    public List<AttractionCandidateVO> searchCandidates(String city, String keyword, int limit) {
        String trimmedKeyword = StringUtils.trimToEmpty(keyword);
        String trimmedCity = StringUtils.trimToEmpty(city);
        if (trimmedKeyword.isEmpty()) {
            return Collections.emptyList();
        }
        int safeLimit = Math.max(1, Math.min(12, limit));

        Map<String, AttractionCandidateVO> merged = new LinkedHashMap<>();

        List<Attraction> locals = attractionMapper.selectList(new LambdaQueryWrapper<Attraction>()
                .eq(StringUtils.isNotBlank(trimmedCity), Attraction::getCity, trimmedCity)
                .like(Attraction::getName, trimmedKeyword)
                .orderByDesc(Attraction::getReferenceCount)
                .orderByDesc(Attraction::getId)
                .last("limit " + safeLimit));

        for (Attraction item : locals) {
            AttractionCandidateVO vo = new AttractionCandidateVO();
            vo.setAttractionId(item.getId());
            vo.setName(item.getName());
            vo.setCity(item.getCity());
            vo.setDescription(item.getDescription());
            vo.setSuggestedHours(item.getPlayTime() != null ? item.getPlayTime() : new BigDecimal("2.0"));
            vo.setLongitude(item.getLongitude());
            vo.setLatitude(item.getLatitude());
            vo.setImageUrl(item.getImageUrl());
            vo.setSource("LOCAL");
            merged.put(item.getName(), vo);
        }

        if (merged.size() < safeLimit && amapClient.isConfigured()) {
            List<PoiMetadata> pois = amapClient.searchPois(trimmedCity, trimmedKeyword, safeLimit);
            for (PoiMetadata poi : pois) {
                if (StringUtils.isBlank(poi.standardName()) || merged.containsKey(poi.standardName())) {
                    continue;
                }
                AttractionCandidateVO vo = new AttractionCandidateVO();
                vo.setName(poi.standardName());
                vo.setCity(trimmedCity);
                vo.setAddress(poi.address());
                vo.setDescription(AttractionSyncService.buildDefaultDescription(
                        StringUtils.defaultIfBlank(trimmedCity, "当地"), poi.standardName()));
                vo.setSuggestedHours(new BigDecimal("2.0"));
                vo.setLongitude(poi.longitude());
                vo.setLatitude(poi.latitude());
                vo.setImageUrl(poi.imageUrl());
                vo.setSource("AMAP");
                merged.put(poi.standardName(), vo);
                if (merged.size() >= safeLimit) {
                    break;
                }
            }
        }
        return new ArrayList<>(merged.values());
    }

    private Attraction resolveLocalAttraction(String name, String city, Long attractionId) {
        if (attractionId != null) {
            Attraction byId = attractionMapper.selectById(attractionId);
            if (byId != null) {
                return byId;
            }
        }
        if (StringUtils.isBlank(name)) {
            return null;
        }
        return attractionMapper.selectOne(new LambdaQueryWrapper<Attraction>()
                .eq(Attraction::getName, name.trim())
                .eq(StringUtils.isNotBlank(city), Attraction::getCity, StringUtils.trimToEmpty(city))
                .last("limit 1"));
    }

    private void applyAiGuide(AttractionGuideResponse response,
                              JsonNode aiNode,
                              String city,
                              String name,
                              PoiDetailInfo poiDetail) {
        List<String> highlights = readStringArray(aiNode.path("highlights"));
        List<String> tips = readStringArray(aiNode.path("tips"));
        List<String> nearbyFood = readStringArray(aiNode.path("nearbyFood"));
        String transport = StringUtils.trimToNull(aiNode.path("transportAdvice").asText(""));

        response.setHighlights(highlights.isEmpty() ? buildFallbackHighlights(city, name, poiDetail) : highlights);
        response.setTips(tips.isEmpty() ? buildFallbackTips(response.getSuggestedHours(), poiDetail) : tips);
        response.setNearbyFood(nearbyFood.isEmpty() ? buildFallbackFood(city) : nearbyFood);
        response.setTransportAdvice(transport != null ? transport : buildFallbackTransport(city, name, poiDetail));
    }

    private void applyLocalFallbackGuide(AttractionGuideResponse response,
                                         String city,
                                         String name,
                                         PoiDetailInfo poiDetail) {
        response.setHighlights(buildFallbackHighlights(city, name, poiDetail));
        response.setTips(buildFallbackTips(response.getSuggestedHours(), poiDetail));
        response.setNearbyFood(buildFallbackFood(city));
        response.setTransportAdvice(buildFallbackTransport(city, name, poiDetail));
    }

    private List<String> buildFallbackHighlights(String city, String name, PoiDetailInfo poiDetail) {
        List<String> items = new ArrayList<>();
        items.add(name + "是" + StringUtils.defaultIfBlank(city, "当地") + "辨识度较高的代表性打卡点，适合结合周边顺路游览。");
        if (StringUtils.isNotBlank(poiDetail.tag())) {
            items.add("景区类型与标签：" + poiDetail.tag() + "，可提前规划重点参观区域。");
        } else {
            items.add("建议放慢步调感受核心景观、人文氛围与建筑细节，预留充足拍照时间。");
        }
        if (StringUtils.isNotBlank(poiDetail.rating())) {
            items.add("高德用户综合参考评分 " + poiDetail.rating() + " 分，整体口碑较稳定。");
        }
        return items;
    }

    private List<String> buildFallbackTips(BigDecimal suggestedHours, PoiDetailInfo poiDetail) {
        List<String> tips = new ArrayList<>();
        tips.add("建议预留约 " + (suggestedHours == null ? "2.0" : suggestedHours.toPlainString()) + " 小时游览，热门时段尽量错峰前往。");
        if (StringUtils.isNotBlank(poiDetail.openTime())) {
            tips.add("参考营业/开放时间：" + poiDetail.openTime() + "，出行前建议再次核实官方公告与预约政策。");
        } else {
            tips.add("节假日或热门景区建议提前通过官方渠道确认预约要求与最晚入园时间。");
        }
        return tips;
    }

    private List<String> buildFallbackFood(String city) {
        String label = StringUtils.defaultIfBlank(city, "当地");
        return List.of(
                "游览结束后可顺路探访" + label + "本地老字号或周边特色小吃街区。",
                "用餐高峰期建议提前取号或避开景区核心主街，性价比通常更高。"
        );
    }

    private String buildFallbackTransport(String city, String name, PoiDetailInfo poiDetail) {
        if (StringUtils.isNotBlank(poiDetail.address())) {
            return "目的地位于" + poiDetail.address() + "，建议在行程规划中切换公交地铁或驾车模式查看实时路线。";
        }
        return "建议通过地图导航前往" + StringUtils.defaultIfBlank(city, "") + name + "，优先选择公共交通以减少停车耗时。";
    }

    private List<String> readStringArray(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return Collections.emptyList();
        }
        List<String> list = new ArrayList<>();
        for (JsonNode item : arrayNode) {
            String text = StringUtils.trimToNull(item.asText(""));
            if (text != null) {
                list.add(text);
            }
        }
        return list;
    }

    private String buildBaikeUrl(String name) {
        String encoded = URLEncoder.encode(name.trim(), StandardCharsets.UTF_8).replace("+", "%20");
        return "https://baike.baidu.com/item/" + encoded;
    }

    private String buildAmapUrl(String name, String city, BigDecimal lng, BigDecimal lat) {
        String encodedName = URLEncoder.encode(name.trim(), StandardCharsets.UTF_8);
        if (lng != null && lat != null) {
            return "https://uri.amap.com/marker?position=" + lng + "," + lat + "&name=" + encodedName;
        }
        String query = URLEncoder.encode(StringUtils.defaultString(city) + name.trim(), StandardCharsets.UTF_8);
        return "https://ditu.amap.com/search?query=" + query;
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                return value.trim();
            }
        }
        return null;
    }

    @SafeVarargs
    private <T> T firstNonNull(T... values) {
        for (T value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }
}
