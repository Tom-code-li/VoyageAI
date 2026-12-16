package com.example.travelassistant.service.route;

import com.example.travelassistant.dto.AiTravelPlanDTO;
import com.example.travelassistant.dto.DayRoutePlanResponse;
import com.example.travelassistant.exception.BusinessException;
import com.example.travelassistant.service.ai.AiTravelClient;
import com.example.travelassistant.service.amap.AmapClient;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 单日多出行方式（驾车 / 公交地铁 / 步行 / 骑行）路线规划与距离/时长格式化服务。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RoutePlanService {

    private final AmapClient amapClient;
    private final AiTravelClient aiTravelClient;

    public DayRoutePlanResponse buildDayRoutePlan(AiTravelPlanDTO draft, Integer dayNumber, String mode, boolean includeSummary) {
        String normalizedMode = normalizeMode(mode);
        AiTravelPlanDTO.DailyScheduleDTO daySchedule = Optional.ofNullable(draft.getDailySchedules())
                .orElse(Collections.emptyList())
                .stream()
                .filter(day -> Objects.equals(day.getDayNumber(), dayNumber))
                .findFirst()
                .orElseThrow(() -> new BusinessException("未找到对应天数的行程"));

        List<AiTravelPlanDTO.AttractionPlanItemDTO> attractions = Optional.ofNullable(daySchedule.getAttractions())
                .orElse(Collections.emptyList())
                .stream()
                .filter(item -> item.getLongitude() != null && item.getLatitude() != null)
                .sorted(Comparator.comparing(AiTravelPlanDTO.AttractionPlanItemDTO::getSortOrder,
                        Comparator.nullsLast(Integer::compareTo)))
                .toList();

        DayRoutePlanResponse response = new DayRoutePlanResponse();
        response.setDayNumber(dayNumber);
        response.setMode(normalizedMode);
        response.setDestination(draft.getDestination());
        response.setPoints(buildRoutePoints(attractions));

        if (attractions.size() <= 1) {
            response.setFallback(true);
            response.setMessage("当前天数有效坐标景点少于 2 个，无需规划完整路线");
            if (includeSummary) {
                response.setSummary(buildFallbackRouteSummary(dayNumber, normalizedMode, attractions, null));
            }
            return response;
        }

        try {
            List<DayRoutePlanResponse.RoutePathDTO> routes = switch (normalizedMode) {
                case "walking" -> planSegmentedSimpleRoute(attractions, "walking");
                case "bicycling" -> planSegmentedSimpleRoute(attractions, "bicycling");
                case "transit" -> planSegmentedTransitRoute(draft.getDestination(), attractions);
                default -> parseRoutePaths(amapClient.fetchDrivingRoute(attractions));
            };
            response.setPaths(routes);
            response.setRoutes(routes);
            response.setFallback(routes.isEmpty());
            if (response.isFallback()) {
                response.setMessage("高德未返回有效" + modeLabel(normalizedMode) + "路线，已回退为基础点位展示");
                if (includeSummary) {
                    response.setSummary(buildFallbackRouteSummary(dayNumber, normalizedMode, attractions, null));
                }
            } else if (includeSummary) {
                response.setSummary(summarizeRoute(draft, dayNumber, normalizedMode, attractions, routes.get(0)));
            }
        } catch (Exception exception) {
            log.warn("规划第 {} 天高德{}路线失败，回退前端顺序连线: destination={}, error={}",
                    dayNumber, modeLabel(normalizedMode), draft.getDestination(), exception.getMessage());
            response.setFallback(true);
            response.setMessage("高德" + modeLabel(normalizedMode) + "路线获取失败，前端可回退为顺序连线展示");
            if (includeSummary) {
                response.setSummary(buildFallbackRouteSummary(dayNumber, normalizedMode, attractions, null));
            }
        }
        return response;
    }

    public List<DayRoutePlanResponse.RoutePathDTO> parseRoutePaths(JsonNode routeData) {
        JsonNode pathsNode = Optional.ofNullable(routeData)
                .map(node -> node.path("route"))
                .map(route -> route.path("paths"))
                .orElse(null);
        if (pathsNode == null || !pathsNode.isArray()) {
            return Collections.emptyList();
        }

        List<DayRoutePlanResponse.RoutePathDTO> paths = new ArrayList<>();
        for (JsonNode pathNode : pathsNode) {
            DayRoutePlanResponse.RoutePathDTO path = new DayRoutePlanResponse.RoutePathDTO();
            String rawDistance = pathNode.path("distance").asText("");
            String rawDuration = pathNode.path("cost").path("duration").asText(pathNode.path("duration").asText(""));
            path.setDistance(formatDistanceForStorage(rawDistance));
            path.setDuration(formatDurationForStorage(rawDuration));
            path.setStrategy(pathNode.path("strategy").asText(""));
            path.setPolyline(parsePolyline(pathNode.path("polyline").asText("")));

            List<DayRoutePlanResponse.RouteStepDTO> steps = new ArrayList<>();
            for (JsonNode stepNode : pathNode.path("steps")) {
                DayRoutePlanResponse.RouteStepDTO step = new DayRoutePlanResponse.RouteStepDTO();
                step.setInstruction(stepNode.path("instruction").asText(""));
                step.setRoad(stepNode.path("road_name").asText(stepNode.path("road").asText("")));
                step.setOrientation(stepNode.path("orientation").asText(""));
                step.setDistance(formatDistanceForStorage(
                        stepNode.path("step_distance").asText(stepNode.path("distance").asText(""))));
                step.setDuration(formatDurationForStorage(
                        stepNode.path("cost").path("duration").asText(stepNode.path("duration").asText(""))));
                step.setPolyline(parsePolyline(stepNode.path("polyline").asText("")));
                steps.add(step);
            }
            path.setSteps(steps);
            if (path.getPolyline().isEmpty()) {
                path.setPolyline(steps.stream()
                        .flatMap(step -> step.getPolyline().stream())
                        .collect(Collectors.toCollection(ArrayList::new)));
            }
            paths.add(path);
        }
        return paths;
    }

    /**
     * 仅组装精简路线摘要发给 AI（彻底去除海量原始 polyline 坐标，大幅降低 Token 与响应耗时）。
     */
    Map<String, Object> buildCompactRouteSummaryPayload(AiTravelPlanDTO draft,
                                                        Integer dayNumber,
                                                        String mode,
                                                        List<AiTravelPlanDTO.AttractionPlanItemDTO> attractions,
                                                        DayRoutePlanResponse.RoutePathDTO route) {
        List<Map<String, Object>> attractionSummary = new ArrayList<>();
        for (AiTravelPlanDTO.AttractionPlanItemDTO item : attractions) {
            Map<String, Object> attractionItem = new LinkedHashMap<>();
            attractionItem.put("name", item.getName());
            attractionItem.put("sortOrder", Optional.ofNullable(item.getSortOrder()).orElse(0));
            attractionItem.put("suggestedHours", Optional.ofNullable(item.getSuggestedHours()).map(BigDecimal::toPlainString).orElse(""));
            attractionItem.put("description", StringUtils.defaultString(item.getDescription()));
            attractionSummary.add(attractionItem);
        }

        List<Map<String, Object>> stepDigest = new ArrayList<>();
        for (DayRoutePlanResponse.RouteStepDTO step : route.getSteps().stream().limit(8).toList()) {
            Map<String, Object> stepItem = new LinkedHashMap<>();
            stepItem.put("instruction", StringUtils.defaultString(step.getInstruction()));
            stepItem.put("road", StringUtils.defaultString(step.getRoad()));
            stepItem.put("distance", StringUtils.defaultString(step.getDistance()));
            stepItem.put("duration", StringUtils.defaultString(step.getDuration()));
            stepDigest.add(stepItem);
        }

        Map<String, Object> routeDigest = new LinkedHashMap<>();
        routeDigest.put("mode", modeLabel(mode));
        routeDigest.put("distance", humanizeDistance(route.getDistance()));
        routeDigest.put("duration", humanizeDuration(route.getDuration()));
        routeDigest.put("strategy", StringUtils.defaultString(route.getStrategy()));
        routeDigest.put("stepCount", route.getSteps().size());
        routeDigest.put("keySteps", stepDigest);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("city", StringUtils.defaultString(draft.getDestination()));
        payload.put("title", StringUtils.defaultString(draft.getTitle()));
        payload.put("dayNumber", dayNumber);
        payload.put("attractions", attractionSummary);
        payload.put("route", routeDigest);
        return payload;
    }

    public String humanizeDistance(String distance) {
        if (StringUtils.isBlank(distance)) {
            return "若干公里";
        }
        String trimmed = distance.trim();
        if (trimmed.contains("公里") || trimmed.contains("米") || trimmed.toLowerCase(Locale.ROOT).endsWith("km")) {
            return trimmed;
        }
        BigDecimal meters = parseDecimal(trimmed);
        if (meters == null) {
            return trimmed;
        }
        if (meters.compareTo(new BigDecimal("1000")) < 0) {
            return meters.setScale(0, RoundingMode.HALF_UP) + " 米";
        }
        return meters.divide(new BigDecimal("1000"), 1, RoundingMode.HALF_UP) + " 公里";
    }

    public String humanizeDuration(String duration) {
        if (StringUtils.isBlank(duration)) {
            return "若干分钟";
        }
        String trimmed = duration.trim();
        if (trimmed.contains("分钟") || trimmed.contains("小时")) {
            return trimmed;
        }
        BigDecimal secondsDecimal = parseDecimal(trimmed);
        if (secondsDecimal == null) {
            return trimmed;
        }
        long seconds = secondsDecimal.setScale(0, RoundingMode.HALF_UP).longValue();
        long minutes = Math.max(1, Math.round(seconds / 60.0));
        if (minutes < 60) {
            return minutes + " 分钟";
        }
        return (minutes / 60) + " 小时" + (minutes % 60 == 0 ? "" : (minutes % 60) + " 分钟");
    }

    public String formatDistanceForStorage(String raw) {
        if (StringUtils.isBlank(raw)) {
            return null;
        }
        return humanizeDistance(raw);
    }

    public String formatDurationForStorage(String raw) {
        if (StringUtils.isBlank(raw)) {
            return null;
        }
        return humanizeDuration(raw);
    }

    /**
     * 步行与骑行按相邻站点逐段请求高德并合并总距离、总时长、步骤与完整折线。
     */
    private List<DayRoutePlanResponse.RoutePathDTO> planSegmentedSimpleRoute(
            List<AiTravelPlanDTO.AttractionPlanItemDTO> attractions,
            String mode) {
        long totalMeters = 0L;
        long totalSeconds = 0L;
        List<DayRoutePlanResponse.RouteLinePointDTO> mergedPolyline = new ArrayList<>();
        List<DayRoutePlanResponse.RouteStepDTO> mergedSteps = new ArrayList<>();
        int matchedSegments = 0;

        for (int i = 0; i < attractions.size() - 1; i++) {
            AiTravelPlanDTO.AttractionPlanItemDTO from = attractions.get(i);
            AiTravelPlanDTO.AttractionPlanItemDTO to = attractions.get(i + 1);
            JsonNode segmentData = "walking".equals(mode)
                    ? amapClient.fetchWalkingSegment(from, to)
                    : amapClient.fetchBicyclingSegment(from, to);

            JsonNode pathsNode = segmentData == null ? null : segmentData.path("route").path("paths");
            if (pathsNode == null || !pathsNode.isArray() || pathsNode.isEmpty()) {
                continue;
            }
            matchedSegments++;
            JsonNode firstPath = pathsNode.get(0);
            totalMeters += parseLongSafe(firstPath.path("distance").asText("0"));
            totalSeconds += parseLongSafe(firstPath.path("cost").path("duration").asText(firstPath.path("duration").asText("0")));

            List<DayRoutePlanResponse.RouteLinePointDTO> segmentLine = parsePolyline(firstPath.path("polyline").asText(""));
            for (JsonNode stepNode : firstPath.path("steps")) {
                DayRoutePlanResponse.RouteStepDTO step = new DayRoutePlanResponse.RouteStepDTO();
                step.setInstruction(stepNode.path("instruction").asText(""));
                step.setRoad(stepNode.path("road_name").asText(stepNode.path("road").asText("")));
                step.setOrientation(stepNode.path("orientation").asText(""));
                step.setDistance(formatDistanceForStorage(stepNode.path("step_distance").asText(stepNode.path("distance").asText(""))));
                step.setDuration(formatDurationForStorage(stepNode.path("cost").path("duration").asText(stepNode.path("duration").asText(""))));
                List<DayRoutePlanResponse.RouteLinePointDTO> stepLine = parsePolyline(stepNode.path("polyline").asText(""));
                step.setPolyline(stepLine);
                if (segmentLine.isEmpty()) {
                    mergedPolyline.addAll(stepLine);
                }
                mergedSteps.add(step);
            }
            if (!segmentLine.isEmpty()) {
                mergedPolyline.addAll(segmentLine);
            }
        }

        if (matchedSegments == 0) {
            return Collections.emptyList();
        }
        DayRoutePlanResponse.RoutePathDTO combined = new DayRoutePlanResponse.RoutePathDTO();
        combined.setDistance(formatDistanceForStorage(String.valueOf(totalMeters)));
        combined.setDuration(formatDurationForStorage(String.valueOf(totalSeconds)));
        combined.setStrategy(modeLabel(mode) + "推荐路线");
        combined.setPolyline(mergedPolyline);
        combined.setSteps(mergedSteps);
        return List.of(combined);
    }

    /**
     * 公交地铁按相邻站点分段调用高德综合公交规划，合并换乘步骤与轨迹。
     */
    private List<DayRoutePlanResponse.RoutePathDTO> planSegmentedTransitRoute(
            String city,
            List<AiTravelPlanDTO.AttractionPlanItemDTO> attractions) {
        long totalMeters = 0L;
        long totalSeconds = 0L;
        List<DayRoutePlanResponse.RouteLinePointDTO> mergedPolyline = new ArrayList<>();
        List<DayRoutePlanResponse.RouteStepDTO> mergedSteps = new ArrayList<>();
        int matchedSegments = 0;

        for (int i = 0; i < attractions.size() - 1; i++) {
            AiTravelPlanDTO.AttractionPlanItemDTO from = attractions.get(i);
            AiTravelPlanDTO.AttractionPlanItemDTO to = attractions.get(i + 1);
            JsonNode segmentData = amapClient.fetchTransitSegment(city, from, to);
            JsonNode transits = segmentData == null ? null : segmentData.path("route").path("transits");
            if (transits == null || !transits.isArray() || transits.isEmpty()) {
                continue;
            }
            matchedSegments++;
            JsonNode firstTransit = transits.get(0);
            totalMeters += parseLongSafe(firstTransit.path("distance").asText("0"));
            totalSeconds += parseLongSafe(firstTransit.path("cost").path("duration").asText(firstTransit.path("duration").asText("0")));

            for (JsonNode segment : firstTransit.path("segments")) {
                // 步行接驳段
                JsonNode walking = segment.path("walking");
                if (walking.isObject() && !walking.isEmpty()) {
                    long walkMeters = parseLongSafe(walking.path("distance").asText("0"));
                    if (walkMeters > 0) {
                        DayRoutePlanResponse.RouteStepDTO walkStep = new DayRoutePlanResponse.RouteStepDTO();
                        walkStep.setInstruction("步行约 " + humanizeDistance(String.valueOf(walkMeters)) + " 前往乘车/目的地");
                        walkStep.setDistance(formatDistanceForStorage(String.valueOf(walkMeters)));
                        walkStep.setDuration(formatDurationForStorage(walking.path("cost").path("duration").asText("")));
                        mergedSteps.add(walkStep);
                    }
                    for (JsonNode stepNode : walking.path("steps")) {
                        mergedPolyline.addAll(parsePolyline(stepNode.path("polyline").path("polyline").asText(
                                stepNode.path("polyline").asText(""))));
                    }
                }
                // 公交/地铁乘车段
                JsonNode buslines = segment.path("bus").path("buslines");
                if (buslines.isArray() && !buslines.isEmpty()) {
                    JsonNode line = buslines.get(0);
                    String lineName = line.path("name").asText("公交/地铁");
                    String dep = line.path("departure_stop").path("name").asText("");
                    String arr = line.path("arrival_stop").path("name").asText("");
                    DayRoutePlanResponse.RouteStepDTO busStep = new DayRoutePlanResponse.RouteStepDTO();
                    busStep.setInstruction("乘坐 " + lineName + (StringUtils.isNotBlank(dep) ? "（" + dep + " -> " + arr + "）" : ""));
                    busStep.setRoad(lineName);
                    busStep.setDistance(formatDistanceForStorage(line.path("distance").asText("")));
                    busStep.setDuration(formatDurationForStorage(line.path("cost").path("duration").asText("")));
                    List<DayRoutePlanResponse.RouteLinePointDTO> linePoly = parsePolyline(
                            line.path("polyline").path("polyline").asText(line.path("polyline").asText("")));
                    busStep.setPolyline(linePoly);
                    mergedPolyline.addAll(linePoly);
                    mergedSteps.add(busStep);
                }
            }
        }

        if (matchedSegments == 0) {
            return Collections.emptyList();
        }
        DayRoutePlanResponse.RoutePathDTO combined = new DayRoutePlanResponse.RoutePathDTO();
        combined.setDistance(formatDistanceForStorage(String.valueOf(totalMeters)));
        combined.setDuration(formatDurationForStorage(String.valueOf(totalSeconds)));
        combined.setStrategy("公交地铁推荐方案");
        combined.setPolyline(mergedPolyline);
        combined.setSteps(mergedSteps);
        return List.of(combined);
    }

    private String normalizeMode(String mode) {
        if (StringUtils.isBlank(mode)) {
            return "driving";
        }
        return switch (mode.trim().toLowerCase(Locale.ROOT)) {
            case "walking", "walk" -> "walking";
            case "bicycling", "bike", "riding" -> "bicycling";
            case "transit", "bus", "subway" -> "transit";
            default -> "driving";
        };
    }

    private String modeLabel(String mode) {
        return switch (normalizeMode(mode)) {
            case "walking" -> "步行";
            case "bicycling" -> "骑行";
            case "transit" -> "公交地铁";
            default -> "驾车";
        };
    }

    private String summarizeRoute(AiTravelPlanDTO draft,
                                  Integer dayNumber,
                                  String mode,
                                  List<AiTravelPlanDTO.AttractionPlanItemDTO> attractions,
                                  DayRoutePlanResponse.RoutePathDTO route) {
        Map<String, Object> compactPayload = buildCompactRouteSummaryPayload(draft, dayNumber, mode, attractions, route);
        return aiTravelClient.summarizeRoute(compactPayload)
                .orElseGet(() -> buildFallbackRouteSummary(dayNumber, mode, attractions, route));
    }

    private String buildFallbackRouteSummary(Integer dayNumber,
                                             String mode,
                                             List<AiTravelPlanDTO.AttractionPlanItemDTO> attractions,
                                             DayRoutePlanResponse.RoutePathDTO route) {
        String joinedNames = attractions.stream()
                .map(AiTravelPlanDTO.AttractionPlanItemDTO::getName)
                .collect(Collectors.joining(" -> "));
        String label = modeLabel(mode);
        if (route == null) {
            return "第 " + dayNumber + " 天将按 " + joinedNames + " 的顺序游览，当前已完成点位规划，可继续查看地图或微调顺序。";
        }
        String distance = humanizeDistance(route.getDistance());
        String duration = humanizeDuration(route.getDuration());
        return "第 " + dayNumber + " 天建议以" + label + "方式按 " + joinedNames + " 的顺序展开，整段路线约 " + distance
                + "，预计通行 " + duration + "，按当前顺序游览可有效减少折返。";
    }

    private List<DayRoutePlanResponse.RoutePointDTO> buildRoutePoints(List<AiTravelPlanDTO.AttractionPlanItemDTO> attractions) {
        return attractions.stream().map(item -> {
            DayRoutePlanResponse.RoutePointDTO point = new DayRoutePlanResponse.RoutePointDTO();
            point.setName(item.getName());
            point.setSortOrder(item.getSortOrder());
            point.setLongitude(AmapClient.scaleCoordinate(item.getLongitude()));
            point.setLatitude(AmapClient.scaleCoordinate(item.getLatitude()));
            return point;
        }).toList();
    }

    private List<DayRoutePlanResponse.RouteLinePointDTO> parsePolyline(String polylineText) {
        if (StringUtils.isBlank(polylineText)) {
            return Collections.emptyList();
        }
        return Arrays.stream(polylineText.split(";"))
                .map(point -> point.split(","))
                .filter(parts -> parts.length == 2)
                .map(parts -> {
                    try {
                        DayRoutePlanResponse.RouteLinePointDTO routePoint = new DayRoutePlanResponse.RouteLinePointDTO();
                        routePoint.setLongitude(AmapClient.scaleCoordinate(new BigDecimal(parts[0].trim())));
                        routePoint.setLatitude(AmapClient.scaleCoordinate(new BigDecimal(parts[1].trim())));
                        return routePoint;
                    } catch (NumberFormatException ignored) {
                        return null;
                    }
                })
                .filter(Objects::nonNull)
                .toList();
    }

    private BigDecimal parseDecimal(String text) {
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private long parseLongSafe(String text) {
        BigDecimal decimal = parseDecimal(StringUtils.trimToEmpty(text));
        return decimal == null ? 0L : decimal.setScale(0, RoundingMode.HALF_UP).longValue();
    }
}
