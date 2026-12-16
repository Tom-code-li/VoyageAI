package com.example.travelassistant.service.ai;

import com.example.travelassistant.config.AiProperties;
import com.example.travelassistant.dto.AiGenerateRequest;
import com.example.travelassistant.dto.AiTravelPlanDTO;
import com.example.travelassistant.entity.Attraction;
import com.example.travelassistant.exception.BusinessException;
import com.example.travelassistant.service.amap.AmapClient;
import com.example.travelassistant.service.amap.PoiDetailInfo;
import com.example.travelassistant.service.amap.PoiMetadata;
import com.example.travelassistant.service.attraction.AttractionSyncService;
import com.example.travelassistant.service.planner.ItineraryDraftHelper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 大模型旅行规划 Agent 客户端。
 * 支持 OpenAI/DeepSeek 兼容接口、Function Calling 多轮工具编排、JSON Mode 自动适配与可观测降级。
 */
@Slf4j
@Component
public class AiTravelClient {

    private static final String SYSTEM_PROMPT = """
            你是一个资深 AI 旅游规划师 Agent。用户会用自然语言输入旅游需求，也可能基于现有草稿要求你局部修改。
            你可以调用工具核实真实景点 POI 与经纬度、查询本地热门景点、测算景点间距离（避免路线折返）以及查询目的地天气预报。
            在完成必要的信息检索后，你的最终回复必须严格输出纯 JSON，绝不要 Markdown 代码块、解释性文字或额外问候。
            你必须尽可能从用户输入里提取城市、天数与可选日期；如果用户没有提供日期，可以让 startDate 和 endDate 为空。
            你必须输出完整草稿，不要只输出差异。
            每一天的景点数量必须根据行程强度灵活安排，而不是固定数量：
            - 景点相距较近、单个建议游玩时长较短时，可安排 3 个或更多景点；
            - 景点相距较远或单个景点游玩时长较长时，每天安排 1 到 2 个更合理；
            - 请优先按地理位置就近聚类，保证每天路线顺路、不折返。
            输出景点 name 时，必须使用官方标准名称（如：峨眉山、故宫博物院），严禁附加省份前缀、游玩时长或括号备注。
            严格使用如下 JSON 结构：
            {
              "title": "行程标题",
              "destination": "提取出的城市名",
              "startDate": "YYYY-MM-DD 或 null",
              "endDate": "YYYY-MM-DD 或 null",
              "totalDays": 4,
              "dailySchedules": [
                {
                  "dayNumber": 1,
                  "attractions": [
                    {
                      "name": "景点标准名称",
                      "description": "约40到70字的简介，兼顾体验、天气或美食建议",
                      "suggestedHours": 2.5
                    }
                  ]
                }
              ]
            }
            如果用户是在现有草稿基础上修改，请保留未被修改的其余安排，并让每天的顺序自然合理。
            """;

    private static final String ROUTE_SUMMARY_PROMPT = """
            你是一位旅游路线解读助手。请根据提供的单日景点顺序、出行方式、通行距离时长和关键导航步骤，
            用自然中文生成一段 80 到 140 字的总结，说明这一天的路线节奏、交通特征和适合用户注意的点。
            严禁输出 Markdown、标题、编号或额外客套话，只返回一段纯文本总结。
            """;

    private static final String ATTRACTION_GUIDE_PROMPT = """
            你是一位资深旅行攻略编辑。请根据给定的景点基础信息输出一份结构化实用游玩攻略，严格输出纯 JSON，不要任何 Markdown 或多余文字。
            JSON 结构如下：
            {
              "highlights": ["必看亮点1（20-35字）", "必看亮点2", "必看亮点3"],
              "tips": ["避坑或实用建议1（如预约、最佳时段、动线）", "避坑或实用建议2"],
              "nearbyFood": ["周边美食或特色体验1", "周边美食或特色体验2"],
              "transportAdvice": "约30-60字的交通抵达建议"
            }
            """;

