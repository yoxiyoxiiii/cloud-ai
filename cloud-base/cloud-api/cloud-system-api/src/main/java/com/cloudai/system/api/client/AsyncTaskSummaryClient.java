package com.cloudai.system.api.client;

import com.cloudai.common.core.domain.R;
import com.cloudai.system.api.domain.AsyncTaskSummaryVo;
import com.cloudai.system.api.fallback.AsyncTaskSummaryClientFallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * cloud-system 异步任务摘要客户端（契约 2026-12-03-async-task-component-api §6：复用宿主外部用户面
 * GET /async-task/summary，非 /inner 面——消费方为聚合服务 cloud-aggregate，调用时由其用户头转发拦截器
 * 携带网关注入的 X-User-* 五头；端点 perms task:asyncTask:list，下游 @PreAuthorize 照常生效）。
 * contextId 与既有 inner 发送面 NotifyClient / 摘要面 NotifyUserClient 区分（同指 cloud-system 但路径与信任模型不同）。
 */
@FeignClient(name = "cloud-system", contextId = "asyncTaskSummaryClient", path = "/async-task",
        fallbackFactory = AsyncTaskSummaryClientFallbackFactory.class)
public interface AsyncTaskSummaryClient {

    /** 服务摘要（五状态行数 + 提供方服务名；无入参） */
    @GetMapping("/summary")
    R<AsyncTaskSummaryVo> summary();
}
