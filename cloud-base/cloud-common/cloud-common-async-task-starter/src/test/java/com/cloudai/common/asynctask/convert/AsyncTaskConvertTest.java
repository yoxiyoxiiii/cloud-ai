package com.cloudai.common.asynctask.convert;

import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.domain.AsyncTaskDetailVo;
import com.cloudai.common.asynctask.domain.AsyncTaskSummaryVo;
import com.cloudai.common.asynctask.domain.AsyncTaskVo;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 实体→VO 转换单测：字段逐一映射（taskId 主键命名、执行明细仅 Detail 层、摘要缺状态计 0 且 total 为五者之和）。
 */
class AsyncTaskConvertTest {

    private AsyncTask fullTask() {
        AsyncTask task = new AsyncTask();
        task.setId(11L);
        task.setTaskType("demo-batch");
        task.setBizKey("order-11");
        task.setStatus(2);
        task.setProgress(100);
        task.setPhase("完成");
        task.setParams("{\"total\": 100}");
        task.setResult("{\"processed\": 100}");
        task.setErrorMsg(null);
        task.setCancelRequested(0);
        task.setRetryCount(1);
        task.setMaxRetries(3);
        task.setTimeoutSeconds(600);
        task.setExecutorId("host:9202");
        task.setSubmitBy("admin");
        task.setSubmitSource("cloud-system");
        task.setStartTime(LocalDateTime.of(2026, 11, 10, 10, 0));
        task.setFinishTime(LocalDateTime.of(2026, 11, 10, 10, 0, 30));
        task.setCreateTime(LocalDateTime.of(2026, 11, 10, 10, 0));
        task.setUpdateTime(LocalDateTime.of(2026, 11, 10, 10, 0, 30));
        return task;
    }

    @Test
    void toVo_mapsListLayerFields() {
        AsyncTaskVo vo = AsyncTaskConvert.toVo(fullTask());
        assertThat(vo.getTaskId()).isEqualTo(11L);
        assertThat(vo.getTaskType()).isEqualTo("demo-batch");
        assertThat(vo.getBizKey()).isEqualTo("order-11");
        assertThat(vo.getStatus()).isEqualTo(2);
        assertThat(vo.getProgress()).isEqualTo(100);
        assertThat(vo.getPhase()).isEqualTo("完成");
        assertThat(vo.getErrorMsg()).isNull();
        assertThat(vo.getRetryCount()).isEqualTo(1);
        assertThat(vo.getMaxRetries()).isEqualTo(3);
        assertThat(vo.getSubmitBy()).isEqualTo("admin");
        assertThat(vo.getSubmitSource()).isEqualTo("cloud-system");
        assertThat(vo.getCreateTime()).isNotNull();
        assertThat(vo.getStartTime()).isNotNull();
        assertThat(vo.getFinishTime()).isNotNull();
    }

    @Test
    void toDetailVo_extendsWithExecutionDetail() {
        AsyncTaskDetailVo vo = AsyncTaskConvert.toDetailVo(fullTask());
        assertThat(vo.getTaskId()).isEqualTo(11L);
        assertThat(vo.getParams()).isEqualTo("{\"total\": 100}");
        assertThat(vo.getResult()).isEqualTo("{\"processed\": 100}");
        assertThat(vo.getTimeoutSeconds()).isEqualTo(600);
        assertThat(vo.getCancelRequested()).isZero();
        assertThat(vo.getExecutorId()).isEqualTo("host:9202");
    }

    @Test
    void toSummary_mapsFiveStatusesAndSumsTotal() {
        AsyncTaskSummaryVo vo = AsyncTaskConvert.toSummary("cloud-system",
                Map.of(0, 2L, 1, 1L, 2, 138L, 3, 12L, 4, 3L));
        assertThat(vo.getService()).isEqualTo("cloud-system");
        assertThat(vo.getQueued()).isEqualTo(2);
        assertThat(vo.getRunning()).isEqualTo(1);
        assertThat(vo.getSuccess()).isEqualTo(138);
        assertThat(vo.getFailed()).isEqualTo(12);
        assertThat(vo.getCanceled()).isEqualTo(3);
        assertThat(vo.getTotal()).isEqualTo(156);
    }

    @Test
    void toSummary_missingStatusCountsAsZero() {
        AsyncTaskSummaryVo vo = AsyncTaskConvert.toSummary("cloud-system", Map.of(2, 5L));
        assertThat(vo.getQueued()).isZero();
        assertThat(vo.getRunning()).isZero();
        assertThat(vo.getSuccess()).isEqualTo(5);
        assertThat(vo.getFailed()).isZero();
        assertThat(vo.getCanceled()).isZero();
        assertThat(vo.getTotal()).isEqualTo(5);
    }

    @Test
    void toSummary_emptyCounts_allZero() {
        AsyncTaskSummaryVo vo = AsyncTaskConvert.toSummary("cloud-system", Map.of());
        assertThat(vo.getTotal()).isZero();
        assertThat(vo.getQueued()).isZero();
    }
}
