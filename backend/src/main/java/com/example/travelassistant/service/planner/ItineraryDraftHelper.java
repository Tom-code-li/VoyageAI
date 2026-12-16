package com.example.travelassistant.service.planner;

import com.example.travelassistant.dto.AiGenerateRequest;
import com.example.travelassistant.dto.AiTravelPlanDTO;
import com.example.travelassistant.entity.Attraction;
import com.example.travelassistant.exception.BusinessException;
import com.example.travelassistant.service.attraction.AttractionSyncService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 行程草稿上下文解析、输出规范化与本地兜底规划助手。
 */
@Component
@RequiredArgsConstructor
public class ItineraryDraftHelper {

    private static final int DEFAULT_ATTRACTIONS_PER_DAY = 2;

    private static final Pattern DAY_COUNT_PATTERN = Pattern.compile("([0-9一二两三四五六七八九十]+)天");
    private static final Pattern DAY_NUMBER_PATTERN = Pattern.compile("第([0-9一二两三四五六七八九十]+)天");
    private static final Pattern DELETE_PATTERN = Pattern.compile("(删掉|删除|去掉)(.+)");
    private static final Pattern DELETE_PREFIX_PATTERN = Pattern.compile("(第[0-9一二两三四五六七八九十]+天的?|今天的|明天的)");
    private static final Pattern CITY_PATTERN = Pattern.compile("(?:去|到|游玩|游览)([\\p{IsHan}A-Za-z]{2,12}?)(?:玩|旅游|旅行|出发|逛|的|计划|攻略|[0-9一二两三四五六七八九十]+天|$)");

    private final AttractionSyncService attractionSyncService;
    private final ObjectMapper objectMapper;

    public PlanningContext resolvePlanningContext(AiGenerateRequest request, AiTravelPlanDTO plan) {
        String destination = firstNonBlank(
                request.getDestination(),
                plan == null ? null : plan.getDestination(),
                request.getCurrentDraft() == null ? null : request.getCurrentDraft().getDestination(),
                extractDestinationFromText(request.getMessage()));

        LocalDate startDate = firstNonNull(
                request.getStartDate(),
                parseDate(plan == null ? null : plan.getStartDate()),
                parseDate(request.getCurrentDraft() == null ? null : request.getCurrentDraft().getStartDate()));

        LocalDate endDate = firstNonNull(
                request.getEndDate(),
                parseDate(plan == null ? null : plan.getEndDate()),
                parseDate(request.getCurrentDraft() == null ? null : request.getCurrentDraft().getEndDate()));

        Integer totalDays = firstNonNull(
                plan == null ? null : plan.getTotalDays(),
                request.getCurrentDraft() == null ? null : request.getCurrentDraft().getTotalDays(),
                extractTotalDays(request.getMessage()));

        if (totalDays == null || totalDays < 1) {
            if (startDate != null && endDate != null) {
                totalDays = (int) ChronoUnit.DAYS.between(startDate, endDate) + 1;
            } else {
                totalDays = Optional.ofNullable(plan)
                        .map(AiTravelPlanDTO::getDailySchedules)
                        .map(List::size)
                        .filter(size -> size > 0)
                        .orElse(3);
            }
        }

        if (StringUtils.isBlank(destination)) {
            throw new BusinessException("未能识别目的地，请在对话中明确城市");
        }
        return new PlanningContext(destination.trim(), startDate, endDate, Math.min(14, Math.max(1, totalDays)));
    }

