package com.example.travelassistant.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.example.travelassistant.common.ItineraryStatus;
import com.example.travelassistant.dto.AgentSessionResponse;
import com.example.travelassistant.dto.AiGenerateRequest;
import com.example.travelassistant.dto.AiTravelPlanDTO;
import com.example.travelassistant.dto.ChatMessageDTO;
import com.example.travelassistant.dto.DayRoutePlanResponse;
import com.example.travelassistant.dto.ItineraryDetailResponse;
import com.example.travelassistant.dto.ItineraryListItemVO;
import com.example.travelassistant.dto.ItinerarySaveResponse;
import com.example.travelassistant.dto.RoutePlanRequest;
import com.example.travelassistant.dto.SaveItineraryRequest;
import com.example.travelassistant.entity.Attraction;
import com.example.travelassistant.entity.ChatMessage;
import com.example.travelassistant.entity.Itinerary;
import com.example.travelassistant.entity.ItineraryDayPlan;
import com.example.travelassistant.entity.ItineraryDetail;
import com.example.travelassistant.entity.User;
import com.example.travelassistant.exception.BusinessException;
import com.example.travelassistant.mapper.AttractionMapper;
import com.example.travelassistant.mapper.ChatMessageMapper;
import com.example.travelassistant.mapper.ItineraryDayPlanMapper;
import com.example.travelassistant.mapper.ItineraryDetailMapper;
import com.example.travelassistant.mapper.ItineraryMapper;
import com.example.travelassistant.mapper.UserMapper;
import com.example.travelassistant.service.ItineraryService;
import com.example.travelassistant.service.ai.AiPlanResult;
import com.example.travelassistant.service.ai.AiTravelClient;
import com.example.travelassistant.service.ai.PlannerProgressListener;
import com.example.travelassistant.service.attraction.AttractionSyncService;
import com.example.travelassistant.service.planner.ItineraryDraftHelper;
import com.example.travelassistant.service.planner.PlanningContext;
import com.example.travelassistant.service.ratelimit.UserAiRateLimiter;
import com.example.travelassistant.service.route.RoutePlanService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 行程服务编排实现。
 * 将 AI 规划、高德地图、景点沉淀、路线计算与限流能力解耦到独立组件，本类仅聚焦核心业务流程编排与行程持久化。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ItineraryServiceImpl implements ItineraryService {

    private final ItineraryMapper itineraryMapper;
    private final ItineraryDetailMapper itineraryDetailMapper;
    private final ItineraryDayPlanMapper itineraryDayPlanMapper;
    private final AttractionMapper attractionMapper;
    private final ChatMessageMapper chatMessageMapper;
    private final UserMapper userMapper;

    private final UserAiRateLimiter userAiRateLimiter;
    private final AiTravelClient aiTravelClient;
    private final ItineraryDraftHelper draftHelper;
    private final AttractionSyncService attractionSyncService;
    private final RoutePlanService routePlanService;
    private final TransactionOperations transactionOperations;

    @Override
    public AgentSessionResponse generateDraft(AiGenerateRequest request) {
        return generateDraft(request, PlannerProgressListener.NOOP);
    }

    @Override
    public AgentSessionResponse generateDraft(AiGenerateRequest request, PlannerProgressListener progressListener) {
        PlannerProgressListener listener = progressListener == null ? PlannerProgressListener.NOOP : progressListener;

        if (request.getUserId() == null) {
            throw new BusinessException("用户ID不能为空");
        }
        User user = userMapper.selectById(request.getUserId());
        if (user == null) {
            throw new BusinessException("用户不存在");
        }

        // 单用户限流检查，防止高频刷大模型接口
        userAiRateLimiter.checkAndAcquire(request.getUserId());

        // 1. 调用 AI Agent（支持 Function Calling 工具检索与可观测降级），此阶段不占用数据库事务连接
        listener.onProgress("start", "正在解析你的旅行需求...", null);
        AiPlanResult aiResult = aiTravelClient.generatePlan(request, listener);
        AiTravelPlanDTO plan = aiResult.plan();

        // 2. 归一化上下文并清洗、柔性补足每日景点
        PlanningContext context = draftHelper.resolvePlanningContext(request, plan);
        draftHelper.normalizePlan(context, plan);
        draftHelper.ensureReasonableDailyAttractions(context, request, plan);

        // 3. 并发调用高德 POI 补全坐标/图片并同步沉淀到本地图鉴
        listener.onProgress("hydrate", "正在并发补全景点坐标与实景图片...", "amap_poi_batch");
        attractionSyncService.hydrateAttractions(context.destination(), plan);

        // 4. 仅在最后落库阶段开启短事务，写入 DRAFT 状态草稿和对话记录（不污染“我的行程”与引用热度）
        listener.onProgress("persist", "正在整理草稿并保存会话记录...", null);
        Itinerary itinerary = transactionOperations.execute(status -> persistAgentSession(request, context, plan, aiResult));
        if (itinerary == null) {
            throw new BusinessException("保存草稿会话失败");
        }
        return buildAgentSessionResponse(itinerary.getId(), plan, aiResult);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ItinerarySaveResponse saveItinerary(SaveItineraryRequest request) {
        User user = userMapper.selectById(request.getUserId());
        if (user == null) {
            throw new BusinessException("用户不存在，无法保存行程");
        }
        Itinerary itinerary = request.getItineraryId() == null ? null : itineraryMapper.selectById(request.getItineraryId());
        boolean wasSaved;
        if (itinerary == null) {
            wasSaved = false;
            itinerary = new Itinerary();
            itinerary.setUserId(request.getUserId());
            itinerary.setTitle(request.getTitle());
            itinerary.setCity(request.getCity());
            itinerary.setStatus(ItineraryStatus.SAVED);
            itinerary.setCreateTime(LocalDateTime.now());
            itineraryMapper.insert(itinerary);
        } else {
            wasSaved = ItineraryStatus.isSaved(itinerary.getStatus());
            itinerary.setTitle(request.getTitle());
            itinerary.setCity(request.getCity());
            itinerary.setStatus(ItineraryStatus.SAVED);
            itineraryMapper.updateById(itinerary);
        }

        AiTravelPlanDTO plan = new AiTravelPlanDTO();
        plan.setTitle(request.getTitle());
        plan.setDestination(request.getCity());
        plan.setDailySchedules(Optional.ofNullable(request.getDailySchedules()).orElse(Collections.emptyList()));
        plan.setTotalDays(plan.getDailySchedules().size());

        // 正式保存时才记入景点引用次数；如果此前已经是 SAVED 状态，则先扣减旧引用再累加新引用
        rewriteItineraryDetails(itinerary.getId(), request.getCity(), plan, wasSaved, true);
        rewriteDayPlans(itinerary.getId(), plan, Boolean.TRUE.equals(request.getModified()));
        return new ItinerarySaveResponse(itinerary.getId());
    }

    @Override
    public DayRoutePlanResponse planDayRoute(RoutePlanRequest request) {
        return routePlanService.buildDayRoutePlan(
                Optional.ofNullable(request.getDraft()).orElseThrow(() -> new BusinessException("草稿不能为空")),
                Optional.ofNullable(request.getDayNumber()).orElseThrow(() -> new BusinessException("天数不能为空")),
                StringUtils.defaultIfBlank(request.getMode(), "driving"),
                true);
    }

    @Override
    public ItineraryDetailResponse getItineraryDetail(Long id) {
        ItineraryDetailResponse response = itineraryMapper.selectItineraryDetail(id);
        if (response == null) {
            throw new BusinessException("行程不存在");
        }
        response.setDailySchedules(Optional.ofNullable(response.getDailySchedules()).orElseGet(ArrayList::new));
        response.getDailySchedules().removeIf(day -> day.getDayNumber() == null);
        response.getDailySchedules().sort(Comparator.comparing(
                ItineraryDetailResponse.DailyScheduleVO::getDayNumber, Comparator.nullsLast(Integer::compareTo)));
        response.getDailySchedules().forEach(day -> {
            day.setRouteDistance(routePlanService.formatDistanceForStorage(day.getRouteDistance()));
            day.setRouteDuration(routePlanService.formatDurationForStorage(day.getRouteDuration()));
            day.setAttractions(Optional.ofNullable(day.getAttractions()).orElseGet(ArrayList::new));
            day.getAttractions().removeIf(item -> item.getDetailId() == null);
            day.getAttractions().sort(Comparator.comparing(
                    ItineraryDetailResponse.AttractionVO::getSortOrder, Comparator.nullsLast(Integer::compareTo)));
        });
        response.setTotalDays(response.getDailySchedules().size());
        return response;
    }

    @Override
    public List<ChatMessageDTO> listItineraryMessages(Long itineraryId) {
        return chatMessageMapper.selectList(new LambdaQueryWrapper<ChatMessage>()
                        .eq(ChatMessage::getItineraryId, itineraryId)
                        .orderByAsc(ChatMessage::getCreateTime)
                        .orderByAsc(ChatMessage::getId))
                .stream()
                .map(this::toChatMessageDTO)
                .toList();
    }

    @Override
    public List<ItineraryListItemVO> listUserItineraries(Long userId) {
        // 仅展示用户已正式保存的行程（过滤掉 AI 对话过程中未保存的 DRAFT 草稿）
        List<Itinerary> itineraries = itineraryMapper.selectList(new LambdaQueryWrapper<Itinerary>()
                .eq(Itinerary::getUserId, userId)
                .and(wrapper -> wrapper.eq(Itinerary::getStatus, ItineraryStatus.SAVED).or().isNull(Itinerary::getStatus))
                .orderByDesc(Itinerary::getCreateTime)
                .orderByDesc(Itinerary::getId));

        if (itineraries.isEmpty()) {
            return Collections.emptyList();
        }

        List<Long> itineraryIds = itineraries.stream().map(Itinerary::getId).toList();
        Map<Long, Long> countMap = itineraryDetailMapper.selectMaps(new QueryWrapper<ItineraryDetail>()
                        .select("itinerary_id", "count(*) as total")
                        .in("itinerary_id", itineraryIds)
                        .groupBy("itinerary_id"))
                .stream()
                .collect(Collectors.toMap(
                        map -> ((Number) map.get("itinerary_id")).longValue(),
                        map -> ((Number) map.get("total")).longValue()));

        Map<Long, List<ItineraryDayPlan>> dayPlanMap = itineraryDayPlanMapper.selectList(new LambdaQueryWrapper<ItineraryDayPlan>()
                        .in(ItineraryDayPlan::getItineraryId, itineraryIds)
                        .orderByAsc(ItineraryDayPlan::getDayNumber))
                .stream()
                .collect(Collectors.groupingBy(ItineraryDayPlan::getItineraryId));

        Map<Long, String> coverImageMap = buildItineraryCoverImageMap(itineraryIds);

        return itineraries.stream().map(itinerary -> {
            ItineraryListItemVO item = new ItineraryListItemVO();
            item.setId(itinerary.getId());
            item.setTitle(itinerary.getTitle());
            item.setCity(itinerary.getCity());
            item.setCreateTime(itinerary.getCreateTime());
            item.setTotalDays(dayPlanMap.getOrDefault(itinerary.getId(), Collections.emptyList()).size());
            item.setAttractionCount(countMap.getOrDefault(itinerary.getId(), 0L).intValue());
            item.setCoverImageUrl(coverImageMap.get(itinerary.getId()));
            item.setRouteSummary(dayPlanMap.getOrDefault(itinerary.getId(), Collections.emptyList()).stream()
                    .findFirst()
                    .map(ItineraryDayPlan::getRouteSummary)
                    .orElse(null));
            return item;
        }).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteDetail(Long detailId) {
        ItineraryDetail detail = itineraryDetailMapper.selectById(detailId);
        if (detail == null) {
            throw new BusinessException("行程明细不存在");
        }
        Itinerary itinerary = itineraryMapper.selectById(detail.getItineraryId());
        itineraryDetailMapper.deleteById(detailId);
        if (itinerary == null || ItineraryStatus.isSaved(itinerary.getStatus())) {
            attractionSyncService.decrementAttractionReference(detail.getAttractionId(), 1L);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteItinerary(Long itineraryId) {
        Itinerary itinerary = itineraryMapper.selectById(itineraryId);
        if (itinerary == null) {
            throw new BusinessException("行程不存在");
        }
        boolean wasSaved = ItineraryStatus.isSaved(itinerary.getStatus());
        List<ItineraryDetail> details = itineraryDetailMapper.selectList(new LambdaQueryWrapper<ItineraryDetail>()
                .eq(ItineraryDetail::getItineraryId, itineraryId));
        Map<Long, Long> grouped = details.stream()
                .filter(detail -> detail.getAttractionId() != null)
                .collect(Collectors.groupingBy(ItineraryDetail::getAttractionId, Collectors.counting()));
        itineraryDetailMapper.delete(new LambdaQueryWrapper<ItineraryDetail>()
                .eq(ItineraryDetail::getItineraryId, itineraryId));
        itineraryDayPlanMapper.delete(new LambdaQueryWrapper<ItineraryDayPlan>()
                .eq(ItineraryDayPlan::getItineraryId, itineraryId));
        chatMessageMapper.delete(new LambdaQueryWrapper<ChatMessage>()
                .eq(ChatMessage::getItineraryId, itineraryId));
        itineraryMapper.deleteById(itineraryId);
        if (wasSaved) {
            grouped.forEach(attractionSyncService::decrementAttractionReference);
        }
    }

    private Itinerary persistAgentSession(AiGenerateRequest request,
                                          PlanningContext context,
                                          AiTravelPlanDTO plan,
                                          AiPlanResult aiResult) {
        Itinerary existing = request.getItineraryId() == null ? null : itineraryMapper.selectById(request.getItineraryId());
        boolean wasSaved = existing != null && ItineraryStatus.isSaved(existing.getStatus());

        Itinerary itinerary;
        if (existing == null) {
            itinerary = new Itinerary();
            itinerary.setUserId(request.getUserId());
            itinerary.setTitle(plan.getTitle());
            itinerary.setCity(context.destination());
            itinerary.setStatus(ItineraryStatus.DRAFT);
            itinerary.setCreateTime(LocalDateTime.now());
            itineraryMapper.insert(itinerary);
        } else {
            itinerary = existing;
            itinerary.setTitle(plan.getTitle());
            itinerary.setCity(context.destination());
            itineraryMapper.updateById(itinerary);
        }

        // 草稿态不增加景点引用热度；仅在延续编辑一条已保存行程时才维持引用计数同步
        boolean keepSavedRef = wasSaved;
        rewriteItineraryDetails(itinerary.getId(), context.destination(), plan, wasSaved, keepSavedRef);
        appendChatMessages(
                itinerary.getId(),
                request.getMessage(),
                draftHelper.buildAssistantSummary(plan, aiResult.aiFallback(), aiResult.fallbackReason()));
        return itinerary;
    }

    private void rewriteItineraryDetails(Long itineraryId,
                                         String city,
                                         AiTravelPlanDTO plan,
                                         boolean decrementOldReferences,
                                         boolean incrementNewReferences) {
        List<ItineraryDetail> existingDetails = itineraryDetailMapper.selectList(new LambdaQueryWrapper<ItineraryDetail>()
                .eq(ItineraryDetail::getItineraryId, itineraryId));
        Map<Long, Long> grouped = existingDetails.stream()
                .filter(detail -> detail.getAttractionId() != null)
                .collect(Collectors.groupingBy(ItineraryDetail::getAttractionId, Collectors.counting()));
        itineraryDetailMapper.delete(new LambdaQueryWrapper<ItineraryDetail>()
                .eq(ItineraryDetail::getItineraryId, itineraryId));
        if (decrementOldReferences) {
            grouped.forEach(attractionSyncService::decrementAttractionReference);
        }

        for (AiTravelPlanDTO.DailyScheduleDTO schedule : Optional.ofNullable(plan.getDailySchedules()).orElse(Collections.emptyList())) {
            List<AiTravelPlanDTO.AttractionPlanItemDTO> attractions = Optional.ofNullable(schedule.getAttractions())
                    .orElse(Collections.emptyList());
            for (int index = 0; index < attractions.size(); index++) {
                AiTravelPlanDTO.AttractionPlanItemDTO item = attractions.get(index);
                if (StringUtils.isBlank(item.getName())) {
                    continue;
                }
                Attraction attraction = attractionSyncService.upsertAttraction(city, item, incrementNewReferences);
                ItineraryDetail detail = new ItineraryDetail();
                detail.setItineraryId(itineraryId);
                detail.setAttractionId(attraction.getId());
                detail.setDayNumber(schedule.getDayNumber());
                detail.setSortOrder(item.getSortOrder() != null ? item.getSortOrder() : index + 1);
                itineraryDetailMapper.insert(detail);
            }
        }
    }

    private void rewriteDayPlans(Long itineraryId, AiTravelPlanDTO plan, boolean shouldRecalculateRoutes) {
        itineraryDayPlanMapper.delete(new LambdaQueryWrapper<ItineraryDayPlan>()
                .eq(ItineraryDayPlan::getItineraryId, itineraryId));

        for (AiTravelPlanDTO.DailyScheduleDTO schedule : Optional.ofNullable(plan.getDailySchedules()).orElse(Collections.emptyList())) {
            if (schedule.getDayNumber() == null) {
                continue;
            }
            if (shouldRecalculateRoutes
                    && Optional.ofNullable(schedule.getAttractions()).orElse(Collections.emptyList()).size() > 1) {
                DayRoutePlanResponse routePlan = routePlanService.buildDayRoutePlan(plan, schedule.getDayNumber(), "driving", true);
                schedule.setRouteSummary(routePlan.getSummary());
                if (!routePlan.getRoutes().isEmpty()) {
                    schedule.setRouteDistance(routePlan.getRoutes().get(0).getDistance());
                    schedule.setRouteDuration(routePlan.getRoutes().get(0).getDuration());
                }
            }

            ItineraryDayPlan dayPlan = new ItineraryDayPlan();
            dayPlan.setItineraryId(itineraryId);
            dayPlan.setDayNumber(schedule.getDayNumber());
            dayPlan.setRouteSummary(schedule.getRouteSummary());
            dayPlan.setRouteDistance(routePlanService.formatDistanceForStorage(schedule.getRouteDistance()));
            dayPlan.setRouteDuration(routePlanService.formatDurationForStorage(schedule.getRouteDuration()));
            dayPlan.setCreateTime(LocalDateTime.now());
            dayPlan.setUpdateTime(LocalDateTime.now());
            itineraryDayPlanMapper.insert(dayPlan);
        }
    }

    private void appendChatMessages(Long itineraryId, String userMessage, String assistantMessage) {
        LocalDateTime now = LocalDateTime.now();
        if (StringUtils.isNotBlank(userMessage)) {
            ChatMessage userChat = new ChatMessage();
            userChat.setItineraryId(itineraryId);
            userChat.setSender("USER");
            userChat.setContent(userMessage.trim());
            userChat.setCreateTime(now);
            chatMessageMapper.insert(userChat);
        }
        ChatMessage botChat = new ChatMessage();
        botChat.setItineraryId(itineraryId);
        botChat.setSender("BOT");
        botChat.setContent(assistantMessage);
        botChat.setCreateTime(now);
        chatMessageMapper.insert(botChat);
    }

    private AgentSessionResponse buildAgentSessionResponse(Long itineraryId, AiTravelPlanDTO plan, AiPlanResult aiResult) {
        AgentSessionResponse response = new AgentSessionResponse();
        response.setItineraryId(itineraryId);
        applyStoredDayPlanMetadata(itineraryId, plan);
        response.setCurrentDraft(plan);
        response.setAiFallback(aiResult.aiFallback());
        response.setFallbackReason(aiResult.fallbackReason());
        response.setToolTraces(new ArrayList<>(aiResult.toolTraces()));
        List<ChatMessageDTO> messages = chatMessageMapper.selectList(new LambdaQueryWrapper<ChatMessage>()
                        .eq(ChatMessage::getItineraryId, itineraryId)
                        .orderByAsc(ChatMessage::getCreateTime)
                        .orderByAsc(ChatMessage::getId))
                .stream()
                .map(this::toChatMessageDTO)
                .toList();
        response.setMessages(messages);
        return response;
    }

    private void applyStoredDayPlanMetadata(Long itineraryId, AiTravelPlanDTO plan) {
        Map<Integer, ItineraryDayPlan> dayPlanMap = itineraryDayPlanMapper.selectList(new LambdaQueryWrapper<ItineraryDayPlan>()
                        .eq(ItineraryDayPlan::getItineraryId, itineraryId))
                .stream()
                .collect(Collectors.toMap(ItineraryDayPlan::getDayNumber, item -> item, (left, right) -> left));

        for (AiTravelPlanDTO.DailyScheduleDTO schedule : Optional.ofNullable(plan.getDailySchedules()).orElse(Collections.emptyList())) {
            ItineraryDayPlan stored = dayPlanMap.get(schedule.getDayNumber());
            if (stored == null) {
                continue;
            }
            schedule.setRouteSummary(stored.getRouteSummary());
            schedule.setRouteDistance(routePlanService.formatDistanceForStorage(stored.getRouteDistance()));
            schedule.setRouteDuration(routePlanService.formatDurationForStorage(stored.getRouteDuration()));
        }
    }

    private Map<Long, String> buildItineraryCoverImageMap(List<Long> itineraryIds) {
        if (itineraryIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<ItineraryDetail> details = itineraryDetailMapper.selectList(new LambdaQueryWrapper<ItineraryDetail>()
                .in(ItineraryDetail::getItineraryId, itineraryIds)
                .orderByAsc(ItineraryDetail::getDayNumber)
                .orderByAsc(ItineraryDetail::getSortOrder));
        Map<Long, Long> firstAttractionMap = new LinkedHashMap<>();
        for (ItineraryDetail detail : details) {
            firstAttractionMap.putIfAbsent(detail.getItineraryId(), detail.getAttractionId());
        }
        if (firstAttractionMap.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, Attraction> attractionMap = attractionMapper.selectBatchIds(firstAttractionMap.values()).stream()
                .collect(Collectors.toMap(Attraction::getId, item -> item));
        Map<Long, String> coverMap = new LinkedHashMap<>();
        firstAttractionMap.forEach((itineraryId, attractionId) -> {
            Attraction attraction = attractionMap.get(attractionId);
            if (attraction != null) {
                coverMap.put(itineraryId, attraction.getImageUrl());
            }
        });
        return coverMap;
    }

    private ChatMessageDTO toChatMessageDTO(ChatMessage message) {
        ChatMessageDTO dto = new ChatMessageDTO();
        dto.setId(message.getId());
        dto.setSender(message.getSender());
        dto.setContent(message.getContent());
        dto.setCreateTime(message.getCreateTime());
        return dto;
    }
}
