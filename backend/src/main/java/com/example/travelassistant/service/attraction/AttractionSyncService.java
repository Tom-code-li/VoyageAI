package com.example.travelassistant.service.attraction;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.travelassistant.dto.AiTravelPlanDTO;
import com.example.travelassistant.entity.Attraction;
import com.example.travelassistant.mapper.AttractionMapper;
import com.example.travelassistant.service.amap.AmapClient;
import com.example.travelassistant.service.amap.PoiMetadata;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * 景点知识库沉淀与并发补全服务。
 * 负责将草稿景点与本地 attraction 表对齐、并发补全高德 POI 元数据，并维护景点引用热度。
 */
@Slf4j
@Service
public class AttractionSyncService {

    private final AttractionMapper attractionMapper;
    private final AmapClient amapClient;
    private final Executor poiExecutor;

    public AttractionSyncService(AttractionMapper attractionMapper,
                                 AmapClient amapClient,
                                 @Qualifier("poiExecutor") Executor poiExecutor) {
        this.attractionMapper = attractionMapper;
        this.amapClient = amapClient;
        this.poiExecutor = poiExecutor;
    }

    /**
     * 按城市查询热门沉淀景点，供兜底规划和 AI 工具检索复用。
     */
    public List<Attraction> listTopByCity(String city, int limit) {
        if (StringUtils.isBlank(city)) {
            return Collections.emptyList();
        }
        int safeLimit = Math.max(1, Math.min(30, limit));
        return attractionMapper.selectList(new LambdaQueryWrapper<Attraction>()
                .eq(Attraction::getCity, city.trim())
                .orderByDesc(Attraction::getReferenceCount)
                .orderByDesc(Attraction::getId)
                .last("limit " + safeLimit));
    }

    /**
     * 并发补全草稿中所有景点的经纬度、图片和标准名称，并同步沉淀到本地景点库（不增加引用计数）。
     */
    public void hydrateAttractions(String city, AiTravelPlanDTO plan) {
        if (plan == null || plan.getDailySchedules() == null) {
            return;
        }
        List<AiTravelPlanDTO.AttractionPlanItemDTO> allItems = plan.getDailySchedules().stream()
                .flatMap(schedule -> Optional.ofNullable(schedule.getAttractions()).orElse(Collections.emptyList()).stream())
                .filter(item -> item != null && StringUtils.isNotBlank(item.getName()))
                .toList();
        if (allItems.isEmpty()) {
            return;
        }

        // 先批量检查本地已有景点，仅对缺坐标或图片的景点发起并发高德 POI 请求（并按名称去重）
        Map<String, Attraction> localByName = loadLocalAttractionsByName(city, allItems);
        Set<String> namesToSearch = new LinkedHashSet<>();
        for (AiTravelPlanDTO.AttractionPlanItemDTO item : allItems) {
            String trimmedName = item.getName().trim();
            item.setName(trimmedName);
            Attraction existing = resolveExistingLocal(item, localByName);
            BigDecimal lng = firstNonNull(item.getLongitude(), existing == null ? null : existing.getLongitude());
            BigDecimal lat = firstNonNull(item.getLatitude(), existing == null ? null : existing.getLatitude());
            String imageUrl = firstNonBlank(item.getImageUrl(), existing == null ? null : existing.getImageUrl());
            if (lng == null || lat == null || StringUtils.isBlank(imageUrl)) {
                namesToSearch.add(trimmedName);
            }
        }

        Map<String, PoiMetadata> prefetchedPoiMap = prefetchPoiMetadataConcurrently(city, namesToSearch);

        for (AiTravelPlanDTO.AttractionPlanItemDTO item : allItems) {
            PoiMetadata prefetched = prefetchedPoiMap.get(item.getName());
            Attraction attraction = upsertAttraction(city, item, false, prefetched);
            item.setName(attraction.getName());
            item.setAttractionId(attraction.getId());
            item.setLongitude(attraction.getLongitude());
            item.setLatitude(attraction.getLatitude());
            item.setImageUrl(attraction.getImageUrl());
            if (StringUtils.isBlank(item.getDescription())) {
                item.setDescription(attraction.getDescription());
            }
            if (item.getSuggestedHours() == null) {
                item.setSuggestedHours(attraction.getPlayTime());
            }
        }
    }