    public void normalizePlan(PlanningContext context, AiTravelPlanDTO plan) {
        if (StringUtils.isBlank(plan.getTitle())) {
            plan.setTitle(context.destination() + context.totalDays() + "日专属行程");
        }
        plan.setDestination(context.destination());
        plan.setStartDate(context.startDate() == null ? null : context.startDate().toString());
        plan.setEndDate(context.endDate() == null ? null : context.endDate().toString());
        plan.setTotalDays(context.totalDays());

        Map<Integer, AiTravelPlanDTO.DailyScheduleDTO> scheduleMap = new LinkedHashMap<>();
        Optional.ofNullable(plan.getDailySchedules()).orElse(Collections.emptyList()).forEach(schedule -> {
            Integer dayNumber = schedule.getDayNumber();
            if (dayNumber != null && dayNumber >= 1 && dayNumber <= context.totalDays() && !scheduleMap.containsKey(dayNumber)) {
                scheduleMap.put(dayNumber, schedule);
            }
        });

        List<AiTravelPlanDTO.DailyScheduleDTO> normalizedSchedules = new ArrayList<>();
        for (int day = 1; day <= context.totalDays(); day++) {
            AiTravelPlanDTO.DailyScheduleDTO schedule = scheduleMap.getOrDefault(day, new AiTravelPlanDTO.DailyScheduleDTO());
            schedule.setDayNumber(day);
            List<AiTravelPlanDTO.AttractionPlanItemDTO> normalizedAttractions = new ArrayList<>();
            List<AiTravelPlanDTO.AttractionPlanItemDTO> sourceAttractions = Optional.ofNullable(schedule.getAttractions())
                    .orElse(Collections.emptyList());
            int order = 1;
            for (AiTravelPlanDTO.AttractionPlanItemDTO item : sourceAttractions) {
                if (item == null || StringUtils.isBlank(item.getName())) {
                    continue;
                }
                item.setName(item.getName().trim());
                item.setSortOrder(order++);
                if (item.getSuggestedHours() == null) {
                    item.setSuggestedHours(new BigDecimal("2.0"));
                } else {
                    item.setSuggestedHours(item.getSuggestedHours().setScale(1, RoundingMode.HALF_UP));
                }
                if (StringUtils.isBlank(item.getDescription())) {
                    item.setDescription(AttractionSyncService.buildDefaultDescription(context.destination(), item.getName()));
                }
                normalizedAttractions.add(item);
            }
            schedule.setAttractions(normalizedAttractions);
            normalizedSchedules.add(schedule);
        }
        plan.setDailySchedules(normalizedSchedules);
    }

    public void ensureReasonableDailyAttractions(PlanningContext context, AiGenerateRequest request, AiTravelPlanDTO plan) {
        List<AiTravelPlanDTO.DailyScheduleDTO> schedules = Optional.ofNullable(plan.getDailySchedules())
                .orElse(Collections.emptyList());
        if (schedules.isEmpty()) {
            return;
        }

        Map<String, Attraction> localAttractionMap = attractionSyncService
                .listTopByCity(context.destination(), Math.max(schedules.size() * 8, 18))
                .stream()
                .filter(item -> StringUtils.isNotBlank(item.getName()))
                .collect(Collectors.toMap(Attraction::getName, item -> item, (left, right) -> left, LinkedHashMap::new));

        List<String> fallbackCandidates = buildSupplementFallbackNames(context.destination(), request);
        LinkedHashSet<String> globalUsedNames = schedules.stream()
                .flatMap(schedule -> Optional.ofNullable(schedule.getAttractions()).orElse(Collections.emptyList()).stream())
                .map(AiTravelPlanDTO.AttractionPlanItemDTO::getName)
                .filter(StringUtils::isNotBlank)
                .map(String::trim)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        for (AiTravelPlanDTO.DailyScheduleDTO schedule : schedules) {
            List<AiTravelPlanDTO.AttractionPlanItemDTO> attractions = Optional.ofNullable(schedule.getAttractions())
                    .orElseGet(ArrayList::new);
            schedule.setAttractions(attractions);

            LinkedHashSet<String> dayUsedNames = attractions.stream()
                    .map(AiTravelPlanDTO.AttractionPlanItemDTO::getName)
                    .filter(StringUtils::isNotBlank)
                    .map(String::trim)
                    .collect(Collectors.toCollection(LinkedHashSet::new));

            int targetCount = resolveTargetAttractionCount(attractions);
            while (attractions.size() < targetCount) {
                String candidateName = pickSupplementCandidate(dayUsedNames, globalUsedNames, localAttractionMap, fallbackCandidates);
                if (StringUtils.isBlank(candidateName)) {
                    break;
                }

                Attraction matched = localAttractionMap.get(candidateName);
                AiTravelPlanDTO.AttractionPlanItemDTO supplement = new AiTravelPlanDTO.AttractionPlanItemDTO();
                supplement.setName(candidateName);
                supplement.setSortOrder(attractions.size() + 1);
                supplement.setSuggestedHours(Optional.ofNullable(matched)
                        .map(Attraction::getPlayTime)
                        .orElse(new BigDecimal("2.0")));
                supplement.setDescription(matched != null && StringUtils.isNotBlank(matched.getDescription())
                        ? matched.getDescription()
                        : AttractionSyncService.buildDefaultDescription(context.destination(), candidateName));
                supplement.setImageUrl(matched == null ? null : matched.getImageUrl());
                supplement.setLongitude(matched == null ? null : matched.getLongitude());
                supplement.setLatitude(matched == null ? null : matched.getLatitude());
                attractions.add(supplement);
                dayUsedNames.add(candidateName);
                globalUsedNames.add(candidateName);
            }
        }
    }

