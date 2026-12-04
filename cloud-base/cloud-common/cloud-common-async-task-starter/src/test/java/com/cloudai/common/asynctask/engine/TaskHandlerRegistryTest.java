package com.cloudai.common.asynctask.engine;

import com.cloudai.common.asynctask.annotation.Task;
import com.cloudai.common.asynctask.spi.TaskContext;
import com.cloudai.common.asynctask.spi.TaskHandler;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 注册表 fail-fast 单测：类型码空白/注解缺失或不一致/重复注册启动即炸；
 * 正常注册后 containsType 与 get 可用（提交面 6001 依据）；无 handler 的宿主得到空注册表（不报错）。
 */
class TaskHandlerRegistryTest {

    @Task("type-a")
    static class HandlerA implements TaskHandler {
        @Override
        public String taskType() {
            return "type-a";
        }

        @Override
        public String execute(TaskContext ctx) {
            return "a";
        }
    }

    /** 与 HandlerA 同类型码（重复注册用） */
    @Task("type-a")
    static class HandlerADup implements TaskHandler {
        @Override
        public String taskType() {
            return "type-a";
        }

        @Override
        public String execute(TaskContext ctx) {
            return "dup";
        }
    }

    /** 注解值与 taskType() 不一致 */
    @Task("type-b")
    static class HandlerMismatch implements TaskHandler {
        @Override
        public String taskType() {
            return "type-c";
        }

        @Override
        public String execute(TaskContext ctx) {
            return "m";
        }
    }

    /** 无注解 */
    static class HandlerNoAnnotation implements TaskHandler {
        @Override
        public String taskType() {
            return "type-d";
        }

        @Override
        public String execute(TaskContext ctx) {
            return "n";
        }
    }

    /** 类型码空白 */
    @Task(" ")
    static class HandlerBlankType implements TaskHandler {
        @Override
        public String taskType() {
            return " ";
        }

        @Override
        public String execute(TaskContext ctx) {
            return "b";
        }
    }

    private TaskHandlerRegistry registryOf(TaskHandler... handlers) {
        TaskHandlerRegistry registry = new TaskHandlerRegistry(List.of(handlers));
        registry.afterSingletonsInstantiated();
        return registry;
    }

    @Test
    void duplicateType_failsFast() {
        assertThatThrownBy(() -> registryOf(new HandlerA(), new HandlerADup()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("重复任务类型注册");
    }

    @Test
    void annotationMismatch_failsFast() {
        assertThatThrownBy(() -> registryOf(new HandlerMismatch()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不一致");
    }

    @Test
    void missingAnnotation_failsFast() {
        assertThatThrownBy(() -> registryOf(new HandlerNoAnnotation()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("注解缺失");
    }

    @Test
    void blankType_failsFast() {
        assertThatThrownBy(() -> registryOf(new HandlerBlankType()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("类型码为空");
    }

    @Test
    void registeredType_resolvable() {
        TaskHandlerRegistry registry = registryOf(new HandlerA());
        assertThat(registry.containsType("type-a")).isTrue();
        assertThat(registry.containsType("type-x")).isFalse();
        assertThat(registry.containsType(null)).isFalse();
        assertThat(registry.get("type-a")).isInstanceOf(HandlerA.class);
        assertThatThrownBy(() -> registry.get("type-x"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("任务类型未注册");
    }

    /** 无任何 handler 的宿主：注册表为空但不报错（提交任何类型都 6001） */
    @Test
    void noHandlers_emptyRegistryStartsCleanly() {
        TaskHandlerRegistry registry = registryOf();
        assertThat(registry.containsType("type-a")).isFalse();
    }

    /** handler 类被 Spring 以子类代理（如类上有事务切面）时仍是同一个类型码的 handler：
     *  注册表按运行时类取注解，@Task 可继承才认得出——否则启动即报「注解缺失」 */
    @Test
    void subclassProxiedHandler_isStillRegistered() {
        ProxyFactory factory = new ProxyFactory(new HandlerA());
        factory.setProxyTargetClass(true);
        TaskHandler proxy = (TaskHandler) factory.getProxy();
        assertThat(proxy.getClass()).isNotEqualTo(HandlerA.class);

        TaskHandlerRegistry registry = registryOf(proxy);

        assertThat(registry.containsType("type-a")).isTrue();
        assertThat(registry.get("type-a")).isSameAs(proxy);
    }
}
