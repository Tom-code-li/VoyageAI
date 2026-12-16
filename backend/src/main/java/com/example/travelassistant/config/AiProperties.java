package com.example.travelassistant.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "app.ai")
public class AiProperties {

    /** 是否启用大模型能力。关闭时系统自动走本地兜底逻辑。 */
    private boolean enabled = false;
    /** 大模型服务地址，当前默认兼容 DeepSeek/OpenAI 风格接口。 */
    private String baseUrl = "https://api.deepseek.com";
    /** 大模型密钥。 */
    private String apiKey;
    /** 所使用的模型名称。 */
    private String model = "deepseek-chat";
    /** 连接大模型超时（秒）。 */
    private int connectTimeoutSeconds = 10;
    /** 读取大模型响应超时（秒）。 */
    private int readTimeoutSeconds = 90;
    /** 是否启用 Function Calling 工具编排。 */
    private boolean enableTools = true;
    /** 单次规划允许的最大工具调用轮次。 */
    private int maxToolRounds = 4;
    /** 是否启用 response_format json_object 输出约束。 */
    private boolean enableJsonMode = true;
    /** 是否启用单用户 AI 调用限流。 */
    private boolean rateLimitEnabled = true;
    /** 限流时间窗口内允许的单用户最大请求数。 */
    private int rateLimitMaxRequests = 10;
    /** 限流滑动窗口长度（秒）。 */
    private int rateLimitWindowSeconds = 60;
}