    public AiTravelPlanDTO buildFallbackPlan(AiGenerateRequest request) {
        if (request.getCurrentDraft() != null) {
            return buildFallbackDraftFromCurrent(request);
        }

        PlanningContext context = resolvePlanningContext(request, null);
        LinkedHashSet<String> attractionNames = new LinkedHashSet<>();
        Optional.ofNullable(request.getMustVisit()).orElse(Collections.emptyList()).stream()
                .filter(StringUtils::isNotBlank)
                .map(String::trim)
                .forEach(attractionNames::add);

        List<Attraction> localAttractions = attractionSyncService.listTopByCity(
                context.destination(), Math.max(context.totalDays() * 3, 6));
        Map<String, Attraction> localAttractionMap = localAttractions.stream()
                .collect(Collectors.toMap(Attraction::getName, item -> item, (left, right) -> left, LinkedHashMap::new));
        localAttractions.stream().map(Attraction::getName).forEach(attractionNames::add);

        List<String> defaults = Arrays.asList(
                context.destination() + "博物馆",
                context.destination() + "历史街区",
                context.destination() + "城市公园",
                context.destination() + "地标夜景",
                context.destination() + "美食街",
                context.destination() + "文创市集",
                context.destination() + "滨水步道",
                context.destination() + "艺术中心");
        defaults.forEach(attractionNames::add);

        List<String> pool = new ArrayList<>(attractionNames);
        AiTravelPlanDTO plan = new AiTravelPlanDTO();
        plan.setTitle(context.destination() + context.totalDays() + "日实时漫游计划");
        plan.setDestination(context.destination());
        plan.setStartDate(context.startDate() == null ? null : context.startDate().toString());
        plan.setEndDate(context.endDate() == null ? null : context.endDate().toString());
        plan.setTotalDays(context.totalDays());

        BigDecimal[] hourPool = {
                new BigDecimal("1.5"),
                new BigDecimal("2.0"),
                new BigDecimal("2.5"),
                new BigDecimal("3.0")
        };

        int index = 0;
        for (int day = 1; day <= context.totalDays(); day++) {
            AiTravelPlanDTO.DailyScheduleDTO schedule = new AiTravelPlanDTO.DailyScheduleDTO();
            schedule.setDayNumber(day);
            int remainingDays = context.totalDays() - day + 1;
            int remainingItems = pool.size() - index;
            int count = Math.min(3, Math.max(1, Math.min(DEFAULT_ATTRACTIONS_PER_DAY,
                    (int) Math.ceil((double) remainingItems / remainingDays))));
            for (int order = 1; order <= count && index < pool.size(); order++) {
                String name = pool.get(index++);
                AiTravelPlanDTO.AttractionPlanItemDTO item = new AiTravelPlanDTO.AttractionPlanItemDTO();
                item.setName(name);
                item.setSortOrder(order);
                item.setSuggestedHours(hourPool[(day + order) % hourPool.length]);
                Attraction matched = localAttractionMap.get(name);
                item.setDescription(matched != null && StringUtils.isNotBlank(matched.getDescription())
                        ? matched.getDescription()
                        : AttractionSyncService.buildDefaultDescription(context.destination(), name));
                item.setImageUrl(matched == null ? null : matched.getImageUrl());
                schedule.getAttractions().add(item);
            }
            plan.getDailySchedules().add(schedule);
        }
        return plan;
    }

    public String buildAssistantSummary(AiTravelPlanDTO plan, boolean aiFallback, String fallbackReason) {
        int count = Optional.ofNullable(plan.getDailySchedules()).orElse(Collections.emptyList())
                .stream()
                .mapToInt(day -> Optional.ofNullable(day.getAttractions()).orElse(Collections.emptyList()).size())
                .sum();
        String base = "已更新" + StringUtils.defaultIfBlank(plan.getDestination(), "目标城市")
                + "行程，共 " + Optional.ofNullable(plan.getTotalDays()).orElse(0)
                + " 天，当前包含 " + count + " 个景点节点。";
        if (aiFallback && StringUtils.isNotBlank(fallbackReason)) {
            return base + "（当前为本地兜底模式：" + fallbackReason + "）";
        }
        return base;
    }

    public String extractDestinationFromText(String message) {
        if (StringUtils.isBlank(message)) {
            return null;
        }
        Matcher matcher = CITY_PATTERN.matcher(message);
        if (matcher.find()) {
            return matcher.group(1);
        }
        return null;
    }

    public Integer extractTotalDays(String message) {
        if (StringUtils.isBlank(message)) {
            return null;
        }
        Matcher matcher = DAY_COUNT_PATTERN.matcher(message);
        if (!matcher.find()) {
            return null;
        }
        return parseChineseNumber(matcher.group(1));
    }

