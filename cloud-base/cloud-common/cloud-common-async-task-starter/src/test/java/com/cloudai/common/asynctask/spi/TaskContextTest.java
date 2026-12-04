package com.cloudai.common.asynctask.spi;

import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 执行上下文单测：进度节流（间隔内跳过、100% 恒写、钳位）且归属条件带本机身份、
 * 取消检查点分支（行缺/标志/非执行中/归属被别的节点接手/健康）、params 解析默认值。
 */
@ExtendWith(MockitoExtension.class)
class TaskContextTest {

    private static final String ME = "me:9202";

    /** 可拨动时钟：节流测试不真等 500ms */
    private static final class MutableClock extends Clock {
        private long millis;

        private MutableClock(long start) {
            this.millis = start;
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.systemDefault();
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis);
        }

        private void advance(long ms) {
            millis += ms;
        }
    }

    @Mock
    private AsyncTaskMapper mapper;

    private TaskContext context(long throttleMs, Clock clock) {
        return new TaskContext(7L, null, ME, mapper, throttleMs, clock);
    }

    private AsyncTask row(int status, int cancelRequested, String executorId) {
        AsyncTask row = new AsyncTask();
        row.setId(7L);
        row.setStatus(status);
        row.setCancelRequested(cancelRequested);
        row.setExecutorId(executorId);
        return row;
    }

    @Test
    void reportProgress_throttlesWithinInterval_butAlwaysWritesHundred() {
        MutableClock clock = new MutableClock(0);
        TaskContext ctx = context(500, clock);

        ctx.reportProgress(10, "第一批");
        clock.advance(100);
        ctx.reportProgress(20, "第二批");
        clock.advance(100);
        ctx.reportProgress(30, "第三批");
        // 500ms 内仅首写落库
        verify(mapper).updateProgress(7L, 10, "第一批", ME);
        verifyNoMoreInteractions(mapper);

        clock.advance(400); // 距首写 600ms ≥ 节流间隔
        ctx.reportProgress(60, "第四批");
        verify(mapper).updateProgress(7L, 60, "第四批", ME);

        clock.advance(10); // 不足间隔，但 100% 恒写（收尾进度不得丢）
        ctx.reportProgress(100, "完成");
        verify(mapper).updateProgress(7L, 100, "完成", ME);
    }

    @Test
    void reportProgress_clampsOutOfRangePercent() {
        MutableClock clock = new MutableClock(0);
        TaskContext ctx = context(0, clock);
        ctx.reportProgress(150, "越界");
        ctx.reportProgress(-5, "负值");
        verify(mapper).updateProgress(7L, 100, "越界", ME);
        verify(mapper).updateProgress(7L, 0, "负值", ME);
    }

    @Test
    void checkCanceled_throwsOnRowMissing_flagged_orNotRunning() {
        when(mapper.findById(7L)).thenReturn(null);
        assertThatThrownBy(() -> context(0, Clock.systemDefaultZone()).checkCanceled())
                .isInstanceOf(TaskCanceledException.class);

        when(mapper.findById(7L)).thenReturn(row(AsyncTask.StatusEnum.RUNNING.getCode(), 1, ME));
        assertThatThrownBy(() -> context(0, Clock.systemDefaultZone()).checkCanceled())
                .isInstanceOf(TaskCanceledException.class);

        when(mapper.findById(7L)).thenReturn(row(AsyncTask.StatusEnum.SUCCESS.getCode(), 0, ME));
        assertThatThrownBy(() -> context(0, Clock.systemDefaultZone()).checkCanceled())
                .isInstanceOf(TaskCanceledException.class);
    }

    @Test
    void checkCanceled_passesOnHealthyRunningRowOwnedByMe() {
        when(mapper.findById(7L)).thenReturn(row(AsyncTask.StatusEnum.RUNNING.getCode(), 0, ME));
        assertThatCode(() -> context(0, Clock.systemDefaultZone()).checkCanceled())
                .doesNotThrowAnyException();
    }

    /** 行归属为别的节点（交接后被重新认领）：本机旧副本立刻停 */
    @Test
    void checkCanceled_throwsWhenRowOwnedByAnotherExecutor() {
        when(mapper.findById(7L)).thenReturn(row(AsyncTask.StatusEnum.RUNNING.getCode(), 0, "other:9202"));
        assertThatThrownBy(() -> context(0, Clock.systemDefaultZone()).checkCanceled())
                .isInstanceOf(TaskCanceledException.class)
                .hasMessageContaining("归属");
    }

    /** 行归属为空（异常形态：执行中却无归属）：不加归属判定，按其余条件放行 */
    @Test
    void checkCanceled_blankExecutorId_ownershipCheckSkipped() {
        when(mapper.findById(7L)).thenReturn(row(AsyncTask.StatusEnum.RUNNING.getCode(), 0, null));
        assertThatCode(() -> context(0, Clock.systemDefaultZone()).checkCanceled())
                .doesNotThrowAnyException();
    }

    /** params 为 null 时解析为全默认值实例（record 缺省字段语义） */
    @Test
    void paramsAs_nullParamsYieldsDefaults() {
        TaskContext ctx = new TaskContext(1L, null, ME, mapper, 0, Clock.systemDefaultZone());
        DemoParams params = ctx.paramsAs(DemoParams.class);
        assertThat(params.total()).isNull();
        assertThat(params.failPercent()).isNull();
    }

    @Test
    void paramsAs_parsesJsonText() {
        TaskContext ctx = new TaskContext(1L, "{\"total\": 10, \"failPercent\": 50}", ME, mapper, 0,
                Clock.systemDefaultZone());
        DemoParams params = ctx.paramsAs(DemoParams.class);
        assertThat(params.total()).isEqualTo(10);
        assertThat(params.failPercent()).isEqualTo(50);
    }

    private record DemoParams(Integer total, Integer failPercent) {
    }
}