    private final RestClient aiRestClient;
    private final ObjectMapper objectMapper;
    private final AiProperties aiProperties;
    private final AmapClient amapClient;
    private final AttractionSyncService attractionSyncService;
    private final ItineraryDraftHelper draftHelper;

    public AiTravelClient(@Qualifier("aiRestClient") RestClient aiRestClient,
                          ObjectMapper objectMapper,
                          AiProperties aiProperties,
                          AmapClient amapClient,
                          AttractionSyncService attractionSyncService,
                          ItineraryDraftHelper draftHelper) {
        this.aiRestClient = aiRestClient;
        this.objectMapper = objectMapper;
        this.aiProperties = aiProperties;
        this.amapClient = amapClient;
        this.attractionSyncService = attractionSyncService;
        this.draftHelper = draftHelper;
    }

    public boolean isAiReady() {
        return aiProperties.isEnabled() && StringUtils.isNotBlank(aiProperties.getApiKey());
    }

    /**
     * 生成行程草稿（支持 Tool Calling 编排、JSON Mode 及全链路降级观测）。
     */
    public AiPlanResult generatePlan(AiGenerateRequest request, PlannerProgressListener progressListener) {
        PlannerProgressListener listener = progressListener == null ? PlannerProgressListener.NOOP : progressListener;
        List<String> toolTraces = new ArrayList<>();

        if (!aiProperties.isEnabled()) {
            String reason = "AI 功能未开启（AI_ENABLED=false）";
            log.info("跳过大模型调用，直接使用本地兜底规划: {}", reason);
            listener.onProgress("fallback", "未启用 AI，正在使用本地规则生成行程草稿...", null);
            return AiPlanResult.fallback(draftHelper.buildFallbackPlan(request), reason, toolTraces);
        }
        if (StringUtils.isBlank(aiProperties.getApiKey())) {
            String reason = "未配置 AI API Key";
            log.warn("AI 已启用但未配置 AI_API_KEY，自动降级为本地兜底规划");
            listener.onProgress("fallback", "未配置大模型 Key，正在使用本地规则生成行程草稿...", null);
            return AiPlanResult.fallback(draftHelper.buildFallbackPlan(request), reason, toolTraces);
        }

        try {
            String userPrompt = buildUserPrompt(request);
            AiTravelPlanDTO plan;
            if (aiProperties.isEnableTools()) {
                plan = runAgentWithTools(userPrompt, listener, toolTraces);
            } else {
                listener.onProgress("llm", "正在请求大模型生成行程规划...", null);
                plan = runSingleTurnJsonPlan(userPrompt);
            }
            return AiPlanResult.success(plan, toolTraces);
        } catch (Exception exception) {
            log.error("大模型生成行程失败，已自动降级为本地兜底规划: model={}, baseUrl={}, error={}",
                    aiProperties.getModel(), aiProperties.getBaseUrl(), exception.getMessage(), exception);
            String reason = "大模型调用失败（" + summarizeErrorMessage(exception) + "）";
            listener.onProgress("fallback", "大模型请求失败，已自动切换至本地兜底规划...", null);
            return AiPlanResult.fallback(draftHelper.buildFallbackPlan(request), reason, toolTraces);
        }
    }