    private AiTravelPlanDTO buildFallbackDraftFromCurrent(AiGenerateRequest request) {
        AiTravelPlanDTO plan = objectMapper.convertValue(request.getCurrentDraft(), AiTravelPlanDTO.class);
        String message = StringUtils.defaultString(request.getMessage()).trim();
        if (message.isEmpty()) {
            return plan;
        }

        Matcher deleteMatcher = DELETE_PATTERN.matcher(message);
        if (deleteMatcher.find()) {
            String attractionName = DELETE_PREFIX_PATTERN.matcher(deleteMatcher.group(2)).replaceAll("").trim();
            Integer targetDay = extractDayNumber(message);
            for (AiTravelPlanDTO.DailyScheduleDTO schedule : Optional.ofNullable(plan.getDailySchedules()).orElse(List.of())) {
                if (targetDay != null && !Objects.equals(schedule.getDayNumber(), targetDay)) {
                    continue;
                }
                schedule.setAttractions(schedule.getAttractions().stream()
                        .filter(item -> !StringUtils.contains(item.getName(), attractionName))
                        .collect(Collectors.toCollection(ArrayList::new)));
            }
        }
        return plan;
    }

    private int resolveTargetAttractionCount(List<AiTravelPlanDTO.AttractionPlanItemDTO> attractions) {
        if (attractions.isEmpty()) {
            return DEFAULT_ATTRACTIONS_PER_DAY;
        }
        if (attractions.size() >= 2) {
            return attractions.size();
        }
        BigDecimal totalSuggestedHours = attractions.stream()
                .map(AiTravelPlanDTO.AttractionPlanItemDTO::getSuggestedHours)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (totalSuggestedHours.compareTo(new BigDecimal("4.5")) >= 0) {
            return 1;
        }
        return DEFAULT_ATTRACTIONS_PER_DAY;
    }

    private List<String> buildSupplementFallbackNames(String destination, AiGenerateRequest request) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        Optional.ofNullable(request.getMustVisit()).orElse(Collections.emptyList()).stream()
                .filter(StringUtils::isNotBlank)
                .map(String::trim)
                .forEach(names::add);
        names.addAll(Arrays.asList(
                destination + "博物馆",
                destination + "历史街区",
                destination + "城市公园",
                destination + "地标夜景",
                destination + "美食街",
                destination + "文创市集",
                destination + "滨水步道",
                destination + "艺术中心",
                destination + "老城巷子",
                destination + "非遗体验馆",
                destination + "山水观景台",
                destination + "夜市街区"));
        return new ArrayList<>(names);
    }

    private String pickSupplementCandidate(LinkedHashSet<String> dayUsedNames,
                                           LinkedHashSet<String> globalUsedNames,
                                           Map<String, Attraction> localAttractionMap,
                                           List<String> fallbackCandidates) {
        Optional<String> localUnused = localAttractionMap.keySet().stream()
                .filter(name -> !dayUsedNames.contains(name))
                .filter(name -> !globalUsedNames.contains(name))
                .findFirst();
        if (localUnused.isPresent()) {
            return localUnused.get();
        }

        Optional<String> fallbackUnused = fallbackCandidates.stream()
                .filter(name -> !dayUsedNames.contains(name))
                .filter(name -> !globalUsedNames.contains(name))
                .findFirst();
        if (fallbackUnused.isPresent()) {
            return fallbackUnused.get();
        }

        Optional<String> localReusable = localAttractionMap.keySet().stream()
                .filter(name -> !dayUsedNames.contains(name))
                .findFirst();
        if (localReusable.isPresent()) {
            return localReusable.get();
        }

        return fallbackCandidates.stream()
                .filter(name -> !dayUsedNames.contains(name))
                .findFirst()
                .orElse(null);
    }

    private Integer extractDayNumber(String message) {
        if (StringUtils.isBlank(message)) {
            return null;
        }
        Matcher matcher = DAY_NUMBER_PATTERN.matcher(message);
        if (!matcher.find()) {
            return null;
        }
        return parseChineseNumber(matcher.group(1));
    }

    private Integer parseChineseNumber(String value) {
        if (StringUtils.isBlank(value)) {
            return null;
        }
        if (StringUtils.isNumeric(value)) {
            return Integer.parseInt(value);
        }
        return switch (value) {
            case "一" -> 1;
            case "二", "两" -> 2;
            case "三" -> 3;
            case "四" -> 4;
            case "五" -> 5;
            case "六" -> 6;
            case "七" -> 7;
            case "八" -> 8;
            case "九" -> 9;
            case "十" -> 10;
            default -> null;
        };
    }

    private LocalDate parseDate(String value) {
        if (StringUtils.isBlank(value)) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException ignored) {
            return null;
        }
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
