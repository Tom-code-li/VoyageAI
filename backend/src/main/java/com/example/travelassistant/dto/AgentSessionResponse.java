package com.example.travelassistant.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
public class AgentSessionResponse {

    /** 本次 AI 会话对应的行程主键。 */
    private Long itineraryId;

    /** 当前最新草稿。前端会直接据此渲染卡片和地图。 */
    private AiTravelPlanDTO currentDraft;

    /** 到当前为止的对话记录，用于前端聊天区回显。 */
    private List<ChatMessageDTO> messages = new ArrayList<>();

    /** 本次规划是否降级为了本地兜底模式。 */
    private boolean aiFallback;

    /** 当 aiFallback 为 true 时，说明触发兜底的原因，便于排查与前端提示。 */
    private String fallbackReason;

    /** AI Agent 本轮规划调用的工具轨迹摘要。 */
    private List<String> toolTraces = new ArrayList<>();
}
