package com.cloudai.common.asynctask.config;

import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import com.cloudai.common.asynctask.controller.AsyncTaskController;
import com.cloudai.common.asynctask.engine.AsyncTaskEngine;
import com.cloudai.common.asynctask.engine.AsyncTaskSweeper;
import com.cloudai.common.asynctask.engine.PollingLoop;
import com.cloudai.common.asynctask.engine.SweepLoop;
import com.cloudai.common.asynctask.engine.TaskHandlerRegistry;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import com.cloudai.common.asynctask.service.AsyncTaskManageService;
import com.cloudai.common.asynctask.service.AsyncTaskQueryService;
import com.cloudai.common.asynctask.service.AsyncTaskSubmitService;
import com.cloudai.common.asynctask.spi.AsyncTaskSubmitter;
import com.cloudai.common.asynctask.spi.TaskFailureListener;
import com.cloudai.common.asynctask.spi.TaskHandler;
import com.cloudai.common.mybatis.config.CommonMybatisAutoConfiguration;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import java.time.Clock;

/**
 * 异步任务组件自动装配：宿主配置 cloud.common.async-task.enabled=true 才装配（默认关，不配即零装配）。
 * 组件包 com.cloudai.common.asynctask 不在宿主的组件扫描范围内——所有 bean 在此显式注册，
 * mapper 接口由本类上的 @MapperScan 指定包注册，XML 随 jar 走 MyBatis-Plus 默认的 mapper 扫描位置（classpath 下 mapper 目录，含 jar 内）。
 * after = MyBatis-Plus 与本仓 mybatis 配置：保证 SqlSessionFactory（mapper 的注入目标）先于本类的 bean 就绪。
 * 每个 bean 都带缺省判断：宿主自定义同类型 bean 即替换缺省实现。
 */
@AutoConfiguration(after = {MybatisPlusAutoConfiguration.class, CommonMybatisAutoConfiguration.class})
@ConditionalOnProperty(prefix = "cloud.common.async-task", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(AsyncTaskProperties.class)
@MapperScan("com.cloudai.common.asynctask.mapper")
public class AsyncTaskAutoConfiguration {

    /** 引擎用时钟（只用于进度节流与保留期截止计算；超时判定一律用数据库时钟） */
    @Bean
    @ConditionalOnMissingBean(Clock.class)
    public Clock asyncTaskClock() {
        return Clock.systemDefaultZone();
    }

    /** 执行器身份：配置值优先，否则 hostname:server.port */
    @Bean
    @ConditionalOnMissingBean(ExecutorIdentity.class)
    public ExecutorIdentity executorIdentity(AsyncTaskProperties properties, Environment environment) {
        return ExecutorIdentity.resolve(properties, environment);
    }

    /** 处理器注册表：宿主带 @Task 注解的 handler 由宿主组件扫描注册为 bean，这里按类型延迟收集，单例全部就绪后统一校验 */
    @Bean
    @ConditionalOnMissingBean(TaskHandlerRegistry.class)
    public TaskHandlerRegistry taskHandlerRegistry(ObjectProvider<TaskHandler> handlerProvider) {
        return new TaskHandlerRegistry(handlerProvider);
    }

    /** 执行引擎：认领到的任务在此线程池执行；失败监听器按类型延迟收集（无实现即只记日志） */
    @Bean
    @ConditionalOnMissingBean(AsyncTaskEngine.class)
    public AsyncTaskEngine asyncTaskEngine(AsyncTaskMapper mapper, TaskHandlerRegistry registry,
                                           ObjectProvider<TaskFailureListener> listeners, AsyncTaskProperties properties,
                                           Clock clock, ExecutorIdentity identity) {
        return new AsyncTaskEngine(mapper, registry, listeners, properties, clock, identity);
    }

    /** 清扫器：僵尸判死 + 终态行保留期清理；自管线程关闭时可由宿主 xxl-job 薄壳直接调 sweep() */
    @Bean
    @ConditionalOnMissingBean(AsyncTaskSweeper.class)
    public AsyncTaskSweeper asyncTaskSweeper(AsyncTaskMapper mapper, AsyncTaskEngine engine,
                                             AsyncTaskProperties properties, Clock clock) {
        return new AsyncTaskSweeper(mapper, engine, properties, clock);
    }

    /** 认领轮询循环（SmartLifecycle 自管线程，随容器启停） */
    @Bean
    @ConditionalOnMissingBean(PollingLoop.class)
    public PollingLoop asyncTaskPollingLoop(AsyncTaskMapper mapper, AsyncTaskEngine engine,
                                            AsyncTaskProperties properties, ExecutorIdentity identity) {
        return new PollingLoop(mapper, engine, properties, identity);
    }

    /** 清扫循环（SmartLifecycle 自管线程；sweep-interval-ms=0 时不运行，只保留 bean） */
    @Bean
    @ConditionalOnMissingBean(SweepLoop.class)
    public SweepLoop asyncTaskSweepLoop(AsyncTaskSweeper sweeper, AsyncTaskProperties properties) {
        return new SweepLoop(sweeper, properties);
    }

    /** 提交器：缺省判断按 SPI 类型（宿主自定义 AsyncTaskSubmitter 实现即替换）；返回实现类便于宿主按实现类型注入 */
    @Bean
    @ConditionalOnMissingBean(AsyncTaskSubmitter.class)
    public AsyncTaskSubmitService asyncTaskSubmitService(AsyncTaskMapper mapper, TaskHandlerRegistry registry,
                                                         Environment environment) {
        return new AsyncTaskSubmitService(mapper, registry, environment);
    }

    /** 查询面：分页 / 详情 / 服务摘要（service 名取 spring.application.name） */
    @Bean
    @ConditionalOnMissingBean(AsyncTaskQueryService.class)
    public AsyncTaskQueryService asyncTaskQueryService(AsyncTaskMapper mapper, Environment environment) {
        return new AsyncTaskQueryService(mapper, environment);
    }

    /** 操作面：取消 / 手动重试 */
    @Bean
    @ConditionalOnMissingBean(AsyncTaskManageService.class)
    public AsyncTaskManageService asyncTaskManageService(AsyncTaskMapper mapper) {
        return new AsyncTaskManageService(mapper);
    }

    /** 管理面端点 /async-task/**（经网关 = {svc}/async-task/**） */
    @Bean
    @ConditionalOnMissingBean(AsyncTaskController.class)
    public AsyncTaskController asyncTaskController(AsyncTaskQueryService queryService,
                                                   AsyncTaskManageService manageService) {
        return new AsyncTaskController(queryService, manageService);
    }
}
