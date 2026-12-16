package com.example.travelassistant.controller;

import com.example.travelassistant.common.Result;
import com.example.travelassistant.dto.AgentSessionResponse;
import com.example.travelassistant.dto.AiGenerateRequest;
import com.example.travelassistant.dto.ChatMessageDTO;
import com.example.travelassistant.dto.DayRoutePlanResponse;
import com.example.travelassistant.dto.ItineraryDetailResponse;
import com.example.travelassistant.dto.ItineraryListItemVO;
import com.example.travelassistant.dto.ItinerarySaveResponse;
import com.example.travelassistant.dto.RoutePlanRequest;
import com.example.travelassistant.dto.SaveItineraryRequest;
import com.example.travelassistant.exception.BusinessException;
import com.example.travelassistant.service.ItineraryService;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * 行程相关控制器。
 * 提供同步与 SSE 流式 AI 规划、单日路线计算、行程保存及查询删除接口。
 */
@Slf4j
@RestController
@RequestMapping("/api/itinerary")
public class ItineraryController {

    private static final long SSE_TIMEOUT_MILLIS = 180_000L;

    private final ItineraryService itineraryService;
    private final Executor plannerStreamExecutor;

    public ItineraryController(ItineraryService itineraryService,
                               @Qualifier("plannerStreamExecutor") Executor plannerStreamExecutor) {
        this.itineraryService = itineraryService;
        this.plannerStreamExecutor = plannerStreamExecutor;
    }

    @PostMapping("/ai/generate")
    public Result<AgentSessionResponse> generate(@Valid @RequestBody AiGenerateRequest request) {
        return Result.success(itineraryService.generateDraft(request));
    }

    /**
     * SSE 流式生成行程草稿：实时推送需求解析、AI 工具调用、并发 POI 补全进度，最终返回完整会话结果。
     */
    @PostMapping(value = "/ai/generate/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter generateStream(@Valid @RequestBody AiGenerateRequest request) {
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MILLIS);
        plannerStreamExecutor.execute(() -> {
            try {
                AgentSessionResponse session = itineraryService.generateDraft(request, (stage, message, tool) -> {
                    Map<String, Object> progress = new LinkedHashMap<>();
                    progress.put("stage", stage);
                    progress.put("message", message);
                    if (tool != null) {
                        progress.put("tool", tool);
                    }
                    sendEventQuietly(emitter, "progress", progress);
                });
                sendEventQuietly(emitter, "result", session);
                emitter.complete();
            } catch (BusinessException exception) {
                log.warn("SSE 行程规划业务异常: {}", exception.getMessage());
                sendEventQuietly(emitter, "error", Map.of("code", 400, "message", exception.getMessage()));
                emitter.complete();
            } catch (Exception exception) {
                log.error("SSE 行程规划内部异常: {}", exception.getMessage(), exception);
                sendEventQuietly(emitter, "error", Map.of("code", 500, "message", "生成行程失败，请稍后重试"));
                emitter.complete();
            }
        });
        return emitter;
    }

    @PostMapping("/route/day")
    public Result<DayRoutePlanResponse> planDayRoute(@Valid @RequestBody RoutePlanRequest request) {
        return Result.success(itineraryService.planDayRoute(request));
    }

    @PostMapping("/save")
    public Result<ItinerarySaveResponse> save(@Valid @RequestBody SaveItineraryRequest request) {
        return Result.success(itineraryService.saveItinerary(request));
    }

    @GetMapping("/{id}")
    public Result<ItineraryDetailResponse> detail(@PathVariable Long id) {
        return Result.success(itineraryService.getItineraryDetail(id));
    }

    @GetMapping("/{id}/messages")
    public Result<List<ChatMessageDTO>> messages(@PathVariable Long id) {
        return Result.success(itineraryService.listItineraryMessages(id));
    }

    @GetMapping("/user/{userId}")
    public Result<List<ItineraryListItemVO>> userList(@PathVariable Long userId) {
        return Result.success(itineraryService.listUserItineraries(userId));
    }

    @DeleteMapping("/detail/{detailId}")
    public Result<Void> deleteDetail(@PathVariable Long detailId) {
        itineraryService.deleteDetail(detailId);
        return Result.success("删除成功", null);
    }

    @DeleteMapping("/{id}")
    public Result<Void> deleteItinerary(@PathVariable Long id) {
        itineraryService.deleteItinerary(id);
        return Result.success("删除成功", null);
    }

    private void sendEventQuietly(SseEmitter emitter, String eventName, Object data) {
        try {
            emitter.send(SseEmitter.event().name(eventName).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException exception) {
            log.debug("SSE 客户端连接已关闭，忽略推送事件 {}: {}", eventName, exception.getMessage());
        }
    }
}
