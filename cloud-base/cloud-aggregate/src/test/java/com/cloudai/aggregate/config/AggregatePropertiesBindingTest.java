package com.cloudai.aggregate.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 入仓 application.yml 的异步任务总览默认段能被 AggregateProperties 正确绑定（列表 + 松散命名 gateway-path）。
 * 直接用 Binder 读类路径上的 yml，不起 Spring 上下文；只取默认文档（跳过 profile 门控文档）。
 */
class AggregatePropertiesBindingTest {

    private static final String PROFILE_GATE_KEY = "spring.config.activate.on-profile";

    @Test
    void applicationYml_bindsAsyncTaskServicesDefaults() throws IOException {
        List<PropertySource<?>> documents = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"));
        List<PropertySource<?>> defaultDocuments = documents.stream()
                .filter(source -> !source.containsProperty(PROFILE_GATE_KEY))
                .toList();

        AggregateProperties properties = new Binder(ConfigurationPropertySources.from(defaultDocuments),
                new PropertySourcesPlaceholdersResolver(new StandardEnvironment()))
                .bind("cloud.aggregate", Bindable.of(AggregateProperties.class))
                .get();

        assertThat(properties.getPoolSize()).isEqualTo(8);
        assertThat(properties.getAsyncTask().getServices()).hasSize(1);
        AggregateProperties.ServiceItem item = properties.getAsyncTask().getServices().get(0);
        assertThat(item.getService()).isEqualTo("cloud-system");
        assertThat(item.getGatewayPath()).isEqualTo("/system");
    }

    /** 只配线程池不配服务表时 services 为空列表（总览无段，不 NPE） */
    @Test
    void bindingWithoutServices_leavesServicesEmpty() {
        MapConfigurationPropertySource source = new MapConfigurationPropertySource(
                Map.of("cloud.aggregate.pool-size", "4"));

        AggregateProperties properties = new Binder(List.of(source),
                new PropertySourcesPlaceholdersResolver(new StandardEnvironment()))
                .bind("cloud.aggregate", Bindable.of(AggregateProperties.class))
                .get();

        assertThat(properties.getPoolSize()).isEqualTo(4);
        assertThat(properties.getAsyncTask().getServices()).isEmpty();
    }
}
