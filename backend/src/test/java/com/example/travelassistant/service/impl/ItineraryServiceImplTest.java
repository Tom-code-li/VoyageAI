package com.example.travelassistant.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.travelassistant.common.ItineraryStatus;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import com.example.travelassistant.dto.AgentSessionResponse;
import com.example.travelassistant.dto.AiGenerateRequest;
import com.example.travelassistant.dto.AiTravelPlanDTO;
import com.example.travelassistant.dto.DashboardSummaryVO;
import com.example.travelassistant.dto.SaveItineraryRequest;
import com.example.travelassistant.entity.Attraction;
import com.example.travelassistant.entity.Itinerary;
import com.example.travelassistant.entity.ItineraryDayPlan;
import com.example.travelassistant.entity.ItineraryDetail;
import com.example.travelassistant.entity.User;
import com.example.travelassistant.mapper.AttractionMapper;
import com.example.travelassistant.mapper.ChatMessageMapper;
import com.example.travelassistant.mapper.ItineraryDayPlanMapper;
import com.example.travelassistant.mapper.ItineraryDetailMapper;
import com.example.travelassistant.mapper.ItineraryMapper;
import com.example.travelassistant.mapper.UserMapper;
import com.example.travelassistant.service.ai.AiPlanResult;
import com.example.travelassistant.service.ai.AiTravelClient;
import com.example.travelassistant.service.attraction.AttractionSyncService;
import com.example.travelassistant.service.planner.ItineraryDraftHelper;
import com.example.travelassistant.service.planner.PlanningContext;
import com.example.travelassistant.service.ratelimit.UserAiRateLimiter;
import com.example.travelassistant.service.route.RoutePlanService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionOperations;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ItineraryServiceImplTest {

    @Mock
    private ItineraryMapper itineraryMapper;
    @Mock
    private ItineraryDetailMapper itineraryDetailMapper;
    @Mock
    private ItineraryDayPlanMapper itineraryDayPlanMapper;
    @Mock
    private AttractionMapper attractionMapper;
    @Mock
    private ChatMessageMapper chatMessageMapper;
    @Mock
    private UserMapper userMapper;
    @Mock
    private UserAiRateLimiter userAiRateLimiter;
    @Mock
    private AiTravelClient aiTravelClient;
    @Mock
    private ItineraryDraftHelper draftHelper;
    @Mock
    private AttractionSyncService attractionSyncService;
    @Mock
    private RoutePlanService routePlanService;

    private ItineraryServiceImpl itineraryService;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Itinerary.class);
    }

    @BeforeEach
    void setUp() {
        itineraryService = new ItineraryServiceImpl(
                itineraryMapper,
                itineraryDetailMapper,
                itineraryDayPlanMapper,
                attractionMapper,
                chatMessageMapper,
                userMapper,
                userAiRateLimiter,
                aiTravelClient,
                draftHelper,
                attractionSyncService,
                routePlanService,
                TransactionOperations.withoutTransaction());
    }

    @Test
    void generateDraftShouldSaveAsDraftWithoutIncrementingAttractionReference() {
        User user = new User();
        user.setId(1L);
        when(userMapper.selectById(1L)).thenReturn(user);

        AiTravelPlanDTO plan = buildSingleDayPlan("北京", "故宫博物院");
        when(aiTravelClient.generatePlan(any(), any()))
                .thenReturn(AiPlanResult.fallback(plan, "未配置 AI API Key", List.of("检索本地图鉴")));
        when(draftHelper.resolvePlanningContext(any(), any()))
                .thenReturn(new PlanningContext("北京", null, null, 1));
        when(draftHelper.buildAssistantSummary(any(), eq(true), eq("未配置 AI API Key")))
                .thenReturn("已更新北京行程（本地兜底）");

        doAnswer(invocation -> {
            Itinerary inserted = invocation.getArgument(0);
            inserted.setId(100L);
            return 1;
        }).when(itineraryMapper).insert(any(Itinerary.class));

        Attraction attraction = new Attraction();
        attraction.setId(10L);
        attraction.setName("故宫博物院");
        when(attractionSyncService.upsertAttraction(eq("北京"), any(), eq(false))).thenReturn(attraction);
        when(itineraryDetailMapper.selectList(any())).thenReturn(List.of());
        when(itineraryDayPlanMapper.selectList(any())).thenReturn(List.of());
        when(chatMessageMapper.selectList(any())).thenReturn(List.of());

        AiGenerateRequest request = new AiGenerateRequest();
        request.setUserId(1L);
        request.setMessage("去北京玩1天");

        AgentSessionResponse response = itineraryService.generateDraft(request);

        ArgumentCaptor<Itinerary> itineraryCaptor = ArgumentCaptor.forClass(Itinerary.class);
        verify(itineraryMapper).insert(itineraryCaptor.capture());
        assertEquals(ItineraryStatus.DRAFT, itineraryCaptor.getValue().getStatus());
        assertTrue(response.isAiFallback());
        assertEquals("未配置 AI API Key", response.getFallbackReason());
        assertEquals(List.of("检索本地图鉴"), response.getToolTraces());
        verify(attractionSyncService).upsertAttraction(eq("北京"), any(), eq(false));
        verify(attractionSyncService, never()).upsertAttraction(eq("北京"), any(), eq(true));
    }

    @Test
    void saveItineraryShouldPromoteDraftToSavedAndFormatDistanceDuration() {
        User user = new User();
        user.setId(1L);
        when(userMapper.selectById(1L)).thenReturn(user);

        Itinerary existingDraft = new Itinerary();
        existingDraft.setId(100L);
        existingDraft.setUserId(1L);
        existingDraft.setStatus(ItineraryStatus.DRAFT);
        when(itineraryMapper.selectById(100L)).thenReturn(existingDraft);
        when(itineraryDetailMapper.selectList(any())).thenReturn(List.of());

        Attraction attraction = new Attraction();
        attraction.setId(10L);
        when(attractionSyncService.upsertAttraction(eq("北京"), any(), eq(true))).thenReturn(attraction);
        when(routePlanService.formatDistanceForStorage("12340")).thenReturn("12.3 公里");
        when(routePlanService.formatDurationForStorage("2580")).thenReturn("43 分钟");

        AiTravelPlanDTO.DailyScheduleDTO day = buildSingleDayPlan("北京", "故宫博物院").getDailySchedules().get(0);
        day.setRouteDistance("12340");
        day.setRouteDuration("2580");
        day.setRouteSummary("故宫一日游");

        SaveItineraryRequest request = new SaveItineraryRequest();
        request.setItineraryId(100L);
        request.setUserId(1L);
        request.setTitle("北京经典1日游");
        request.setCity("北京");
        request.setModified(false);
        request.setDailySchedules(List.of(day));

        itineraryService.saveItinerary(request);

        assertEquals(ItineraryStatus.SAVED, existingDraft.getStatus());
        verify(itineraryMapper).updateById(existingDraft);
        // 由 DRAFT 升级为 SAVED：不扣减旧草稿引用，只增加正式保存后的引用
        verify(attractionSyncService, never()).decrementAttractionReference(any(), any());
        verify(attractionSyncService).upsertAttraction(eq("北京"), any(), eq(true));

        ArgumentCaptor<ItineraryDayPlan> dayPlanCaptor = ArgumentCaptor.forClass(ItineraryDayPlan.class);
        verify(itineraryDayPlanMapper).insert(dayPlanCaptor.capture());
        assertEquals("12.3 公里", dayPlanCaptor.getValue().getRouteDistance());
        assertEquals("43 分钟", dayPlanCaptor.getValue().getRouteDuration());
    }

    @Test
    void deleteDraftShouldNotDecrementAttractionReference() {
        Itinerary draft = new Itinerary();
        draft.setId(55L);
        draft.setStatus(ItineraryStatus.DRAFT);
        when(itineraryMapper.selectById(55L)).thenReturn(draft);

        ItineraryDetail detail = new ItineraryDetail();
        detail.setItineraryId(55L);
        detail.setAttractionId(10L);
        when(itineraryDetailMapper.selectList(any())).thenReturn(List.of(detail));

        itineraryService.deleteItinerary(55L);

        verify(attractionSyncService, never()).decrementAttractionReference(any(), any());
        verify(itineraryMapper).deleteById(55L);
    }

    @Test
    void dashboardShouldCalculateExactAverageAttractionsPerSavedItinerary() {
        DashboardServiceImpl dashboardService = new DashboardServiceImpl(
                attractionMapper, itineraryMapper, itineraryDetailMapper, userMapper);

        Itinerary i1 = new Itinerary();
        i1.setId(1L);
        Itinerary i2 = new Itinerary();
        i2.setId(2L);

        when(attractionMapper.selectCount(null)).thenReturn(8L);
        when(userMapper.selectTotalUserCount()).thenReturn(3L);
        when(itineraryMapper.selectList(any())).thenReturn(List.of(i1, i2));
        when(itineraryDetailMapper.selectCount(any())).thenReturn(5L);

        DashboardSummaryVO summary = dashboardService.getSummary(null);

        assertEquals(2L, summary.getItineraryCount());
        assertEquals(new BigDecimal("2.5"), summary.getAvgAttractionsPerItinerary());
    }

    private AiTravelPlanDTO buildSingleDayPlan(String city, String attractionName) {
        AiTravelPlanDTO plan = new AiTravelPlanDTO();
        plan.setTitle(city + "1日游");
        plan.setDestination(city);
        plan.setTotalDays(1);

        AiTravelPlanDTO.AttractionPlanItemDTO item = new AiTravelPlanDTO.AttractionPlanItemDTO();
        item.setName(attractionName);
        item.setSortOrder(1);
        item.setSuggestedHours(new BigDecimal("3.0"));

        AiTravelPlanDTO.DailyScheduleDTO day = new AiTravelPlanDTO.DailyScheduleDTO();
        day.setDayNumber(1);
        day.setAttractions(List.of(item));
        plan.setDailySchedules(List.of(day));
        return plan;
    }
}
