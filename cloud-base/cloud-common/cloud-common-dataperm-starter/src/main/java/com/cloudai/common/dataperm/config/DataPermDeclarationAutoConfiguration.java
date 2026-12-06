package com.cloudai.common.dataperm.config;

import com.cloudai.common.dataperm.declaration.ResourceDeclarationStartupCheck;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * 声明文件启动校验的装配：引本 jar 的每个服务都得到一个启动校验 bean，没有声明文件的服务里它是空操作。
 *
 * <p><b>不加 Web 应用条件、不加功能开关</b>：声明与代码不一致是代码缺陷，任何形态的宿主都不该带着它启动；
 * 想关闭只能回滚版本。@ConditionalOnMissingBean 留给用户换一个自定义的校验实现。</p>
 */
@AutoConfiguration
public class DataPermDeclarationAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public ResourceDeclarationStartupCheck resourceDeclarationStartupCheck(Environment env) {
        return new ResourceDeclarationStartupCheck(env.getProperty("spring.application.name", ""));
    }
}
