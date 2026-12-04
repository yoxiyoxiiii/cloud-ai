package com.cloudai.system.api.fallback;

import com.cloudai.common.core.domain.R;
import com.cloudai.system.api.client.AsyncTaskSummaryClient;
import com.cloudai.system.api.domain.AsyncTaskSummaryVo;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 异步任务摘要客户端降级单测（契约 2026-12-03-async-task-component-api §6/§8）：summary 降级为中性失败
 * R.fail(1002, "cloud-system 服务不可用") 且 data=null——聚合服务按 §8 转译为段状态 7002（msg 取本降级文案），
 * 不计入 total。
 */
class AsyncTaskSummaryClientFallbackFactoryTest {

    private final AsyncTaskSummaryClientFallbackFactory factory = new AsyncTaskSummaryClientFallbackFactory();

    @Test
    void summary_degradesToNeutralFail() {
        AsyncTaskSummaryClient client = factory.create(new RuntimeException("connection refused"));

        R<AsyncTaskSummaryVo> resp = client.summary();

        assertThat(resp.getCode()).isEqualTo(1002);
        assertThat(resp.getMsg()).isEqualTo("cloud-system 服务不可用");
        assertThat(resp.getData()).isNull();
    }
}