    public Attraction upsertAttraction(String city, AiTravelPlanDTO.AttractionPlanItemDTO item, boolean increaseReference) {
        return upsertAttraction(city, item, increaseReference, null);
    }

    public Attraction upsertAttraction(String city,
                                       AiTravelPlanDTO.AttractionPlanItemDTO item,
                                       boolean increaseReference,
                                       PoiMetadata prefetchedPoi) {
        item.setName(StringUtils.trimToEmpty(item.getName()));
        Attraction attraction = null;
        if (item.getAttractionId() != null) {
            attraction = attractionMapper.selectById(item.getAttractionId());
        }
        if (attraction == null) {
            attraction = attractionMapper.selectOne(new LambdaQueryWrapper<Attraction>()
                    .eq(Attraction::getName, item.getName())
                    .eq(Attraction::getCity, city)
                    .last("limit 1"));
        }

        PoiMetadata poiMetadata = resolvePoiMetadata(city, item, attraction, prefetchedPoi);
        String canonicalName = firstNonBlank(
                poiMetadata.standardName(),
                attraction == null ? null : attraction.getName(),
                item.getName());
        item.setName(canonicalName);

        Attraction canonicalAttraction = StringUtils.isBlank(canonicalName) ? null : attractionMapper.selectOne(
                new LambdaQueryWrapper<Attraction>()
                        .eq(Attraction::getName, canonicalName)
                        .eq(Attraction::getCity, city)
                        .last("limit 1"));
        if (canonicalAttraction != null) {
            attraction = canonicalAttraction;
        }

        if (attraction != null) {
            attraction.setName(canonicalName);
            attraction.setDescription(StringUtils.defaultIfBlank(attraction.getDescription(), item.getDescription()));
            attraction.setImageUrl(StringUtils.defaultIfBlank(attraction.getImageUrl(), poiMetadata.imageUrl()));
            attraction.setPlayTime(Objects.requireNonNullElse(attraction.getPlayTime(), item.getSuggestedHours()));
            if (poiMetadata.longitude() != null) {
                attraction.setLongitude(poiMetadata.longitude());
            }
            if (poiMetadata.latitude() != null) {
                attraction.setLatitude(poiMetadata.latitude());
            }
            if (increaseReference) {
                attraction.setReferenceCount(Optional.ofNullable(attraction.getReferenceCount()).orElse(0) + 1);
            }
            attraction.setUpdateTime(LocalDateTime.now());
            attractionMapper.updateById(attraction);
            return attraction;
        }

        Attraction newAttraction = new Attraction();
        newAttraction.setCity(city);
        newAttraction.setName(canonicalName);
        newAttraction.setDescription(StringUtils.defaultIfBlank(item.getDescription(), buildDefaultDescription(city, canonicalName)));
        newAttraction.setImageUrl(poiMetadata.imageUrl());
        newAttraction.setPlayTime(Objects.requireNonNullElse(item.getSuggestedHours(), new BigDecimal("2.0")));
        newAttraction.setLongitude(poiMetadata.longitude());
        newAttraction.setLatitude(poiMetadata.latitude());
        newAttraction.setReferenceCount(increaseReference ? 1 : 0);
        newAttraction.setCreateTime(LocalDateTime.now());
        newAttraction.setUpdateTime(LocalDateTime.now());
        attractionMapper.insert(newAttraction);
        return newAttraction;
    }

    public void decrementAttractionReference(Long attractionId, Long delta) {
        if (attractionId == null || delta == null || delta <= 0) {
            return;
        }
        Attraction attraction = attractionMapper.selectById(attractionId);
        if (attraction == null) {
            return;
        }
        int current = Optional.ofNullable(attraction.getReferenceCount()).orElse(0);
        attraction.setReferenceCount(Math.max(current - delta.intValue(), 0));
        attraction.setUpdateTime(LocalDateTime.now());
        attractionMapper.updateById(attraction);
    }

