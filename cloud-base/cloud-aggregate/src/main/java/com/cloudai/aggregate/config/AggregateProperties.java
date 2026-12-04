package com.cloudai.aggregate.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 聚合服务编排配置。架构口径非密钥仓库化，Nacos 可覆盖（列表类属性按 Spring Boot 口径整体替换不合并）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "cloud.aggregate")
public class AggregateProperties {

    /** 段并行线程池线程数（core=max）：3 段 × 并发请求余量，默认 8 */
    private int poolSize = 8;

    /** 异步任务总览配置 */
    private AsyncTask asyncTask = new AsyncTask();

    /** 异步任务总览：参与汇总的下游服务静态表 */
    @Data
    public static class AsyncTask {

        /** 下游服务列表（顺序即总览 services 段的输出顺序）；默认值在 application.yml，为空则总览无段 */
        private List<ServiceItem> services = new ArrayList<>();
    }

    /** 总览里的一个下游服务 */
    @Data
    public static class ServiceItem {

        /** Nacos 服务名（同时是摘要客户端注册表的查找键） */
        private String service;

        /** 该服务的网关前缀（前端据此拼明细接口） */
        private String gatewayPath;
    }
}
