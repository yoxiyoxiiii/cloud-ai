package com.cloudai.system;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.cloudai.common.asynctask.mapper.AsyncTaskMapper;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.InputStream;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 任务组件随 jar 消费时的 mapper 注册通路实证：宿主（本服务）classpath 上能按 MyBatis-Plus 默认扫描位
 * （classpath 星号前缀下的 mapper 目录递归）解析到组件 jar 内的 AsyncTaskMapper.xml，且该 XML 以组件 mapper
 * 接口为命名空间（宿主零配置：不加 @MapperScan、不改 mapper-locations）。资源协议 jar:（经本地仓库消费）与
 * file:（反应堆内 -am 同批构建）两种形态都必须可解析。
 */
class AsyncTaskStarterClasspathTest {

    @Test
    void starterMapperXml_resolvableOnHostClasspath_andBoundToStarterMapperInterface() throws Exception {
        Resource[] resources = new PathMatchingResourcePatternResolver().getResources("classpath*:/mapper/**/*.xml");
        Resource xml = Arrays.stream(resources)
                .filter(r -> "AsyncTaskMapper.xml".equals(r.getFilename()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("宿主 classpath 未解析到组件的 mapper/AsyncTaskMapper.xml"));
        assertThat(xml.getURI().toString())
                .as("jar 内资源（jar:file:…!/mapper/…）或反应堆目录资源（file:…/target/classes/mapper/…）")
                .matches("(jar:file:|file:).*/mapper/AsyncTaskMapper\\.xml");

        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        try (InputStream in = xml.getInputStream()) {
            new XMLMapperBuilder(in, configuration, xml.getURI().toString(), configuration.getSqlFragments()).parse();
        }
        assertThat(configuration.getMapperRegistry().hasMapper(AsyncTaskMapper.class))
                .as("XML 命名空间须绑定到组件 mapper 接口").isTrue();
        assertThat(configuration.getMappedStatementNames())
                .contains("com.cloudai.common.asynctask.mapper.AsyncTaskMapper.claimTasks",
                        "com.cloudai.common.asynctask.mapper.AsyncTaskMapper.countGroupByStatus");
    }
}