    public static String buildDefaultDescription(String city, String attractionName) {
        return attractionName + "是" + city + "值得慢慢感受的热门地点，兼顾风景与文化体验，周边通常能顺路安排本地小吃或特色餐馆，适合轻松打卡并体验城市日常氛围。";
    }

    private Map<String, Attraction> loadLocalAttractionsByName(String city, List<AiTravelPlanDTO.AttractionPlanItemDTO> items) {
        Set<String> names = new LinkedHashSet<>();
        for (AiTravelPlanDTO.AttractionPlanItemDTO item : items) {
            names.add(item.getName().trim());
        }
        if (names.isEmpty() || StringUtils.isBlank(city)) {
            return Collections.emptyMap();
        }
        List<Attraction> found = attractionMapper.selectList(new LambdaQueryWrapper<Attraction>()
                .eq(Attraction::getCity, city)
                .in(Attraction::getName, names));
        Map<String, Attraction> map = new LinkedHashMap<>();
        for (Attraction attraction : found) {
            map.putIfAbsent(attraction.getName(), attraction);
        }
        return map;
    }

    private Attraction resolveExistingLocal(AiTravelPlanDTO.AttractionPlanItemDTO item, Map<String, Attraction> localByName) {
        if (item.getAttractionId() != null) {
            Attraction byId = attractionMapper.selectById(item.getAttractionId());
            if (byId != null) {
                return byId;
            }
        }
        return localByName.get(item.getName());
    }

    private Map<String, PoiMetadata> prefetchPoiMetadataConcurrently(String city, Set<String> namesToSearch) {
        if (namesToSearch.isEmpty() || !amapClient.isConfigured()) {
            return Collections.emptyMap();
        }
        Map<String, PoiMetadata> result = new ConcurrentHashMap<>();
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (String name : namesToSearch) {
            futures.add(CompletableFuture.runAsync(() -> {
                PoiMetadata meta = amapClient.searchPoi(city, name);
                if (meta != null) {
                    result.put(name, meta);
                }
            }, poiExecutor).exceptionally(throwable -> {
                log.warn("并发补全 POI 失败: city={}, name={}, error={}", city, name, throwable.getMessage());
                return null;
            }));
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        return result;
    }

    private PoiMetadata resolvePoiMetadata(String city,
                                           AiTravelPlanDTO.AttractionPlanItemDTO item,
                                           Attraction attraction,
                                           PoiMetadata prefetchedPoi) {
        BigDecimal longitude = firstNonNull(item.getLongitude(), attraction == null ? null : attraction.getLongitude());
        BigDecimal latitude = firstNonNull(item.getLatitude(), attraction == null ? null : attraction.getLatitude());
        String standardName = firstNonBlank(item.getName(), attraction == null ? null : attraction.getName());
        String imageUrl = firstNonBlank(item.getImageUrl(), attraction == null ? null : attraction.getImageUrl());
        if (longitude != null && latitude != null && StringUtils.isNotBlank(imageUrl)) {
            return new PoiMetadata(
                    standardName,
                    AmapClient.scaleCoordinate(longitude),
                    AmapClient.scaleCoordinate(latitude),
                    imageUrl,
                    null);
        }
        PoiMetadata searched = prefetchedPoi != null ? prefetchedPoi : amapClient.searchPoi(city, item.getName());
        return new PoiMetadata(
                firstNonBlank(searched.standardName(), standardName),
                firstNonNull(searched.longitude(), longitude == null ? null : AmapClient.scaleCoordinate(longitude)),
                firstNonNull(searched.latitude(), latitude == null ? null : AmapClient.scaleCoordinate(latitude)),
                firstNonBlank(searched.imageUrl(), imageUrl),
                searched.address()
        );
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

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                return value;
            }
        }
        return null;
    }
}
