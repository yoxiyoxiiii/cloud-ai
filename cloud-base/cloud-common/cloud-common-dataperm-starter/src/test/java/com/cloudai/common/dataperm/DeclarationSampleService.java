package com.cloudai.common.dataperm;

import com.cloudai.common.dataperm.annotation.DataPermEvaluate;

import java.util.List;

/**
 * 校验器测试夹具：受控读路径所在的 Service 样例。三个资源（leave、bpmn_approval、user）各有一对带求值标注的读方法；
 * listAll 不带标注；export 有两个重载、其中一个带标注；pageMine 带的是 bpmn_approval 的标注（拿 leave 核对会不一致）。
 */
public class DeclarationSampleService {

    public static final String RESOURCE = "leave";

    @DataPermEvaluate(resource = RESOURCE, operation = "LIST")
    public List<String> pageList() {
        return List.of();
    }

    @DataPermEvaluate(resource = RESOURCE, operation = "DETAIL", businessKey = "#p0")
    public String findById(Long id) {
        return "sample";
    }

    @DataPermEvaluate(resource = "bpmn_approval", operation = "LIST")
    public List<String> pageMine() {
        return List.of();
    }

    @DataPermEvaluate(resource = "bpmn_approval", operation = "DETAIL", businessKey = "#p0")
    public String findApproval(Long id) {
        return "sample";
    }

    @DataPermEvaluate(resource = "user", operation = "LIST")
    public List<String> pageUsers() {
        return List.of();
    }

    @DataPermEvaluate(resource = "user", operation = "DETAIL", businessKey = "#p0")
    public String findUser(Long id) {
        return "sample";
    }

    public List<String> listAll() {
        return List.of();
    }

    @DataPermEvaluate(resource = RESOURCE, operation = "LIST")
    public List<String> export(Long userId) {
        return List.of();
    }

    public List<String> export(Long userId, int limit) {
        return List.of();
    }
}
