package com.cloudai.common.dataperm.declaration;

import com.cloudai.common.dataperm.domain.FilterColumn;
import com.cloudai.common.dataperm.domain.FilterColumnTypeEnum;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.DuplicateKeyException;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.representer.Representer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 数据权限资源声明文件的加载器：读取 classpath 或磁盘目录下的 dataperm/*.yaml，解析并做结构校验
 * （必填键、取值格式、随资源种类出现的条件键、多份文件之间不重复），每份文件转成一个 {@link ResourceDeclaration}。
 * 只依赖文件系统与 classpath，不依赖 Spring 容器——提供方注册表在类加载期、启动校验 bean 在容器初始化期
 * 两处共用它，读到的内容必然一致。结构不合法一律抛 {@link ResourceDeclarationException}，没有开关也不降级。
 */
public final class ResourceDeclarationLoader {

    /** classpath 上声明文件的位置模式：各服务 jar 内的 dataperm 目录 */
    public static final String LOCATION_PATTERN = "classpath*:dataperm/*.yaml";

    private static final String MESSAGE_PREFIX = "数据权限资源声明文件 ";
    private static final String FILE_SUFFIX = ".yaml";
    private static final String MAPPER_XML_SUFFIX = ".xml";

    /** 顶层允许的键，出现清单之外的键即报错——防止拼写错误的键被静默忽略 */
    private static final List<String> TOP_LEVEL_KEYS = List.of("order", "resource", "label", "service", "kind",
            "vo-class", "entity-class", "mapper-xml", "columns", "filter-columns", "page-routes", "read-paths");
    private static final Set<String> TOP_LEVEL_KEY_SET = Set.copyOf(TOP_LEVEL_KEYS);
    private static final Set<String> FILTER_COLUMN_KEYS = Set.of("field", "column", "type", "label", "dict-key");

    /** 资源标识：规则表存量规则的键，小写字母开头，只含小写字母、数字、下划线 */
    private static final ValueFormat RESOURCE_FORMAT = new ValueFormat("[a-z][a-z0-9_]*",
            "小写字母开头、只含小写字母数字下划线的标识");
    /** 受控读路径：类全名#方法名，两段都不含空白与井号 */
    private static final ValueFormat READ_PATH_FORMAT = new ValueFormat("[^\\s#]+#[^\\s#]+", "「类全名#方法名」");
    /** 页面路由：前端路由键，以 / 开头且不含空白 */
    private static final ValueFormat PAGE_ROUTE_FORMAT = new ValueFormat("/\\S*", "以 / 开头且不含空白的路由");

    private ResourceDeclarationLoader() {
    }

    /** classpath 上全部声明文件，按展示序升序；没有任何文件时返回空清单（没有数据权限资源的服务属正常形态） */
    public static List<ResourceDeclaration> loadFromClasspath() {
        Resource[] resources;
        try {
            resources = new PathMatchingResourcePatternResolver().getResources(LOCATION_PATTERN);
        } catch (IOException e) {
            throw new ResourceDeclarationException(
                    "数据权限资源声明扫描失败：" + LOCATION_PATTERN + " " + e.getMessage(), e);
        }
        List<Loaded> loaded = new ArrayList<>();
        for (Resource resource : resources) {
            String fileName = resource.getFilename() == null ? LOCATION_PATTERN : resource.getFilename();
            try (InputStream in = resource.getInputStream()) {
                loaded.add(new Loaded(parse(fileName, decode(in.readAllBytes())), resource.getDescription()));
            } catch (IOException e) {
                throw unreadable(fileName, e);
            }
        }
        return crossCheck(loaded);
    }

    /** 单个文件；文件不存在或不是普通文件即失败 */
    public static ResourceDeclaration loadFile(Path file) {
        String fileName = String.valueOf(file.getFileName());
        if (!Files.isRegularFile(file)) {
            throw fail(fileName, "文件", "不存在或不是普通文件：" + file);
        }
        try {
            return parse(fileName, decode(Files.readAllBytes(file)));
        } catch (IOException e) {
            throw unreadable(fileName, e);
        }
    }

