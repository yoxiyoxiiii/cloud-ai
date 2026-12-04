package com.cloudai.common.asynctask.spi;

/**
 * 任务处理器 SPI：一个 taskType 一个实现，类上标注 {@link com.cloudai.common.asynctask.annotation.Task}
 * （注解含 Component 元注解，标注即入容器，由注册表收集建 type→handler 表）。
 * 跨语言派发等未来演进收敛在注册表单一入口，本接口不动。
 */
public interface TaskHandler {

    /** 任务类型码（须与类上 Task 注解值一致——注册表启动校验，不一致 fail-fast） */
    String taskType();

    /**
     * 执行任务。实现必须幂等（投递语义 at-least-once：认领后进程崩溃、停机交接都会重跑）；
     * 响应协作式取消=在检查点调 ctx.checkCanceled() 命中即抛 TaskCanceledException；
     * 返回值=成功结果 JSON 文本（可空）。
     */
    String execute(TaskContext ctx) throws Exception;
}
