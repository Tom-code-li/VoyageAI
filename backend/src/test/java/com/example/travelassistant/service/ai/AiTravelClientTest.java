package com.example.travelassistant.service.ai;

import com.example.travelassistant.config.AiProperties;
import com.example.travelassistant.dto.AiGenerateRequest;
import com.example.travelassistant.dto.AiTravelPlanDTO;
import com.example.travelassistant.entity.Attraction;
import com.example.travelassistant.service.amap.AmapClient;
import com.example.travelassistant.service.attraction.AttractionSyncService;
import com.example.travelassistant.service.planner.ItineraryDraftHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@ExtendWith(MockitoExtension.class)
class AiTravelClientTest {

    @Mock
    private AmapClient amapClient;

    @Mock
    private AttractionSyncService attractionSyncService;

    @Mock
    private ItineraryDraftHelper draftHelper;

    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
    }

    @Test
    void shouldFallbackWithExplicitReasonWhenAiDisabled() {
        AiProperties properties = new AiProperties();
        properties.setEnabled(false);

        AiTravelPlanDTO fallbackDraft = new AiTravelPlanDTO();
        fallbackDraft.setDestination("北京");
        when(draftHelper.buildFallbackPlan(any())).thenReturn(fallbackDraft);

        AiTravelClient client = new AiTravelClient(
                RestClient.builder().build(), objectMapper, properties, amapClient, attractionSyncService, draftHelper);

        AiGenerateRequest request = new AiGenerateRequest();
        request.setMessage("去北京玩3天");
        AiPlanResult result = client.generatePlan(request, PlannerProgressListener.NOOP);

        assertTrue(result.aiFallback());
        assertTrue(result.fallbackReason().contains("AI_ENABLED=false"));
        assertEquals("北京", result.plan().getDestination());
    }

    @Test
    void shouldExecuteToolCallingLoopAndReturnFinalJsonPlan() {
        AiProperties properties = new AiProperties();
        properties.setEnabled(true);
        properties.setApiKey("test-key");
        properties.setBaseUrl("https://mock-llm.local");
        properties.setEnableTools(true);
        properties.setMaxToolRounds(3);

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AiTravelClient client = new AiTravelClient(
                builder.build(), objectMapper, properties, amapClient, attractionSyncService, draftHelper);

        Attraction localSpot = new Attraction();
        localSpot.setName("西湖");
        localSpot.setCity("杭州");
        localSpot.setPlayTime(new BigDecimal("4.0"));
        when(attractionSyncService.listTopByCity(eq("杭州"), anyInt())).thenReturn(List.of(localSpot));
        when(amapClient.queryWeatherForecast("杭州")).thenReturn(Map.of("available", true, "city", "杭州"));

        String toolCallResponse = """
                {
                  "choices": [
                    {
                      "message": {
                        "role": "assistant",
                        "content": null,
                        "tool_calls": [
                          {
                            "id": "call_1",
                            "type": "function",
                            "function": {
                              "name": "search_local_attractions",
                              "arguments": "{\\"city\\":\\"杭州\\",\\"limit\\":5}"
                            }
                          },
                          {
                            "id": "call_2",
                            "type": "function",
                            "function": {
                              "name": "get_weather",
                              "arguments": "{\\"city\\":\\"杭州\\"}"
                            }
                          }
                        ]
                      }
                    }
                  ]
                }
                """;

        String finalPlanResponse = """
                {
                  "choices": [
                    {
                      "message": {
                        "role": "assistant",
                        "content": "{\\"title\\":\\"杭州2日轻游\\",\\"destination\\":\\"杭州\\",\\"totalDays\\":2,\\"dailySchedules\\":[{\\"dayNumber\\":1,\\"attractions\\":[{\\"name\\":\\"西湖\\",\\"description\\":\\"环湖漫步\\",\\"suggestedHours\\":4.0}]}]}"
                      }
                    }
                  ]
                }
                """;

        server.expect(requestTo("https://mock-llm.local/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(toolCallResponse, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://mock-llm.local/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(finalPlanResponse, MediaType.APPLICATION_JSON));

        AiGenerateRequest request = new AiGenerateRequest();
        request.setMessage("去杭州玩2天");
        List<String> progressMessages = new ArrayList<>();
        AiPlanResult result = client.generatePlan(request, (stage, msg, tool) -> progressMessages.add(stage + ":" + msg));

        server.verify();
        assertFalse(result.aiFallback());
        assertEquals("杭州2日轻游", result.plan().getTitle());
        assertEquals(2, result.toolTraces().size());
        assertTrue(progressMessages.stream().anyMatch(m -> m.startsWith("tool:")));
    }

    @Test
    void shouldGracefullyDowngradeWhenProviderRejectsToolsWith4xx() {
        AiProperties properties = new AiProperties();
        properties.setEnabled(true);
        properties.setApiKey("test-key");
        properties.setBaseUrl("https://mock-llm.local");
        properties.setEnableTools(true);
        properties.setEnableJsonMode(true);

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AiTravelClient client = new AiTravelClient(
                builder.build(), objectMapper, properties, amapClient, attractionSyncService, draftHelper);

        String finalPlanResponse = """
                {
                  "choices": [
                    {
                      "message": {
                        "role": "assistant",
                        "content": "{\\"title\\":\\"成都1日游\\",\\"destination\\":\\"成都\\",\\"totalDays\\":1,\\"dailySchedules\\":[{\\"dayNumber\\":1,\\"attractions\\":[{\\"name\\":\\"武侯祠\\",\\"description\\":\\"三国文化\\",\\"suggestedHours\\":2.5}]}]}"
                      }
                    }
                  ]
                }
                """;

        // 第一次带 tools 返回 400 -> 自动回退单轮 JSON Mode 成功
        server.expect(requestTo("https://mock-llm.local/chat/completions"))
                .andRespond(withBadRequest().body("{\"error\":\"tools not supported\"}"));
        server.expect(requestTo("https://mock-llm.local/chat/completions"))
                .andRespond(withSuccess(finalPlanResponse, MediaType.APPLICATION_JSON));

        AiGenerateRequest request = new AiGenerateRequest();
        request.setMessage("去成都玩1天");
        AiPlanResult result = client.generatePlan(request, PlannerProgressListener.NOOP);

        server.verify();
        assertFalse(result.aiFallback());
        assertEquals("成都1日游", result.plan().getTitle());
    }
}
