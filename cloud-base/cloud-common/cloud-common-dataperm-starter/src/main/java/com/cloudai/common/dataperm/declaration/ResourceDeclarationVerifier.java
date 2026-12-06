package com.cloudai.common.dataperm.declaration;

import com.cloudai.common.dataperm.annotation.DataPermEvaluate;
import com.cloudai.common.dataperm.column.DataPermColumns;
import com.cloudai.common.dataperm.domain.FilterColumns;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 声明文件的「与代码一致」校验器：启动期由启动校验 bean 对每份声明做归属、类与字段、读路径标注三项核对，
 * 任一失败抛 {@link ResourceDeclarationException}（即服务启动失败）。类与字段两项直接复用既有的两个断言
 * （{@link DataPermColumns#assertDeclared}、{@link FilterColumns#assertDeclared}），不复制它们的逻辑。
 * 纯静态工具类，不持有状态，不依赖 Spring 容器。
 *
 * <p>归属规则决定一份文件核对到什么程度：文件的 service 等于本服务应用名，它是持有方，类与读路径都要核对；
 * 否则它是对方资源的副本（只有规则库所在服务会持有），对方的类在本服务不可见，只核对它没有携带类名。
 * 接口与 SQL 分支这类构建期才方便做的核对不在本类，见 {@link ResourceDeclarationCrossChecks}。</p>
 */
public final class ResourceDeclarationVerifier {

    private static final String MESSAGE_PREFIX = "数据权限资源声明文件 ";
    private static final List<String> CLASS_KEYS = List.of("vo-class", "entity-class", "mapper-xml");

    private ResourceDeclarationVerifier() {
    }

    /**
     * 启动期全套核对：逐份按归属规则核对，全部通过返回汇总；任一失败抛出，消息带文件名。
     * 应用名为空而清单非空时失败——没有应用名无法判定任何一份文件的归属。
     */
    public static VerificationSummary verifyStartup(List<ResourceDeclaration> declarations, String applicationName) {
        if (declarations.isEmpty()) {
            return new VerificationSummary(0, 0, 0, 0, 0, 0, 0);
        }
        if (applicationName == null || applicationName.isBlank()) {
            throw new ResourceDeclarationException("数据权限资源声明：发现 " + declarations.size()
                    + " 份声明文件，但应用名（spring.application.name）为空，无法判定每份文件是不是本服务持有");
        }
        for (ResourceDeclaration declaration : declarations) {
            if (applicationName.equals(declaration.service())) {
                verifyHolder(declaration);
            } else {
                verifyCopy(declaration, applicationName);
            }
        }
        return summarize(declarations);
    }

    private static void verifyHolder(ResourceDeclaration d) {
        if (d.voClass() == null) {
            throw fail(d.fileName(), "vo-class", "持有方（service 等于本服务应用名）必须声明 VO 类");
        }
        if (d.kind() != DeclarationKindEnum.COLUMN_ONLY && d.entityClass() == null) {
            throw fail(d.fileName(), "entity-class", "持有方的本地与跨服务资源必须声明实体类");
        }
        verifyClassMembers(d);
        verifyReadPaths(d);
    }

    /** 对方资源的副本：必须是跨服务种类，且不得携带任何类名与 mapper 文件（写了在本服务也无法核对） */
    private static void verifyCopy(ResourceDeclaration d, String applicationName) {
        if (d.kind() != DeclarationKindEnum.REMOTE) {
            throw fail(d.fileName(), "kind", "service 是 " + d.service() + " 而不是本服务 " + applicationName
                    + "，这份文件是对方资源的副本，kind 必须是 remote，实际为 " + d.kind().getFileValue());
        }
        for (String key : CLASS_KEYS) {
            if (classKey(d, key) != null) {
                throw fail(d.fileName(), key, "service 是 " + d.service() + " 而不是本服务 " + applicationName
                        + "，这份文件是对方资源的副本，不得携带这个键：对方的类在本服务不可见，写了也无法核对");
            }
        }
    }

    private static String classKey(ResourceDeclaration d, String key) {
        return switch (key) {
            case "vo-class" -> d.voClass();
            case "entity-class" -> d.entityClass();
            case "mapper-xml" -> d.mapperXml();
            default -> throw new IllegalArgumentException("未知的类名键: " + key);
        };
    }

    /** 类存在，且可配列、可过滤列通过既有两类字段断言；断言失败包成带文件名的异常并保留原因 */
    public static void verifyClassMembers(ResourceDeclaration d) {
        Class<?> voClass = loadClass(d.fileName(), "vo-class", d.voClass());
        verifyConfigurableColumns(d, voClass);
        if (d.entityClass() != null) {
            verifyFilterColumns(d, loadClass(d.fileName(), "entity-class", d.entityClass()));
        }
    }

    private static void verifyConfigurableColumns(ResourceDeclaration d, Class<?> voClass) {
        try {
            DataPermColumns.assertDeclared(voClass, d.columns());
        } catch (IllegalStateException e) {
            throw fail(d.fileName(), "columns", e.getMessage(), e);
        }
    }

    private static void verifyFilterColumns(ResourceDeclaration d, Class<?> entityClass) {
        try {
            FilterColumns.assertDeclared(entityClass, d.filterColumns());
        } catch (IllegalStateException e) {
            throw fail(d.fileName(), "filter-columns", e.getMessage(), e);
        }
    }

    private static void verifyReadPaths(ResourceDeclaration d) {
        for (String readPath : d.readPaths()) {
            try {
                verifyReadPath(readPath, d.resource());
            } catch (ResourceDeclarationException e) {
                throw fail(d.fileName(), "read-paths", e.getMessage(), e);
            }
        }
    }

    /**
     * 单条受控读路径核对：类存在、方法存在（含父类公有方法；重载时任一重载满足即可）、
     * 方法带求值标注且标注的资源标识与声明文件的 resource 一致。
     */
    public static void verifyReadPath(String readPath, String resource) {
        int separator = readPath.indexOf('#');
        if (separator < 0) {
            throw new ResourceDeclarationException("受控读路径 " + readPath + "：格式必须是「类全名#方法名」");
        }
        String className = readPath.substring(0, separator);
        String methodName = readPath.substring(separator + 1);
        Class<?> owner = loadReadPathClass(readPath, className);
        Method[] candidates = Arrays.stream(owner.getMethods())
                .filter(method -> method.getName().equals(methodName)).toArray(Method[]::new);
        if (candidates.length == 0) {
            throw new ResourceDeclarationException("受控读路径 " + readPath + "：方法不存在（含父类公有方法）");
        }
        List<String> annotatedResources = new ArrayList<>();
        for (Method candidate : candidates) {
            DataPermEvaluate evaluate = candidate.getAnnotation(DataPermEvaluate.class);
            if (evaluate != null) {
                if (evaluate.resource().equals(resource)) {
                    return;
                }
                annotatedResources.add(evaluate.resource());
            }
        }
        throw mismatch(readPath, resource, annotatedResources);
    }

    private static ResourceDeclarationException mismatch(String readPath, String resource,
            List<String> annotatedResources) {
        if (annotatedResources.isEmpty()) {
            return new ResourceDeclarationException(
                    "受控读路径 " + readPath + "：方法没有标注 @DataPermEvaluate（受控读路径必须带求值标注）");
        }
        return new ResourceDeclarationException("受控读路径 " + readPath + "：方法的求值标注资源是 "
                + String.join("、", annotatedResources) + "，与声明文件的 resource " + resource + " 不一致");
    }

    /** 声明文件里的类名键取类；类名缺失或类不存在都以「文件名加键名」报错 */
    private static Class<?> loadClass(String fileName, String key, String className) {
        if (className == null) {
            throw fail(fileName, key, "缺少类名");
        }
        try {
            return forName(className);
        } catch (ClassNotFoundException | LinkageError e) {
            throw fail(fileName, key, "类 " + className + " 不存在或无法加载（" + e + "）", e);
        }
    }

    private static Class<?> loadReadPathClass(String readPath, String className) {
        try {
            return forName(className);
        } catch (ClassNotFoundException | LinkageError e) {
            throw new ResourceDeclarationException(
                    "受控读路径 " + readPath + "：类 " + className + " 不存在或无法加载（" + e + "）", e);
        }
    }

    /** 不触发目标类的静态初始化：这里只核对结构，不该在启动校验阶段提前运行类的静态代码 */
    private static Class<?> forName(String className) throws ClassNotFoundException {
        return Class.forName(className, false, ResourceDeclarationVerifier.class.getClassLoader());
    }

    private static VerificationSummary summarize(List<ResourceDeclaration> declarations) {
        return new VerificationSummary(declarations.size(),
                countKind(declarations, DeclarationKindEnum.LOCAL),
                countKind(declarations, DeclarationKindEnum.REMOTE),
                countKind(declarations, DeclarationKindEnum.COLUMN_ONLY),
                declarations.stream().mapToInt(d -> d.columns().size()).sum(),
                declarations.stream().mapToInt(d -> d.filterColumns().size()).sum(),
                declarations.stream().mapToInt(d -> d.readPaths().size()).sum());
    }

    private static int countKind(List<ResourceDeclaration> declarations, DeclarationKindEnum kind) {
        return (int) declarations.stream().filter(d -> d.kind() == kind).count();
    }

    private static ResourceDeclarationException fail(String fileName, String target, String problem) {
        return new ResourceDeclarationException(MESSAGE_PREFIX + fileName + "：" + target + " " + problem);
    }

    private static ResourceDeclarationException fail(String fileName, String target, String problem, Throwable cause) {
        return new ResourceDeclarationException(MESSAGE_PREFIX + fileName + "：" + target + " " + problem, cause);
    }
}
