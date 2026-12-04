package com.cloudai.aggregate.config;

import com.cloudai.common.core.domain.R;
import com.cloudai.system.api.client.AsyncTaskSummaryClient;
import com.cloudai.system.api.domain.AsyncTaskSummaryVo;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 异步任务摘要客户端注册表：Nacos 服务名 → 该服务的摘要调用（每提供方一个 Feign 客户端，落提供方 api 模块）。
 * 供聚合总览按静态配置里的服务名取客户端；配置里有服务名但此处无条目 → 该段 7002（配置错误可见）。
 * 新增提供方 = 在此登记一行 + 聚合静态表加一行。
 */
@Component
public class AsyncTaskSummaryClientRegistry {

    /** cloud-system 服务名（须与其 FeignClient 的 name 一致） */
    static final String CLOUD_SYSTEM = "cloud-system";

    private final Map<String, Supplier<R<AsyncTaskSummaryVo>>> clients;

    public AsyncTaskSummaryClientRegistry(AsyncTaskSummaryClient cloudSystemClient) {
        this.clients = Map.of(CLOUD_SYSTEM, cloudSystemClient::summary);
    }

    /** 按服务名取摘要调用；未登记返回空 */
    public Optional<Supplier<R<AsyncTaskSummaryVo>>> find(String service) {
        return Optional.ofNullable(clients.get(service));
    }
}
