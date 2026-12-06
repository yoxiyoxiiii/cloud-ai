package com.cloudai.common.dataperm.declaration;

import com.cloudai.common.dataperm.domain.FilterColumn;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 声明文件的构建期交叉核对：核对对象是本进程自身知识之外的东西（mapper XML 的 SQL 分支、另一服务里的同名声明文件、
 * 前端路由注册表），所以只在构建期由两个服务的守护测试调用，不属于启动期检查——服务启动不应依赖前端工程的文件，
 * 也不该因为对方服务的文件没随本次发版而变就起不来。三个方法都是纯文本处理，文件由调用方读进来。
 */
public final class ResourceDeclarationCrossChecks {

    /** 前端路由注册表里登记一个路由键的那一行：行首空白、单引号、以 / 开头的路由、单引号、冒号 */
    private static final Pattern ROUTE_LINE = Pattern.compile("^\\s*'(/[^']*)'\\s*:", Pattern.MULTILINE);

    private ResourceDeclarationCrossChecks() {
    }

    /**
     * 返回声明了却没有对应 SQL 分支的可过滤列字段名；全部覆盖返回空列表。
     * 分支写法固定为 {@code <when test="p.field == '字段名'">}，运算符两侧允许空白；没有可过滤列的声明恒为空列表。
     */
    public static List<String> listMissingFilterBranches(ResourceDeclaration declaration, String mapperXmlContent) {
        List<String> missing = new ArrayList<>();
        for (FilterColumn column : declaration.filterColumns()) {
            if (!hasFilterBranch(mapperXmlContent, column.field())) {
                missing.add(column.field());
            }
        }
        return missing;
    }

    private static boolean hasFilterBranch(String mapperXmlContent, String field) {
        String regex = "p\\.\\s*field\\s*==\\s*'" + Pattern.quote(field) + "'";
        return Pattern.compile(regex).matcher(mapperXmlContent).find();
    }

    /**
     * 两份声明（同一跨服务资源在两个服务里各一份）除 vo-class、entity-class、mapper-xml 外逐键相等，
     * 否则抛 {@link ResourceDeclarationException} 并一次列出全部差异键。三个类名键不比：两端的类本来就不同。
     */
    public static void assertSharedSectionEquals(ResourceDeclaration a, ResourceDeclaration b) {
        List<String> differences = new ArrayList<>();
        if (a.order() != b.order()) {
            differences.add("order");
        }
        if (!a.resource().equals(b.resource())) {
            differences.add("resource");
        }
        if (!a.label().equals(b.label())) {
            differences.add("label");
        }
        if (!a.service().equals(b.service())) {
            differences.add("service");
        }
        if (a.kind() != b.kind()) {
            differences.add("kind");
        }
        if (!a.columns().equals(b.columns())) {
            differences.add("columns");
        }
        if (!a.filterColumns().equals(b.filterColumns())) {
            differences.add("filter-columns");
        }
        if (!a.pageRoutes().equals(b.pageRoutes())) {
            differences.add("page-routes");
        }
        if (!a.readPaths().equals(b.readPaths())) {
            differences.add("read-paths");
        }
        if (!differences.isEmpty()) {
            throw new ResourceDeclarationException("数据权限资源声明文件 " + a.fileName()
                    + "：与另一服务里的同名声明文件共有部分不一致，差异键：" + String.join("、", differences));
        }
    }

    /**
     * 返回没有出现在前端路由注册表源码里的页面路由（按声明顺序，重复的只报一次）；全部登记返回空列表。
     * 只认「行首空白 + 单引号路由键 + 冒号」的登记行，注释里出现的路由不算登记。
     */
    public static List<String> listUnregisteredPageRoutes(List<ResourceDeclaration> declarations,
            String routeRegistrySource) {
        Set<String> registered = registeredRoutes(routeRegistrySource);
        List<String> missing = new ArrayList<>();
        for (ResourceDeclaration declaration : declarations) {
            for (String route : declaration.pageRoutes()) {
                if (!registered.contains(route) && !missing.contains(route)) {
                    missing.add(route);
                }
            }
        }
        return missing;
    }

    private static Set<String> registeredRoutes(String routeRegistrySource) {
        Set<String> registered = new HashSet<>();
        if (routeRegistrySource == null) {
            return registered;
        }
        Matcher matcher = ROUTE_LINE.matcher(routeRegistrySource);
        while (matcher.find()) {
            registered.add(matcher.group(1));
        }
        return registered;
    }
}