    /**
     * 根据精简后的路线摘要生成自然语言单日路线总结（绝不传海量原始 polyline 坐标）。
     */
    public Optional<String> summarizeRoute(Map<String, Object> compactRoutePayload) {
        if (!isAiReady()) {
            return Optional.empty();
        }
        try {
            String contentPrompt = objectMapper.writeValueAsString(compactRoutePayload);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("model", aiProperties.getModel());
            payload.put("temperature", 0.4);
            payload.put("stream", false);
            payload.put("messages", List.of(
                    Map.of("role", "system", "content", ROUTE_SUMMARY_PROMPT),
                    Map.of("role", "user", "content", contentPrompt)));

            JsonNode response = postChatCompletions(payload);
            String text = extractMessageContent(response);
            return StringUtils.isBlank(text) ? Optional.empty() : Optional.of(text.trim());
        } catch (Exception exception) {
            log.warn("AI 生成单日路线摘要失败，将回退本地模板摘要: error={}", exception.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 为单个景点生成结构化游玩攻略卡片（看点、避坑建议、附近美食、交通建议）。
     */
    public Optional<JsonNode> generateAttractionGuide(String city,
                                                      String attractionName,
                                                      String description,
                                                      PoiDetailInfo poiDetail) {
        if (!isAiReady() || StringUtils.isBlank(attractionName)) {
            return Optional.empty();
        }
        try {
            Map<String, Object> context = new LinkedHashMap<>();
            context.put("city", StringUtils.defaultString(city));
            context.put("name", attractionName.trim());
            context.put("description", StringUtils.defaultString(description));
            if (poiDetail != null && poiDetail.hasData()) {
                context.put("address", StringUtils.defaultString(poiDetail.address()));
                context.put("openTime", StringUtils.defaultString(poiDetail.openTime()));
                context.put("cost", StringUtils.defaultString(poiDetail.cost()));
                context.put("tag", StringUtils.defaultString(poiDetail.tag()));
            }
            List<Map<String, Object>> messages = List.of(
                    Map.of("role", "system", "content", ATTRACTION_GUIDE_PROMPT),
                    Map.of("role", "user", "content", objectMapper.writeValueAsString(context)));
            String raw = callCompletionWithJsonModeFallback(messages);
            return Optional.of(objectMapper.readTree(extractJson(raw)));
        } catch (Exception exception) {
            log.warn("AI 生成景点结构化攻略失败，将使用本地规则整理: city={}, name={}, error={}",
                    city, attractionName, exception.getMessage());
            return Optional.empty();
        }
    }

    private AiTravelPlanDTO runAgentWithTools(String userPrompt,
                                              PlannerProgressListener listener,
                                              List<String> toolTraces) throws JsonProcessingException {
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", SYSTEM_PROMPT));
        messages.add(Map.of("role", "user", "content", userPrompt));

        List<Map<String, Object>> tools = buildToolDefinitions();
        int maxRounds = Math.max(1, Math.min(8, aiProperties.getMaxToolRounds()));

        for (int round = 1; round <= maxRounds; round++) {
            listener.onProgress("llm", round == 1 ? "AI Agent 正在分析需求并规划检索步骤..." : "AI Agent 正在整合工具结果生成行程...", null);

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("model", aiProperties.getModel());
            payload.put("temperature", 0.5);
            payload.put("stream", false);
            payload.put("messages", messages);
            payload.put("tools", tools);
            payload.put("tool_choice", "auto");

            JsonNode response;
            try {
                response = postChatCompletions(payload);
            } catch (RestClientResponseException ex) {
                if (round == 1 && ex.getStatusCode().is4xxClientError()) {
                    log.warn("当前模型接口不兼容 Function Calling（HTTP {}），自动回退为单轮 JSON 规划: {}",
                            ex.getStatusCode().value(), ex.getResponseBodyAsString());
                    listener.onProgress("llm", "当前模型暂不支持工具编排，已自动切换为标准 JSON 生成...", null);
                    return runSingleTurnJsonPlan(userPrompt);
                }
                throw ex;
            }

            JsonNode assistantMessage = extractFirstMessageNode(response);
            JsonNode toolCalls = assistantMessage.path("tool_calls");
            if (toolCalls.isArray() && !toolCalls.isEmpty()) {
                // 把本轮 assistant（含 tool_calls）放回对话上下文
                Map<String, Object> assistantMsgMap = new LinkedHashMap<>();
                assistantMsgMap.put("role", "assistant");
                String assistantText = assistantMessage.path("content").asText("");
                assistantMsgMap.put("content", StringUtils.isBlank(assistantText) ? null : assistantText);
                assistantMsgMap.put("tool_calls", objectMapper.convertValue(toolCalls, List.class));
                messages.add(assistantMsgMap);

                for (JsonNode toolCall : toolCalls) {
                    String toolCallId = toolCall.path("id").asText("call_" + round);
                    String functionName = toolCall.path("function").path("name").asText("");
                    String argumentsJson = toolCall.path("function").path("arguments").asText("{}");

                    String toolResultJson = executeTool(functionName, argumentsJson, listener, toolTraces);
                    Map<String, Object> toolMessage = new LinkedHashMap<>();
                    toolMessage.put("role", "tool");
                    toolMessage.put("tool_call_id", toolCallId);
                    toolMessage.put("content", toolResultJson);
                    messages.add(toolMessage);
                }
                continue;
            }

            String content = assistantMessage.path("content").asText("");
            if (StringUtils.isNotBlank(content)) {
                return parsePlanFromContent(content);
            }
            throw new BusinessException("AI Agent 未返回有效内容");
        }

        // 达到最大工具轮次后，强制关闭工具调用并要求以 JSON Mode 收敛输出最终行程
        listener.onProgress("llm", "检索完成，正在生成最终结构化行程草稿...", null);
        messages.add(Map.of("role", "user", "content", "请停止调用工具，直接根据上面获取的所有信息输出最终完整的纯 JSON 行程草稿。"));
        String finalContent = callCompletionWithJsonModeFallback(messages);
        return parsePlanFromContent(finalContent);
    }

    private AiTravelPlanDTO runSingleTurnJsonPlan(String userPrompt) throws JsonProcessingException {
        List<Map<String, Object>> messages = List.of(
                Map.of("role", "system", "content", SYSTEM_PROMPT),
                Map.of("role", "user", "content", userPrompt));
        String content = callCompletionWithJsonModeFallback(messages);
        return parsePlanFromContent(content);
    }

    private String callCompletionWithJsonModeFallback(List<Map<String, Object>> messages) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", aiProperties.getModel());
        payload.put("temperature", 0.5);
        payload.put("stream", false);
        payload.put("messages", messages);
        if (aiProperties.isEnableJsonMode()) {
            payload.put("response_format", Map.of("type", "json_object"));
        }

        JsonNode response;
        try {
            response = postChatCompletions(payload);
        } catch (RestClientResponseException ex) {
            if (aiProperties.isEnableJsonMode() && ex.getStatusCode().is4xxClientError()) {
                log.warn("模型接口不支持 response_format json_object（HTTP {}），自动回退为普通模式",
                        ex.getStatusCode().value());
                payload.remove("response_format");
                response = postChatCompletions(payload);
            } else {
                throw ex;
            }
        }
        String content = extractMessageContent(response);
        if (StringUtils.isBlank(content)) {
            throw new BusinessException("AI 未返回有效内容");
        }
        return content;
    }

    private JsonNode postChatCompletions(Map<String, Object> payload) {
        String url = aiProperties.getBaseUrl().replaceAll("/+$", "") + "/chat/completions";
        return aiRestClient.post()
                .uri(url)
                .contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + aiProperties.getApiKey())
                .body(payload)
                .retrieve()
                .body(JsonNode.class);
    }

    private String executeTool(String functionName,
                               String argumentsJson,
                               PlannerProgressListener listener,
                               List<String> toolTraces) {
        try {
            JsonNode args = StringUtils.isBlank(argumentsJson)
                    ? objectMapper.createObjectNode()
                    : objectMapper.readTree(argumentsJson);

            return switch (functionName) {
                case "search_local_attractions" -> {
                    String city = args.path("city").asText("");
                    int limit = args.path("limit").asInt(8);
                    String trace = "检索本地热门图鉴：" + city;
                    toolTraces.add(trace);
                    listener.onProgress("tool", "正在" + trace + "...", functionName);

                    List<Attraction> list = attractionSyncService.listTopByCity(city, limit);
                    List<Map<String, Object>> simplified = list.stream().map(item -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("name", item.getName());
                        m.put("city", item.getCity());
                        m.put("suggestedHours", item.getPlayTime());
                        m.put("longitude", item.getLongitude());
                        m.put("latitude", item.getLatitude());
                        m.put("referenceCount", item.getReferenceCount());
                        m.put("description", item.getDescription());
                        return m;
                    }).toList();
                    yield objectMapper.writeValueAsString(Map.of("city", city, "count", simplified.size(), "attractions", simplified));
                }
                case "search_poi" -> {
                    String city = args.path("city").asText("");
                    String keyword = args.path("keyword").asText("");
                    int limit = args.path("limit").asInt(5);
                    String trace = "查询高德 POI：" + city + " · " + keyword;
                    toolTraces.add(trace);
                    listener.onProgress("tool", "正在" + trace + "...", functionName);

                    if (!amapClient.isConfigured()) {
                        yield objectMapper.writeValueAsString(Map.of(
                                "available", false,
                                "message", "未配置高德 Web Service Key，请结合你的旅游常识与本地景点数据规划"));
                    }
                    List<PoiMetadata> pois = amapClient.searchPois(city, keyword, limit);
                    yield objectMapper.writeValueAsString(Map.of("available", true, "count", pois.size(), "pois", pois));
                }
                case "calculate_distance" -> {
                    String origins = args.path("origins").asText("");
                    String destination = args.path("destination").asText("");
                    String trace = "测算景点间距离与通行耗时";
                    toolTraces.add(trace);
                    listener.onProgress("tool", "正在" + trace + "以优化路线顺路度...", functionName);

                    List<Map<String, Object>> distances = amapClient.calculateDistances(origins, destination);
                    yield objectMapper.writeValueAsString(Map.of("count", distances.size(), "results", distances));
                }
                case "get_weather" -> {
                    String city = args.path("city").asText("");
                    String trace = "查询目的地天气预报：" + city;
                    toolTraces.add(trace);
                    listener.onProgress("tool", "正在" + trace + "...", functionName);

                    Map<String, Object> weather = amapClient.queryWeatherForecast(city);
                    yield objectMapper.writeValueAsString(weather);
                }
                default -> {
                    log.warn("AI 请求了未注册的工具: {}", functionName);
                    yield "{\"error\":\"未知工具：" + functionName + "\"}";
                }
            };
        } catch (Exception exception) {
            log.warn("执行 AI 工具异常: tool={}, args={}, error={}", functionName, argumentsJson, exception.getMessage());
            return "{\"error\":\"工具执行失败：" + exception.getMessage() + "\"}";
        }
    }

