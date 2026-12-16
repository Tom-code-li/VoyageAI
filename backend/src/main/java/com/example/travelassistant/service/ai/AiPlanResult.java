package com.example.travelassistant.service.ai;

import com.example.travelassistant.dto.AiTravelPlanDTO;

import java.util.Collections;
import java.util.List;

/**
 * AI 规划调用结果封装，包含草稿、是否降级、降级原因及工具调用记录。
 */
public record AiPlanResult(
        AiTravelPlanDTO plan,
        boolean aiFallback,
        String fallbackReason,
        List<String> toolTraces
) {
    public static AiPlanResult success(AiTravelPlanDTO plan, List<String> toolTraces) {
        return new AiPlanResult(plan, false, null, toolTraces == null ? Collections.emptyList() : List.copyOf(toolTraces));
    }

    public static AiPlanResult fallback(AiTravelPlanDTO plan, String reason, List<String> toolTraces) {
        return new AiPlanResult(plan, true, reason, toolTraces == null ? Collections.emptyList() : List.copyOf(toolTraces));
    }
}
