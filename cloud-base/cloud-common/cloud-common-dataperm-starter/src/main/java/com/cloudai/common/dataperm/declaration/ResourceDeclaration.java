package com.cloudai.common.dataperm.declaration;

import com.cloudai.common.dataperm.domain.FilterColumn;

import java.util.List;

/**
 * 一份声明文件解析后的内容。fileName 是文件名（等于资源标识加 .yaml），出错消息靠它定位到文件；
 * voClass、entityClass、mapperXml 是可选键，文件里没写时为 null；四个清单永不为 null（没写是空列表）。
 */
public record ResourceDeclaration(String fileName, int order, String resource, String label, String service,
        DeclarationKindEnum kind, String voClass, String entityClass, List<String> columns,
        List<FilterColumn> filterColumns, String mapperXml, List<String> pageRoutes, List<String> readPaths) {
}
