package com.aivle.project.finance.internal.company.service;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration(proxyBeanMethods = false)
public class ReportExecutorConfig {
    @Bean
    public ThreadPoolTaskExecutor reportExecutor() {
        var pool = new ThreadPoolTaskExecutor();
        pool.setThreadNamePrefix("ai-report-");
        pool.setCorePoolSize(2);
        pool.setMaxPoolSize(2);
        // 80초 작업을 메모리에 계속 쌓거나 요청 스레드가 대신 실행하지 않는다.
        pool.setQueueCapacity(0);
        return pool;
    }
}
