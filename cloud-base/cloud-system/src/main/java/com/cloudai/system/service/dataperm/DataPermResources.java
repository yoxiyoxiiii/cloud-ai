package com.cloudai.system.service.dataperm;

import com.cloudai.common.core.exception.BusinessException;
import com.cloudai.common.dataperm.column.DataPermColumns;
import com.cloudai.common.dataperm.declaration.ResourceDeclaration;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationException;
import com.cloudai.common.dataperm.declaration.ResourceDeclarationLoader;
import com.cloudai.common.dataperm.domain.FilterColumn;
import com.cloudai.common.dataperm.domain.FilterColumns;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据权限资源注册表：resource 取值与每资源列清单的唯一真源——配置与求值前均经本注册表校验（3034），
 * 防自由字符串配错永不命中。
 *
 * <p>注册表在类加载期由声明文件填充：静态块读取 classpath 上的 {@code dataperm/*.yaml}（每个资源一份），
 * 按文件里的种类分派给对应的注册方法。可配列与可过滤列各自带一条「声明必须在类上真实存在」的断言，
 * 断言不过即类初始化失败。声明文件的解析与格式校验在数据权限组件的
 * {@link ResourceDeclarationLoader}；声明与代码是否一致（类与字段、读路径标注）由该组件的启动校验
 * bean 在服务启动时核对。</p>
 *
 * <p>为什么用静态块而不是 Spring bean：单测不起容器也能直接调用这里的静态方法，调用方零耦合；
 * 代价是声明文件有问题时类初始化失败，等同服务启动失败——声明错了就不该带着错上线。</p>
 *
 * <p>公共方法不随声明形态变化：无论列清单写在哪里，对外只有本类这几个静态查询方法。</p>
 *
 * <p>新增资源 = 在 {@code dataperm/} 下加一份声明文件 + 读路径接求值器与列应用工具。</p>
 */
public final class DataPermResources {

    /** 请假资源（试点）：可配列 title（隐藏示例）/ reason（脱敏示例） */
    public static final String LEAVE = "leave";

    /** 审批单资源（组件化轮首个跨服务资源，消费方 cloud-bpmn）：可配列 title（标题快照） */
    public static final String BPMN_APPROVAL = "bpmn_approval";

    /** 用户资源（列级数据权限轮）：列级-only——可配列 mobile/email，行档位与谓词不参与求值 */
    public static final String USER = "user";

    /** 无效的资源或列标识（契约 §8 错误码 3034） */
    public static final int ERR_INVALID_RESOURCE = 3034;

    private static final Map<String, ResourceDef> REGISTRY = new LinkedHashMap<>();

    static {
        List<ResourceDeclaration> declarations = ResourceDeclarationLoader.loadFromClasspath();
        if (declarations.isEmpty()) {
            // 空注册表会让所有资源标识被判为无效：打包漏了声明文件时必须在这里就失败，不能静默上线
            throw new IllegalStateException("数据权限资源声明文件缺失：" + ResourceDeclarationLoader.LOCATION_PATTERN
                    + " 下没有找到任何声明文件，注册表为空");
        }
        declarations.forEach(DataPermResources::registerDeclaration);
    }

    /**
     * 按声明文件的种类分派到对应的注册方法：本地资源带 VO 类与实体类，跨服务资源只有列清单，
     * 仅列级资源只带 VO 类。类名在声明文件里是字符串，这里按全名加载成 Class。
     */
    private static void registerDeclaration(ResourceDeclaration d) {
        switch (d.kind()) {
            case LOCAL -> register(d.resource(), loadClass(d, "vo-class", d.voClass()), d.columns(),
                    loadClass(d, "entity-class", d.entityClass()), d.filterColumns());
            case REMOTE -> registerRemote(d.resource(), d.columns(), d.filterColumns());
            case COLUMN_ONLY -> registerColumnOnly(d.resource(), loadClass(d, "vo-class", d.voClass()), d.columns());
        }
    }

    /**
     * 按全名加载声明文件里写的类。第二个参数为 false：只加载不初始化，类的静态初始化留给它真正的使用方；
     * 失败转成带文件名与键名的声明异常，排查时能直接定位到写错的那一行。
     */
    private static Class<?> loadClass(ResourceDeclaration d, String key, String className) {
        try {
            return Class.forName(className, false, DataPermResources.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new ResourceDeclarationException("数据权限资源声明文件 " + d.fileName() + "：" + key + " 类 "
                    + className + " 不存在或无法加载", e);
        }
    }

    /** 资源定义（D15 + 谓词轮 D32 + 列级轮 D60）：可配列 VO 类（D17 断言锚点，远程 null）+ 可过滤列清单（entity 锚）+ 列级-only 标记 */
    private record ResourceDef(Class<?> voClass, List<String> columns, List<FilterColumn> filterColumns,
            boolean columnOnly) {
    }

    /**
     * 注册一行（D15 + 谓词轮 D32，static 块专用）：前置校验（空白 resource / 空列清单 / 重复注册 →
     * IllegalStateException）+ 双断言——可配列 D17（VO 字段 + String），可过滤列 D32
     * （FilterColumns.assertDeclared 锚 entity 走类层级 + 类型匹配）——violation 静态初始化失败
     * 即服务启动失败（fail-fast）。
     */
    private static void register(String resource, Class<?> voClass, List<String> columns,
            Class<?> entityClass, List<FilterColumn> filterColumns) {
        validateRegistration(resource, columns);
        assertDeclaredColumns(resource, voClass, columns);
        FilterColumns.assertDeclared(entityClass, filterColumns);
        REGISTRY.put(resource, new ResourceDef(voClass, List.copyOf(columns), List.copyOf(filterColumns),
                false));
    }

    /**
     * 列级-only 资源注册一行（列级数据权限轮 D60，static 块专用）：共用 register 的前置校验与
     * D17 声明断言；可过滤列强制为空清单（无参数可传——行级不可配是注册态约束，谓词配置被
     * 既有 3035 校验链自然拒绝）。求值侧行段短路语义见 DataPermEvaluator 的 columnOnly 分支。
     */
    private static void registerColumnOnly(String resource, Class<?> voClass, List<String> columns) {
        validateRegistration(resource, columns);
        assertDeclaredColumns(resource, voClass, columns);
        REGISTRY.put(resource, new ResourceDef(voClass, List.copyOf(columns), List.of(), true));
    }

    /**
     * 跨服务资源注册一行（组件化 D22 + 谓词轮 D32，static 块专用）：纯字符串形态（无 voClass/
     * entityClass——消费方类对 provider 不可见），前置校验同 register（空白/空清单/重复 →
     * IllegalStateException）；不调类断言（D17/D32 仅对本地 register 生效），「声明 ⊆ 消费方字段」
     * 由消费方启动期 DataPermColumns/FilterColumns.assertDeclared 各一行声明兜底（双层漂移防护 D22）。
     */
    private static void registerRemote(String resource, List<String> columns,
            List<FilterColumn> filterColumns) {
        validateRegistration(resource, columns);
        REGISTRY.put(resource, new ResourceDef(null, List.copyOf(columns), List.copyOf(filterColumns),
                false));
    }

    /** 注册前置校验（register/registerRemote 共用）：空白 resource / 空列清单 / 重复注册 */
    private static void validateRegistration(String resource, List<String> columns) {
        if (resource == null || resource.isBlank()) {
            throw new IllegalStateException("数据权限资源标识不能为空白");
        }
        if (columns == null || columns.isEmpty()) {
            throw new IllegalStateException("数据权限资源可配列清单不能为空: " + resource);
        }
        if (REGISTRY.containsKey(resource)) {
            throw new IllegalStateException("数据权限资源重复注册: " + resource);
        }
    }

    /**
     * D17 声明断言（本地 register 内调用）：委托 api 包 {@link DataPermColumns#assertDeclared}
     * 单一实现（组件化 D22——语义与重构轮逐字同源：真实实例字段 + String 类型，
     * violation → IllegalStateException）。resource 参数保留供调用方上下文与单测直调（包可见）。
     */
    static void assertDeclaredColumns(String resource, Class<?> voClass, List<String> columns) {
        DataPermColumns.assertDeclared(voClass, columns);
    }

    /** 资源是否已注册 */
    public static boolean isRegistered(String resource) {
        return resource != null && REGISTRY.containsKey(resource);
    }

    /** 全部已注册资源标识（资源注册表端点数据源，契约 §3.5；注册序确定顺序） */
    public static List<String> listRegisteredResources() {
        return List.copyOf(REGISTRY.keySet());
    }

    /** 资源的可配列清单（未注册资源返回空列表——调用方先经 assertResource） */
    public static List<String> getConfigurableColumns(String resource) {
        ResourceDef def = resource == null ? null : REGISTRY.get(resource);
        return def == null ? List.of() : def.columns();
    }

    /** 资源的可过滤列清单（谓词轮 D32；未注册资源返回空列表——调用方先经 assertResource） */
    public static List<FilterColumn> getFilterColumns(String resource) {
        ResourceDef def = resource == null ? null : REGISTRY.get(resource);
        return def == null ? List.of() : def.filterColumns();
    }

    /** 资源是否列级-only（行档位与谓词不参与求值；未注册资源 false——调用方先经 assertResource） */
    public static boolean isColumnOnly(String resource) {
        ResourceDef def = resource == null ? null : REGISTRY.get(resource);
        return def != null && def.columnOnly();
    }

    /** 按 entity 字段名取可过滤列声明（求值 enrichment / 校验链定位用；不在清单返回 null） */
    public static FilterColumn findFilterColumn(String resource, String field) {
        return getFilterColumns(resource).stream()
                .filter(column -> column.field().equals(field))
                .findFirst()
                .orElse(null);
    }

    /** 校验资源已注册，未注册抛 3034 */
    public static void assertResource(String resource) {
        if (!isRegistered(resource)) {
            throw new BusinessException(ERR_INVALID_RESOURCE, "无效的资源或列标识: " + resource);
        }
    }

    /** 校验列在资源的可配清单内，不在抛 3034（调用方先经 assertResource） */
    public static void assertColumn(String resource, String columnKey) {
        if (!getConfigurableColumns(resource).contains(columnKey)) {
            throw new BusinessException(ERR_INVALID_RESOURCE, "无效的资源或列标识: " + columnKey);
        }
    }
}
