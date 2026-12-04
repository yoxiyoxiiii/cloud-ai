package com.cloudai.common.asynctask.engine;

import com.cloudai.common.asynctask.annotation.Task;
import com.cloudai.common.asynctask.spi.TaskHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 任务处理器注册表：容器就绪后收集全部带 Task 注解的 handler bean 建 type→handler 表。
 * 重复 type、注解值与 taskType() 不一致、类型码空白均启动即失败（fail-fast）；提交校验（6001）用 containsType。
 * 无任何 handler 的宿主得到空注册表（提交任何类型都 6001，引擎空转）。
 */
@Slf4j
public class TaskHandlerRegistry implements SmartInitializingSingleton {

    private final List<TaskHandler> discovered;

    private final Map<String, TaskHandler> handlers = new HashMap<>();

    /** Spring 装配用：延迟取全部 TaskHandler bean（没有 handler 时为空列表，不报错） */
    @Autowired
    public TaskHandlerRegistry(ObjectProvider<TaskHandler> handlerProvider) {
        this(handlerProvider.orderedStream().toList());
    }

    /** 直接给定 handler 清单（单测/手工组装） */
    public TaskHandlerRegistry(List<TaskHandler> discovered) {
        this.discovered = List.copyOf(discovered);
    }

    @Override
    public void afterSingletonsInstantiated() {
        for (TaskHandler handler : discovered) {
            String type = handler.taskType();
            if (type == null || type.isBlank()) {
                throw new IllegalStateException("任务处理器类型码为空: " + handler.getClass().getName());
            }
            Task annotation = handler.getClass().getAnnotation(Task.class);
            if (annotation == null || annotation.value().isBlank() || !type.equals(annotation.value())) {
                throw new IllegalStateException("任务处理器注解缺失或与 taskType() 不一致: "
                        + handler.getClass().getName() + " type=" + type);
            }
            if (handlers.containsKey(type)) {
                throw new IllegalStateException("重复任务类型注册: " + type + " ("
                        + handlers.get(type).getClass().getName() + " 与 " + handler.getClass().getName() + ")");
            }
            handlers.put(type, handler);
        }
        log.info("任务处理器注册完成: {}", handlers.keySet());
    }

    /** 类型是否已注册（提交面 6001 校验依据） */
    public boolean containsType(String taskType) {
        return taskType != null && handlers.containsKey(taskType);
    }

    /** 按类型取处理器；未注册属提交面漏检（提交时已挡），此处兜底抛出 */
    public TaskHandler get(String taskType) {
        TaskHandler handler = handlers.get(taskType);
        if (handler == null) {
            throw new IllegalStateException("任务类型未注册: " + taskType);
        }
        return handler;
    }
}
