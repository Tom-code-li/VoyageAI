package com.example.travelassistant.service.planner;

import com.example.travelassistant.dto.AiGenerateRequest;
import com.example.travelassistant.dto.AiTravelPlanDTO;
import com.example.travelassistant.entity.Attraction;
import com.example.travelassistant.service.attraction.AttractionSyncService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ItineraryDraftHelperTest {

    @Mock
    private AttractionSyncService attractionSyncService;

    private ItineraryDraftHelper helper;

    @BeforeEach
    void setUp() {
        helper = new ItineraryDraftHelper(attractionSyncService, new ObjectMapper());
    }

    @Test
    void shouldResolveDestinationAndChineseDayCountFromNaturalLanguage() {
        AiGenerateRequest request = new AiGenerateRequest();
        request.setMessage("给我制定四天游玩北京的计划，带老人多吃烤鸭");

        PlanningContext context = helper.resolvePlanningContext(request, null);

        assertEquals("北京", context.destination());
        assertEquals(4, context.totalDays());
    }

    @Test
    void shouldKeepSingleFullDayAttractionWhileSupplementingEmptyDay() {
        Attraction local = new Attraction();
        local.setName("天坛公园");
        local.setCity("北京");
        local.setPlayTime(new BigDecimal("2.5"));
        when(attractionSyncService.listTopByCity(eq("北京"), anyInt())).thenReturn(List.of(local));

        AiTravelPlanDTO plan = new AiTravelPlanDTO();
        plan.setDestination("北京");
        plan.setTotalDays(2);

        AiTravelPlanDTO.DailyScheduleDTO day1 = new AiTravelPlanDTO.DailyScheduleDTO();
        day1.setDayNumber(1);
        AiTravelPlanDTO.AttractionPlanItemDTO universal = new AiTravelPlanDTO.AttractionPlanItemDTO();
        universal.setName("环球影城");
        universal.setSuggestedHours(new BigDecimal("8.0"));
        day1.setAttractions(new ArrayList<>(List.of(universal)));

        AiTravelPlanDTO.DailyScheduleDTO day2 = new AiTravelPlanDTO.DailyScheduleDTO();
        day2.setDayNumber(2);
        day2.setAttractions(new ArrayList<>());

        plan.setDailySchedules(new ArrayList<>(List.of(day1, day2)));

        PlanningContext context = new PlanningContext("北京", null, null, 2);
        AiGenerateRequest request = new AiGenerateRequest();
        helper.normalizePlan(context, plan);
        helper.ensureReasonableDailyAttractions(context, request, plan);

        // 第一天单个 8 小时大景点保持 1 个不强塞
        assertEquals(1, plan.getDailySchedules().get(0).getAttractions().size());
        // 第二天空日程柔性补足到 2 个，且优先复用本地高热景点
        assertEquals(2, plan.getDailySchedules().get(1).getAttractions().size());
        assertEquals("天坛公园", plan.getDailySchedules().get(1).getAttractions().get(0).getName());
    }

    @Test
    void shouldDeleteAttractionInFallbackModificationMode() {
        AiTravelPlanDTO current = new AiTravelPlanDTO();
        current.setDestination("成都");
        current.setTotalDays(1);
        AiTravelPlanDTO.DailyScheduleDTO day1 = new AiTravelPlanDTO.DailyScheduleDTO();
        day1.setDayNumber(1);
        AiTravelPlanDTO.AttractionPlanItemDTO a1 = new AiTravelPlanDTO.AttractionPlanItemDTO();
        a1.setName("武侯祠");
        AiTravelPlanDTO.AttractionPlanItemDTO a2 = new AiTravelPlanDTO.AttractionPlanItemDTO();
        a2.setName("宽窄巷子");
        day1.setAttractions(new ArrayList<>(List.of(a1, a2)));
        current.setDailySchedules(new ArrayList<>(List.of(day1)));

        AiGenerateRequest request = new AiGenerateRequest();
        request.setCurrentDraft(current);
        request.setMessage("删掉第1天的宽窄巷子");

        AiTravelPlanDTO updated = helper.buildFallbackPlan(request);

        assertEquals(1, updated.getDailySchedules().get(0).getAttractions().size());
        assertEquals("武侯祠", updated.getDailySchedules().get(0).getAttractions().get(0).getName());
    }

    @Test
    void shouldAnnotateFallbackReasonInAssistantSummary() {
        AiTravelPlanDTO plan = new AiTravelPlanDTO();
        plan.setDestination("杭州");
        plan.setTotalDays(2);
        plan.setDailySchedules(List.of());

        String summary = helper.buildAssistantSummary(plan, true, "未配置 AI API Key");
        assertTrue(summary.contains("本地兜底模式"));
        assertTrue(summary.contains("未配置 AI API Key"));
    }
}
