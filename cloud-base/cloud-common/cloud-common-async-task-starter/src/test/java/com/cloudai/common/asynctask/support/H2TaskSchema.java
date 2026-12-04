package com.cloudai.common.asynctask.support;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import javax.sql.DataSource;

/**
 * 测试支撑：在上下文刷新期（单例实例化阶段，早于 SmartLifecycle start）给内存库建好 async_task 表。
 * 注册方式：ApplicationContextRunner.withBean(H2TaskSchema.class)——按类型构造注入宿主数据源。
 */
public class H2TaskSchema implements InitializingBean {

    private final DataSource dataSource;

    public H2TaskSchema(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public void afterPropertiesSet() {
        new ResourceDatabasePopulator(new ClassPathResource("asynctask/h2-schema.sql")).execute(dataSource);
    }
}
