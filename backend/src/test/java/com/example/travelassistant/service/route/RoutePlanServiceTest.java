package com.example.travelassistant.service.route;

import com.example.travelassistant.dto.AiTravelPlanDTO;
import com.example.travelassistant.dto.DayRoutePlanResponse;
import com.example.travelassistant.service.ai.AiTravelClient;
import com.example.travelassistant.service.amap.AmapClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RoutePlanServiceTest {

    @Mock
    private AmapClient amapClient;

    @Mock
    private AiTravelClient aiTravelClient;

    private RoutePlanService routePlanService;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        routePlanService = new RoutePlanService(amapClient, aiTravelClient);
        objectMapper = new ObjectMapper();
    }

    @Test
    void shouldHumanizeDistanceAndDurationIdempotently() {
        assertEquals("850 米", routePlanService.humanizeDistance("850"));
        assertEquals("12.3 公里", routePlanService.humanizeDistance("12345"));
        assertEquals("12.3 公里", routePlanService.humanizeDistance("12.3 公里"));

        assertEquals("43 分钟", routePlanService.humanizeDuration("2580"));
        assertEquals("1 小时30 分钟", routePlanService.humanizeDuration("5400"));
        assertEquals("43 分钟", routePlanService.humanizeDuration("43 分钟"));

        assertNull(routePlanService.formatDistanceForStorage(" "));
        assertEquals("6.0 公里", routePlanService.formatDistanceForStorage("6000"));
    }

    @Test
    void shouldParseAmapRouteAndSendCompactSummaryWithoutRawPolyline() throws Exception {
        String amapJson = """
                {
                  "status": "1",
                  "route": {
                    "paths": [
                      {
                        "distance": "12340",
                        "strategy": "速度最快",
                        "cost": { "duration": "2580" },
                        "steps": [
                          {
                            "instruction": "沿东长安街向东行驶 2 公里",
                            "road_name": "东长安街",
                            "step_distance": "2000",
                            "cost": { "duration": "420" },
                            "polyline": "116.397477,39.908692;116.417312,39.887977"
                          }
                        ]
                      }
                    ]
                  }
                }
                """;
        JsonNode routeNode = objectMapper.readTree(amapJson);
        when(amapClient.fetchDrivingRoute(any())).thenReturn(routeNode);
        when(aiTravelClient.summarizeRoute(any())).thenReturn(Optional.of("今天从故宫到天坛路线非常顺畅。"));

        AiTravelPlanDTO draft = buildSampleTwoPointDraft();
        DayRoutePlanResponse response = routePlanService.buildDayRoutePlan(draft, 1, "driving", true);

        assertFalse(response.isFallback());
        assertEquals("今天从故宫到天坛路线非常顺畅。", response.getSummary());
        assertEquals(1, response.getRoutes().size());
        assertEquals("12.3 公里", response.getRoutes().get(0).getDistance());
        assertEquals("43 分钟", response.getRoutes().get(0).getDuration());
        assertEquals(2, response.getRoutes().get(0).getPolyline().size());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(aiTravelClient).summarizeRoute(captor.capture());
        String serialized = objectMapper.writeValueAsString(captor.getValue());
        // 确认传给 AI 的精简载荷里不再包含原始经纬度 polyline 坐标串
        assertFalse(serialized.contains("116.397477"));
        assertTrue(serialized.contains("东长安街"));
    }

    @Test
    void shouldPlanSegmentedWalkingAndTransitRoutes() throws Exception {
        String walkJson = """
                {
                  "status": "1",
                  "route": {
                    "paths": [
                      {
                        "distance": "1500",
                        "cost": { "duration": "1200" },
                        "steps": [
                          {
                            "instruction": "沿南池子大街向南步行 1.5 公里",
                            "road_name": "南池子大街",
                            "step_distance": "1500",
                            "cost": { "duration": "1200" },
                            "polyline": "116.397477,39.908692;116.417312,39.887977"
                          }
                        ]
                      }
                    ]
                  }
                }
                """;
        when(amapClient.fetchWalkingSegment(any(), any())).thenReturn(objectMapper.readTree(walkJson));
        when(aiTravelClient.summarizeRoute(any())).thenReturn(Optional.empty());

        AiTravelPlanDTO draft = buildSampleTwoPointDraft();
        DayRoutePlanResponse walkResp = routePlanService.buildDayRoutePlan(draft, 1, "walking", true);

        assertFalse(walkResp.isFallback());
        assertEquals("walking", walkResp.getMode());
        assertEquals("1.5 公里", walkResp.getRoutes().get(0).getDistance());
        assertEquals("20 分钟", walkResp.getRoutes().get(0).getDuration());
        assertTrue(walkResp.getSummary().contains("步行"));

        String transitJson = """
                {
                  "status": "1",
                  "route": {
                    "transits": [
                      {
                        "distance": "4200",
                        "cost": { "duration": "1500" },
                        "segments": [
                          {
                            "walking": {
                              "distance": "350",
                              "cost": { "duration": "300" },
                              "steps": [{ "polyline": "116.397477,39.908692;116.401000,39.905000" }]
                            },
                            "bus": {
                              "buslines": [
                                {
                                  "name": "地铁5号线",
                                  "distance": "3850",
                                  "cost": { "duration": "1200" },
                                  "departure_stop": { "name": "东单" },
                                  "arrival_stop": { "name": "天坛东门" },
                                  "polyline": "116.401000,39.905000;116.417312,39.887977"
                                }
                              ]
                            }
                          }
                        ]
                      }
                    ]
                  }
                }
                """;
        when(amapClient.fetchTransitSegment(any(), any(), any())).thenReturn(objectMapper.readTree(transitJson));

        DayRoutePlanResponse transitResp = routePlanService.buildDayRoutePlan(draft, 1, "transit", true);

        assertFalse(transitResp.isFallback());
        assertEquals("transit", transitResp.getMode());
        assertEquals("4.2 公里", transitResp.getRoutes().get(0).getDistance());
        assertEquals("25 分钟", transitResp.getRoutes().get(0).getDuration());
        assertTrue(transitResp.getRoutes().get(0).getSteps().stream().anyMatch(s -> s.getInstruction().contains("地铁5号线")));
        assertTrue(transitResp.getSummary().contains("公交地铁"));
    }

    private AiTravelPlanDTO buildSampleTwoPointDraft() {
        AiTravelPlanDTO draft = new AiTravelPlanDTO();
        draft.setTitle("北京一日游");
        draft.setDestination("北京");

        AiTravelPlanDTO.AttractionPlanItemDTO p1 = new AiTravelPlanDTO.AttractionPlanItemDTO();
        p1.setName("故宫博物院");
        p1.setSortOrder(1);
        p1.setLongitude(new BigDecimal("116.397477"));
        p1.setLatitude(new BigDecimal("39.908692"));

        AiTravelPlanDTO.AttractionPlanItemDTO p2 = new AiTravelPlanDTO.AttractionPlanItemDTO();
        p2.setName("天坛公园");
        p2.setSortOrder(2);
        p2.setLongitude(new BigDecimal("116.417312"));
        p2.setLatitude(new BigDecimal("39.887977"));

        AiTravelPlanDTO.DailyScheduleDTO day = new AiTravelPlanDTO.DailyScheduleDTO();
        day.setDayNumber(1);
        day.setAttractions(List.of(p1, p2));
        draft.setDailySchedules(List.of(day));
        return draft;
    }
}
