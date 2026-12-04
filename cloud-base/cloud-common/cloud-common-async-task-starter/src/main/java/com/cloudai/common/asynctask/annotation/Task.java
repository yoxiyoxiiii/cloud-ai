package com.cloudai.common.asynctask.annotation;

import org.springframework.stereotype.Component;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 任务处理器注册注解：value=任务类型码（handler 注册键，提交时校验存在性）。
 * 含 @Component 元注解——标注即成 Spring bean，被 TaskHandlerRegistry 收集建 type→handler 表；
 * 处理器类必须落宿主 handler/ 包（宿主守护测试强制）。
 * 可继承：handler 类一旦被 Spring 以子类代理（如类上有事务注解），容器里的是代理子类，
 * 注册表按运行时类取注解时靠继承才认得出类型码——否则启动即报「注解缺失」。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
@Component
public @interface Task {

    /** 任务类型码（非空，如 demo-batch） */
    String value();
}