    private List<Map<String, Object>> buildToolDefinitions() {
        return List.of(
                buildFunctionTool(
                        "search_local_attractions",
                        "查询系统本地知识库中某城市已沉淀的热门景点及其坐标和游玩时长，优先参考这些高热度景点。",
                        Map.of(
                                "city", Map.of("type", "string", "description", "城市名，例如：北京、成都"),
                                "limit", Map.of("type", "integer", "description", "返回条数上限，建议 5 到 12")
                        ),
                        List.of("city")),
                buildFunctionTool(
                        "search_poi",
                        "调用高德 POI 搜索真实存在的景点或美食街区，获取官方标准名称、经纬度和地址，防止编造不存在的地点。",
                        Map.of(
                                "city", Map.of("type", "string", "description", "目标城市，例如：北京"),
                                "keyword", Map.of("type", "string", "description", "搜索关键词，例如：故宫、热门景区、烤鸭"),
                                "limit", Map.of("type", "integer", "description", "返回结果数，1 到 8")
                        ),
                        List.of("city", "keyword")),
                buildFunctionTool(
                        "calculate_distance",
                        "批量测算多个起点坐标到目标终点坐标之间的驾车距离（米）和耗时（秒），用于对景点做地理聚类、避免单日路线来回折返。",
                        Map.of(
                                "origins", Map.of("type", "string", "description", "起点坐标列表，用竖线分隔，例如：116.397477,39.908692|116.417312,39.887977"),
                                "destination", Map.of("type", "string", "description", "终点坐标，格式：经度,纬度")
                        ),
                        List.of("origins", "destination")),
                buildFunctionTool(
                        "get_weather",
                        "查询目标城市未来几天天气预报（白天/夜间天气、温度、风向），便于合理安排室内外景点并给出贴心提示。",
                        Map.of(
                                "city", Map.of("type", "string", "description", "城市名称，例如：杭州")
                        ),
                        List.of("city"))
        );
    }

