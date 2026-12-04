package com.cloudai.common.asynctask.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 异步任务组件配置（契约 2026-12-03-async-task-component-api §13，前缀 cloud.common.async-task）。
 * 开关 enabled 不在本类：它门控整份自动装配（@ConditionalOnProperty），未开启时本类都不会绑定。
 * 仓库默认值即契约默认值；调参可放宿主 Nacos per-service yaml 或 cloud-common.yaml。
 */
@Data
@ConfigurationProperties(prefix = "cloud.common.async-task")
public class AsyncTaskProperties {

    /** 执行器身份覆盖值；空 = hostname:server.port（容器化每次部署换主机名时可钉稳定值） */
    private String executorId;

    /** 认领轮询间隔毫秒（每轮顺带本机看门狗） */
    private long pollIntervalMs = 1000L;

    /** 清扫间隔毫秒（僵尸判死 + 保留期清理）；0 = 关闭自管清扫 */
    private long sweepIntervalMs = 60000L;

    /** 僵尸判死宽限秒数：任意节点的执行中行超过「超时秒数 + 宽限」仍执行中即判死 */
    private int zombieGraceSeconds = 300;

    /** 终态行保留天数，到期物理清理 */
    private int retentionDays = 30;

    /** 进度写节流毫秒（handler 上报进度在该窗口内只落库一次；100% 恒写） */
    private long progressThrottleMs = 500L;

    /** 停机时等待在途 handler 跑完的秒数上限，超时交接回队并中断 */
    private int shutdownWaitSeconds = 30;

    private final Executor executor = new Executor();

    /** 执行池参数（core = max = concurrency） */
    @Data
    public static class Executor {

        /** 执行池并发数 */
        private int concurrency = 8;
    }
}
