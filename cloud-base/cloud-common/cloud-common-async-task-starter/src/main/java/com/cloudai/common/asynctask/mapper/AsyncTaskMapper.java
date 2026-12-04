package com.cloudai.common.asynctask.mapper;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cloudai.common.asynctask.domain.AsyncTask;
import com.cloudai.common.asynctask.domain.AsyncTaskStatusCount;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 异步任务表 SQL（XML：mapper/AsyncTaskMapper.xml）。
 * 流水式表无 deleted 列（终态行到期物理清理，沿 mq_tx_log 先例）——查询无 deleted=0 过滤、清理为物理 DELETE；
 * 审计时间由 SQL NOW() 取数据库时钟。状态推进全部单语句条件 UPDATE（WHERE status=...）：并发竞争时空更新无害，
 * 整个任务域零 @Transactional（单表单语句语句级原子已足）。
 * 归属条件 executorId：传值即只改本机认领的行（多节点下防旧副本污染新认领者的数据）；
 * 传 null 不加条件（清扫判死传行自带身份，为空时不加）。
 */
public interface AsyncTaskMapper {

    AsyncTask findById(@Param("id") Long id);

    /** 分页查询：无 LIMIT，由 PaginationInnerInterceptor 追加；动态筛选 status/taskType/submitBy */
    IPage<AsyncTask> pageList(Page<AsyncTask> page,
                              @Param("status") Integer status,
                              @Param("taskType") String taskType,
                              @Param("submitBy") String submitBy);

    /** 幂等键查重（uk_type_biz 等值）：返回既有行供 6003 msg 携带 taskId，null=不存在 */
    AsyncTask findByTypeBiz(@Param("taskType") String taskType, @Param("bizKey") String bizKey);

    int save(AsyncTask task);

    /** 认领候选（status=0 按 create_time 升序取前 n）：显式 LIMIT 是认领取数语义（非分页），注入面仅内部容量值 */
    List<Long> listQueuedIds(@Param("limit") int limit);

    /** 两步 CAS 认领第一步：条件写 status 0→1 并落 start_time/executor_id，affected 即实际认领数 */
    int claimTasks(@Param("ids") List<Long> ids, @Param("executorId") String executorId);

    /** 认领第二步回查本批行（executor_id+status=1 双条件，多实例竞争下只取到自己认领的） */
    List<AsyncTask> listClaimed(@Param("ids") List<Long> ids, @Param("executorId") String executorId);

    /** 进度上报（条件写：仅执行中行可更新，节流由 TaskContext 控制）；executorId 非空时追加归属条件 */
    int updateProgress(@Param("id") Long id,
                       @Param("progress") int progress,
                       @Param("phase") String phase,
                       @Param("executorId") String executorId);

    /** 终态推进（2成功/3失败/4已取消）：动态列 + finish_time=NOW()，条件写仅执行中行可进终态；executorId 非空时追加归属条件 */
    int updateTerminal(@Param("id") Long id,
                       @Param("status") int status,
                       @Param("errorMsg") String errorMsg,
                       @Param("result") String result,
                       @Param("executorId") String executorId);

    /** 排队中取消：直接置已取消终态（条件写 0→4） */
    int cancelQueued(@Param("id") Long id);

    /** 执行中协作式取消：置 cancel_requested=1，handler 下一检查点响应（条件写仅执行中行） */
    int flagCancelRunning(@Param("id") Long id);

    /** 手动重试（仅失败/已取消可重试）：回排队并清进度/错误/结果，retry_count+1 */
    int retryTask(@Param("id") Long id);

    /** 执行异常自动重试（retry_count<max_retries 判定后）：执行中行原子重置回排队尾部；executorId 非空时追加归属条件 */
    int requeueFailed(@Param("id") Long id, @Param("executorId") String executorId);

    /** 启动恢复与停机交接共用：只把带本机身份的执行中行重置回排队（其它节点的行不动），affected 即交接行数 */
    int requeueOwnRunning(@Param("executorId") String executorId);

    /** 本机看门狗：本机身份的执行中行按数据库时钟判超时（start_time + timeout_seconds 早于 NOW()），返回 id 交引擎与运行表取交集 */
    List<Long> listOwnTimedOutIds(@Param("executorId") String executorId);

    /** 僵尸执行中行兜底（超时+宽限秒仍执行中=归属节点已死或看门狗漏网，清扫判死）；宽限秒数来自配置 zombie-grace-seconds */
    List<AsyncTask> listZombieRunning(@Param("limit") int limit, @Param("graceSeconds") int graceSeconds);

    /** 终态行保留期物理清理（分批 LIMIT，清扫线程推进） */
    int deleteTerminalBefore(@Param("cutoff") LocalDateTime cutoff, @Param("limit") int limit);

    /** 按状态分组计数（GROUP BY status）：服务摘要数据源，缺状态不出现（服务层补 0） */
    List<AsyncTaskStatusCount> countGroupByStatus();
}