    private Map<String, Object> buildFunctionTool(String name,
                                                  String description,
                                                  Map<String, Object> properties,
                                                  List<String> required) {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", required);

        Map<String, Object> function = new LinkedHashMap<>();
        function.put("name", name);
        function.put("description", description);
        function.put("parameters", parameters);

        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("type", "function");
        tool.put("function", function);
        return tool;
    }

    private String buildUserPrompt(AiGenerateRequest request) throws JsonProcessingException {
        StringBuilder prompt = new StringBuilder();
        if (StringUtils.isNotBlank(request.getMessage())) {
            prompt.append("用户最新需求：").append(request.getMessage().trim()).append("\n");
        }
        if (StringUtils.isNotBlank(request.getDestination())) {
            prompt.append("已知目的地：").append(request.getDestination().trim()).append("\n");
        }
        if (request.getStartDate() != null) {
            prompt.append("已知开始日期：").append(request.getStartDate()).append("\n");
        }
        if (request.getEndDate() != null) {
            prompt.append("已知结束日期：").append(request.getEndDate()).append("\n");
        }
        if (StringUtils.isNotBlank(request.getPreference())) {
            prompt.append("偏好：").append(request.getPreference().trim()).append("\n");
        }
        if (request.getMustVisit() != null && !request.getMustVisit().isEmpty()) {
            prompt.append("必去景点：").append(String.join("、", request.getMustVisit())).append("\n");
        }
        if (request.getConversationHistory() != null && !request.getConversationHistory().isEmpty()) {
            List<String> recentHistory = request.getConversationHistory().size() > 8
                    ? request.getConversationHistory().subList(request.getConversationHistory().size() - 8, request.getConversationHistory().size())
                    : request.getConversationHistory();
            prompt.append("最近对话上下文：").append(recentHistory).append("\n");
        }
        if (request.getCurrentDraft() != null) {
            prompt.append("当前草稿JSON：")
                    .append(objectMapper.writeValueAsString(request.getCurrentDraft()))
                    .append("\n");
        }
        prompt.append("请按要求输出最终完整 JSON。");
        return prompt.toString();
    }

