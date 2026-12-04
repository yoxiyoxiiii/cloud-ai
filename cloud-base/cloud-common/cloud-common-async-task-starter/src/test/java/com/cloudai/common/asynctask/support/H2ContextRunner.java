package com.cloudai.common.asynctask.support;

import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import com.cloudai.common.asynctask.config.AsyncTaskAutoConfiguration;
import com.cloudai.common.mybatis.config.CommonMybatisAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 组件 H2 集成测试的上下文骨架：真实数据源（内存库 MySQL 模式）+ 事务管理器 + MyBatis-Plus 装配 + 组件自动装配，
 * 表结构由 {@link H2TaskSchema} 在刷新期建好。不预设组件开关——各测试自行追加属性。
 * 不设 DB_CLOSE_DELAY：连接池关闭即销库，测试间天然隔离。
 */
public final class H2ContextRunner {

    private H2ContextRunner() {
    }

    public static ApplicationContextRunner runner(String dbName) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        DataSourceAutoConfiguration.class,
                        DataSourceTransactionManagerAutoConfiguration.class,
                        TransactionAutoConfiguration.class,
                        MybatisPlusAutoConfiguration.class,
                        CommonMybatisAutoConfiguration.class,
                        AsyncTaskAutoConfiguration.class))
                .withPropertyValues(
                        "spring.datasource.url=jdbc:h2:mem:" + dbName + ";MODE=MySQL",
                        "spring.datasource.driver-class-name=org.h2.Driver",
                        "spring.datasource.username=sa",
                        "spring.datasource.password=",
                        "spring.application.name=cloud-system")
                .withBean(H2TaskSchema.class);
    }

    /** 组件开启且两个自管线程都「挂着不动」的属性组：轮询/清扫间隔远大于测试时长，身份钉死便于断言 */
    public static String[] enabledIdle() {
        return new String[]{
                "cloud.common.async-task.enabled=true",
                "cloud.common.async-task.sweep-interval-ms=0",
                "cloud.common.async-task.poll-interval-ms=600000",
                "cloud.common.async-task.executor-id=me:9202"};
    }
}
