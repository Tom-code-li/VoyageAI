package com.example.travelassistant.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "app.amap")
public class AmapProperties {

    /** 高德 Web Service Key，用于 POI 搜索、天气、测距和路线规划。 */
    private String webServiceKey;
    /** 连接高德 API 超时（秒）。 */
    private int connectTimeoutSeconds = 5;
    /** 读取高德 API 响应超时（秒）。 */
    private int readTimeoutSeconds = 8;
    /** 并发补全 POI 时的最大并发数。 */
    private int poiConcurrency = 4;
    /** POI 搜索缓存过期时间（分钟）。 */
    private int poiCacheTtlMinutes = 180;
    /** 驾车路线缓存过期时间（分钟）。 */
    private int routeCacheTtlMinutes = 30;
    /** 天气查询缓存过期时间（分钟）。 */
    private int weatherCacheTtlMinutes = 60;
}