    private JsonNode extractFirstMessageNode(JsonNode response) {
        return Optional.ofNullable(response)
                .map(node -> node.path("choices"))
                .filter(JsonNode::isArray)
                .filter(array -> !array.isEmpty())
                .map(array -> array.get(0))
                .map(choice -> choice.path("message"))
                .orElseThrow(() -> new BusinessException("AI 返回格式异常，缺少 choices.message"));
    }

    private String extractMessageContent(JsonNode response) {
        return Optional.ofNullable(response)
                .map(node -> node.path("choices"))
                .filter(JsonNode::isArray)
                .filter(array -> !array.isEmpty())
                .map(array -> array.get(0))
                .map(choice -> choice.path("message"))
                .map(message -> message.path("content"))
                .map(JsonNode::asText)
                .orElse(null);
    }

    AiTravelPlanDTO parsePlanFromContent(String content) throws JsonProcessingException {
        return objectMapper.readValue(extractJson(content), AiTravelPlanDTO.class);
    }

    String extractJson(String content) {
        if (StringUtils.isBlank(content)) {
            throw new BusinessException("AI 返回内容为空");
        }
        int start = content.indexOf('{');
        int end = content.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return content.substring(start, end + 1);
        }
        throw new BusinessException("AI 返回内容不是合法 JSON");
    }

    private String summarizeErrorMessage(Exception exception) {
        if (exception instanceof RestClientResponseException responseException) {
            return "HTTP " + responseException.getStatusCode().value();
        }
        return StringUtils.abbreviate(StringUtils.defaultIfBlank(exception.getMessage(), exception.getClass().getSimpleName()), 80);
    }
}
