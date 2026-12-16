package com.example.travelassistant.service.ai;

/**
 * 行程规划流式进度回调，用于向 SSE 推送当前阶段与工具调用轨迹。
 */
@FunctionalInterface
public interface PlannerProgressListener {

    PlannerProgressListener NOOP = (stage, message, tool) -> {
    };

    void onProgress(String stage, String message, String tool);
}
