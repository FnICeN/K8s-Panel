package com.ficn.panel.service.cluster;

import com.ficn.panel.exception.BusinessException;
import com.ficn.panel.exception.ErrorCode;
import com.ficn.panel.model.dto.cluster.ResourcePatchRequests;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

public final class ResourcePatchPayloads {
    private ResourcePatchPayloads() {
    }

    public static Map<String, Object> replicas(ResourcePatchRequests.Replicas request) {
        if (request == null || request.replicas() == null || request.replicas() < 0) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "副本数必须是非负整数");
        }
        return Map.of("metadata", version(request.resourceVersion()),
                "spec", Map.of("replicas", request.replicas()));
    }

    public static Map<String, Object> schedulability(ResourcePatchRequests.Schedulability request) {
        if (request == null || request.unschedulable() == null) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "节点调度状态不能为空");
        }
        return Map.of("metadata", version(request.resourceVersion()),
                "spec", Map.of("unschedulable", request.unschedulable()));
    }

    public static Map<String, Object> annotation(ResourcePatchRequests.Annotation request) {
        if (request == null || !StringUtils.hasText(request.key())) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "注解键不能为空");
        }
        String key = request.key();
        if (key.startsWith("kubernetes.io/") || key.startsWith("k8s.io/")) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "不能编辑 Kubernetes 保留前缀的注解");
        }
        boolean remove = Boolean.TRUE.equals(request.remove());
        if ((!remove && request.value() == null) || (remove && request.value() != null)) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "注解修改需提供值，删除时不能提供值");
        }
        Map<String, Object> annotations = new LinkedHashMap<>();
        annotations.put(key, remove ? null : request.value());
        Map<String, Object> metadata = new LinkedHashMap<>(version(request.resourceVersion()));
        metadata.put("annotations", annotations);
        return Map.of("metadata", metadata);
    }

    private static Map<String, Object> version(String resourceVersion) {
        if (!StringUtils.hasText(resourceVersion)) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "resourceVersion 不能为空");
        }
        return Map.of("resourceVersion", resourceVersion);
    }
}
