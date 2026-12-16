package com.example.travelassistant.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.concurrent.Executor;

/**
 * 外部 HTTP 客户端与异步线程池配置。
 * 区分大模型长超时客户端与高德快速失败客户端，避免外部接口卡顿拖垮服务线程。
 */
@Configuration
public class HttpClientConfig {

    @Bean("aiRestClient")
    public RestClient aiRestClient(RestClient.Builder builder, AiProperties aiProperties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(Math.max(1, aiProperties.getConnectTimeoutSeconds())));
        factory.setReadTimeout(Duration.ofSeconds(Math.max(5, aiProperties.getReadTimeoutSeconds())));
        return builder.clone().requestFactory(factory).build();
    }

    @Bean("amapRestClient")
    public RestClient amapRestClient(RestClient.Builder builder, AmapProperties amapProperties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(Math.max(1, amapProperties.getConnectTimeoutSeconds())));
        factory.setReadTimeout(Duration.ofSeconds(Math.max(2, amapProperties.getReadTimeoutSeconds())));
        return builder.clone().requestFactory(factory).build();
    }

    @Bean("poiExecutor")
    public ThreadPoolTaskExecutor poiExecutor(AmapProperties amapProperties) {
        int poolSize = Math.max(2, Math.min(16, amapProperties.getPoiConcurrency()));
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(poolSize);
        executor.setMaxPoolSize(poolSize);
        executor.setQueueCapacity(128);
        executor.setThreadNamePrefix("poi-hydrate-");
        executor.initialize();
        return executor;
    }

    @Bean("plannerStreamExecutor")
    public Executor plannerStreamExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(16);
        executor.setQueueCapacity(64);
        executor.setThreadNamePrefix("planner-sse-");
        executor.initialize();
        return executor;
    }
}