    /** 目录下全部 .yaml 文件，按展示序升序；目录不存在即失败。构建期守护测试用它读源码目录下的声明 */
    public static List<ResourceDeclaration> loadDirectory(Path dir) {
        if (!Files.isDirectory(dir)) {
            throw new ResourceDeclarationException("数据权限资源声明目录不存在：" + dir);
        }
        List<Loaded> loaded = new ArrayList<>();
        for (Path file : listDeclarationFiles(dir)) {
            loaded.add(new Loaded(loadFile(file), file.toString()));
        }
        return crossCheck(loaded);
    }

    // ---- 读取与 YAML 解析 ----

    private static List<Path> listDeclarationFiles(Path dir) {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(file -> String.valueOf(file.getFileName()).endsWith(FILE_SUFFIX)).sorted().toList();
        } catch (IOException e) {
            throw new ResourceDeclarationException("数据权限资源声明目录不可读：" + dir, e);
        }
    }

    /** 严格按 UTF-8 解码：声明文件含中文，编码不对要立即报错而不是带着乱码通过校验 */
    private static String decode(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
    }

    private static ResourceDeclarationException unreadable(String fileName, IOException e) {
        boolean notUtf8 = e instanceof MalformedInputException;
        return fail(fileName, "文件", notUtf8 ? "不是合法的 UTF-8 文本" : "不可读：" + e, e);
    }

    private static Map<?, ?> readSingleMapping(String fileName, String content) {
        List<Object> documents = readDocuments(fileName, content);
        if (documents.size() != 1) {
            throw fail(fileName, "文档", "必须恰含一个 YAML 文档，实际为 " + documents.size() + " 个");
        }
        Object root = documents.get(0);
        if (!(root instanceof Map<?, ?> mapping)) {
            throw fail(fileName, "顶层", "必须是键值映射，实际为 " + (root == null ? "空文档" : root.getClass().getSimpleName()));
        }
        return mapping;
    }

    private static List<Object> readDocuments(String fileName, String content) {
        Yaml yaml = newYaml();
        List<Object> documents = new ArrayList<>();
        try {
            yaml.loadAll(content).forEach(documents::add);
        } catch (DuplicateKeyException e) {
            throw fail(fileName, "YAML 语法错误", describeLine(e) + "同一键重复出现（" + e.getProblem() + "）", e);
        } catch (MarkedYAMLException e) {
            throw fail(fileName, "YAML 语法错误", describeLine(e) + e.getProblem(), e);
        } catch (YAMLException e) {
            throw fail(fileName, "YAML 语法错误", String.valueOf(e.getMessage()), e);
        }
        return documents;
    }

    /**
     * 只用安全构造器（不按文件内容实例化任意类），并显式关闭「允许重复键」——SnakeYAML 默认允许重复键且后值
     * 静默覆盖前值，写错重复的键不会被发现；这里必须让它抛 DuplicateKeyException。
     */
    private static Yaml newYaml() {
        LoaderOptions loaderOptions = new LoaderOptions();
        loaderOptions.setAllowDuplicateKeys(false);
        return new Yaml(new SafeConstructor(loaderOptions), new Representer(new DumperOptions()),
                new DumperOptions(), loaderOptions);
    }

    /** SnakeYAML 的行号从 0 起，对外按习惯报第 1 行起的行号；没有位置信息时不编造 */
    private static String describeLine(MarkedYAMLException e) {
        return e.getProblemMark() == null ? "" : "第 " + (e.getProblemMark().getLine() + 1) + " 行 ";
    }

    // ---- 单份文件：结构校验 ----

    private static ResourceDeclaration parse(String fileName, String content) {
        FileValues values = FileValues.topLevel(fileName, readSingleMapping(fileName, content));
        assertKnownKeys(values);
        List<FilterColumn> filterColumns = filterColumns(values);
        ResourceDeclaration declaration = new ResourceDeclaration(fileName,
                values.requiredPositiveInt("order"),
                assertFormat(values, "resource", RESOURCE_FORMAT),
                values.requiredString("label"),
                values.requiredString("service"),
                requiredKind(values),
                values.optionalString("vo-class"),
                values.optionalString("entity-class"),
                values.requiredStringList("columns"),
                filterColumns,
                values.optionalString("mapper-xml"),
                assertFormatForEach(values, "page-routes", PAGE_ROUTE_FORMAT),
                assertFormatForEach(values, "read-paths", READ_PATH_FORMAT));
        verifyKindKeys(declaration);
        verifyMapperXml(declaration);
        assertFileNameMatches(declaration);
        return declaration;
    }

    private static void assertKnownKeys(FileValues values) {
        for (Object key : values.root().keySet()) {
            if (!(key instanceof String text) || !TOP_LEVEL_KEY_SET.contains(text)) {
                throw values.fail("顶层", "出现未知键 " + key + "，允许的键：" + String.join("、", TOP_LEVEL_KEYS));
            }
        }
    }

    private static DeclarationKindEnum requiredKind(FileValues values) {
        String text = values.requiredString("kind");
        DeclarationKindEnum kind = DeclarationKindEnum.fromFileValue(text);
        if (kind == null) {
            throw values.fail("kind", "必须是 local、remote、column_only 之一，实际为 " + text);
        }
        return kind;
    }

    /** 随资源种类出现的键：本地与仅列级必须写 VO 类；本地必须写实体类；仅列级不得带实体类与可过滤列 */
    private static void verifyKindKeys(ResourceDeclaration d) {
        switch (d.kind()) {
            case LOCAL -> {
                requireKey(d, "vo-class", d.voClass());
                requireKey(d, "entity-class", d.entityClass());
            }
            case COLUMN_ONLY -> {
                requireKey(d, "vo-class", d.voClass());
                forbidKey(d, "entity-class", d.entityClass());
                if (!d.filterColumns().isEmpty()) {
                    throw fail(d.fileName(), "filter-columns", "column_only 资源不得声明可过滤列");
                }
            }
            case REMOTE -> {
                // 跨服务资源：提供方副本不带类名，消费方副本带 VO、实体与 mapper 文件——哪种形态合法由启动校验按应用名判定
            }
        }
    }

    private static void requireKey(ResourceDeclaration d, String key, String value) {
        if (value == null) {
            throw fail(d.fileName(), key, d.kind().getFileValue() + " 资源必须声明这个键");
        }
    }

    private static void forbidKey(ResourceDeclaration d, String key, String value) {
        if (value != null) {
            throw fail(d.fileName(), key, d.kind().getFileValue() + " 资源不得出现这个键");
        }
    }

    /** mapper 文件名：写了就必须是 mapper 目录下的纯文件名；带 VO 类且声明了可过滤列的文件必须写 */
    private static void verifyMapperXml(ResourceDeclaration d) {
        if (d.mapperXml() == null) {
            if (d.voClass() != null && !d.filterColumns().isEmpty()) {
                throw fail(d.fileName(), "mapper-xml", "声明了可过滤列的持有方副本必须写明列表 SQL 所在的 mapper 文件名");
            }
            return;
        }
        boolean plainFileName = d.mapperXml().endsWith(MAPPER_XML_SUFFIX)
                && d.mapperXml().indexOf('/') < 0 && d.mapperXml().indexOf('\\') < 0;
        if (!plainFileName) {
            throw fail(d.fileName(), "mapper-xml",
                    "必须是 mapper 目录下的文件名（以 .xml 结尾、不含路径分隔符），实际为 " + d.mapperXml());
        }
    }

    private static void assertFileNameMatches(ResourceDeclaration d) {
        String expected = d.resource() + FILE_SUFFIX;
        if (!expected.equals(d.fileName())) {
            throw fail(d.fileName(), "resource", "与文件名不一致：文件名必须是 " + expected
                    + "（文件名 = 资源标识 + .yaml），实际为 " + d.fileName());
        }
    }

    private static List<FilterColumn> filterColumns(FileValues values) {
        Object value = values.optionalValue("filter-columns");
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> items)) {
            throw values.fail("filter-columns", "必须是列表，实际为 " + value);
        }
        List<FilterColumn> columns = new ArrayList<>();
        Set<String> fields = new HashSet<>();
        for (Object item : items) {
            FilterColumn column = filterColumn(filterItemValues(values, item));
            if (!fields.add(column.field())) {
                throw values.fail("filter-columns", "字段 " + column.field() + " 重复出现");
            }
            columns.add(column);
        }
        return List.copyOf(columns);
    }

    /** 校验一项可过滤列的外形（必须是映射、不含未知键）并返回该项的取值上下文 */
    private static FileValues filterItemValues(FileValues values, Object item) {
        if (!(item instanceof Map<?, ?> mapping)) {
            throw values.fail("filter-columns", "每一项必须是含 field、column、type、label 的映射，实际为 " + item);
        }
        for (Object key : mapping.keySet()) {
            if (!(key instanceof String text) || !FILTER_COLUMN_KEYS.contains(text)) {
                throw values.fail("filter-columns", "项含未知键 " + key);
            }
        }
        return values.inSection(mapping, "filter-columns");
    }

    private static FilterColumn filterColumn(FileValues item) {
        FilterColumnTypeEnum type = filterColumnType(item, item.requiredString("type"));
        String dictKey = item.root().containsKey("dict-key") ? item.requiredString("dict-key") : null;
        return new FilterColumn(item.requiredString("field"), item.requiredString("column"), type,
                item.requiredString("label"), dictKey);
    }

    private static FilterColumnTypeEnum filterColumnType(FileValues item, String text) {
        for (FilterColumnTypeEnum type : FilterColumnTypeEnum.values()) {
            if (type.name().equals(text)) {
                return type;
            }
        }
        throw item.fail(item.at("type"), "必须是 NUMBER、STRING、DATE、DATETIME 之一，实际为 " + text);
    }

    // ---- 多份文件之间：资源标识、展示序、读路径全局唯一 ----

    private static List<ResourceDeclaration> crossCheck(List<Loaded> loaded) {
        Map<String, Loaded> byResource = new HashMap<>();
        Map<Integer, Loaded> byOrder = new HashMap<>();
        Map<String, Loaded> byReadPath = new HashMap<>();
        for (Loaded current : loaded) {
            assertResourceUnique(byResource, current);
            assertOrderUnique(byOrder, current);
            assertReadPathsUnique(byReadPath, current);
        }
        return loaded.stream().map(Loaded::declaration)
                .sorted(Comparator.comparingInt(ResourceDeclaration::order)).toList();
    }

    private static void assertResourceUnique(Map<String, Loaded> seen, Loaded current) {
        Loaded previous = seen.putIfAbsent(current.declaration().resource(), current);
        if (previous != null) {
            throw fail(current.declaration().fileName(), "resource",
                    "重复出现：" + describe(previous) + " 与 " + describe(current));
        }
    }

    private static void assertOrderUnique(Map<Integer, Loaded> seen, Loaded current) {
        Loaded previous = seen.putIfAbsent(current.declaration().order(), current);
        if (previous != null) {
            throw fail(current.declaration().fileName(), "order", "与 " + previous.declaration().fileName()
                    + " 的展示序重复（" + current.declaration().order() + "）");
        }
    }

    private static void assertReadPathsUnique(Map<String, Loaded> seen, Loaded current) {
        for (String readPath : current.declaration().readPaths()) {
            Loaded owner = seen.putIfAbsent(readPath, current);
            if (owner != null) {
                throw fail(current.declaration().fileName(), "read-paths",
                        "中的 " + readPath + " 已登记在 " + owner.declaration().fileName());
            }
        }
    }

    private static String describe(Loaded loaded) {
        return loaded.declaration().fileName() + "（" + loaded.location() + "）";
    }

    private static ResourceDeclarationException fail(String fileName, String target, String problem) {
        return new ResourceDeclarationException(MESSAGE_PREFIX + fileName + "：" + target + " " + problem);
    }

    private static ResourceDeclarationException fail(String fileName, String target, String problem, Throwable cause) {
        return new ResourceDeclarationException(MESSAGE_PREFIX + fileName + "：" + target + " " + problem, cause);
    }

    // ---- 取值辅助 ----

    private static String assertFormat(FileValues values, String key, ValueFormat format) {
        String value = values.requiredString(key);
        if (!format.pattern().matcher(value).matches()) {
            throw values.fail(values.at(key), "必须是" + format.requirement() + "，实际为 " + value);
        }
        return value;
    }

    private static List<String> assertFormatForEach(FileValues values, String key, ValueFormat format) {
        List<String> items = values.requiredStringList(key);
        for (String item : items) {
            if (!format.pattern().matcher(item).matches()) {
                throw values.fail(values.at(key), "每一项必须是" + format.requirement() + "，实际为 " + item);
            }
        }
        return items;
    }

    /** 取值格式：正则加上给人看的说明，报错时两者一起给 */
    private record ValueFormat(Pattern pattern, String requirement) {

        ValueFormat(String regex, String requirement) {
            this(Pattern.compile(regex), requirement);
        }
    }

    /** 一份文件解析结果及其来源（classpath 位置或磁盘路径），只在跨文件冲突的出错消息里用 */
    private record Loaded(ResourceDeclaration declaration, String location) {
    }

    /**
     * 单份文件的取值器：文件名进每条出错消息；section 非空表示正在取列表项（如 filter-columns 的某一项）里的值，
     * 出错时消息带上节名以便定位。字符串键取到非字符串标量（YAML 把 no、on 这类写法解析成布尔值）一律报错。
     */
    private record FileValues(String fileName, Map<?, ?> root, String section) {

        static FileValues topLevel(String fileName, Map<?, ?> root) {
            return new FileValues(fileName, root, "");
        }

        /** 切到某一节的取值上下文（nested 是列表项的映射），出错消息随之带上节名 */
        FileValues inSection(Map<?, ?> nested, String name) {
            return new FileValues(fileName, nested, name);
        }

        ResourceDeclarationException fail(String target, String problem) {
            return new ResourceDeclarationException(MESSAGE_PREFIX + fileName + "：" + target + " " + problem);
        }

        /** 键在出错消息里的叫法：列表项里的键带上节名 */
        String at(String key) {
            return section.isEmpty() ? key : section + " 的 " + key;
        }

        Object requirePresent(String key) {
            Object value = root.get(key);
            if (value == null) {
                throw fail(at(key), "缺少必填键");
            }
            return value;
        }

        String requiredString(String key) {
            return text(key, requirePresent(key));
        }

        /** 可选字符串键：没写返回 null；写了就必须有合法取值 */
        String optionalString(String key) {
            Object value = optionalValue(key);
            return value == null ? null : text(key, value);
        }

        Object optionalValue(String key) {
            if (!root.containsKey(key)) {
                return null;
            }
            Object value = root.get(key);
            if (value == null) {
                throw fail(at(key), "写了键但没有取值");
            }
            return value;
        }

        int requiredPositiveInt(String key) {
            Object value = requirePresent(key);
            if (!(value instanceof Integer number) || number <= 0) {
                throw fail(at(key), "必须是正整数，实际为 " + value);
            }
            return number;
        }

        List<String> requiredStringList(String key) {
            List<String> items = stringList(key, requirePresent(key));
            if (items.isEmpty()) {
                throw fail(at(key), "必须是非空列表");
            }
            return distinct(key, items);
        }

        private String text(String key, Object value) {
            if (!(value instanceof String text) || text.isBlank()) {
                throw fail(at(key), "必须是非空字符串，实际为 " + value + quoteHint(value));
            }
            return text;
        }

        private List<String> stringList(String key, Object value) {
            if (!(value instanceof List<?> list)) {
                throw fail(at(key), "必须是字符串列表，实际为 " + value);
            }
            List<String> items = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof String text) || text.isBlank()) {
                    throw fail(at(key), "列表元素必须是非空字符串，实际为 " + item + quoteHint(item));
                }
                items.add(text);
            }
            return items;
        }

        private List<String> distinct(String key, List<String> items) {
            Set<String> seen = new HashSet<>();
            for (String item : items) {
                if (!seen.add(item)) {
                    throw fail(at(key), "含重复项 " + item);
                }
            }
            return List.copyOf(items);
        }

        private static String quoteHint(Object value) {
            return value instanceof Boolean || value instanceof Number
                    ? "（YAML 把它解析成了非字符串，请给值加引号）" : "";
        }
    }
}
