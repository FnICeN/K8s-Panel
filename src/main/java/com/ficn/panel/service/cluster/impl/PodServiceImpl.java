package com.ficn.panel.service.cluster.impl;

import com.ficn.panel.client.k8s.PodApi;
import com.ficn.panel.client.k8s.NodeApi;
import com.ficn.panel.exception.BusinessException;
import com.ficn.panel.exception.ErrorCode;
import com.ficn.panel.model.dto.cluster.K8sListResponse;
import com.ficn.panel.model.dto.cluster.PodEphemeralContainersPatchResponse;
import com.ficn.panel.model.dto.cluster.PodSpecResponse;
import com.ficn.panel.model.entity.vo.PodVO;
import com.ficn.panel.parser.K8sResourceYamlParser;
import com.ficn.panel.service.cluster.PodService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import java.util.List;
import java.util.Map;

@Service
public class PodServiceImpl implements PodService {
    @Resource
    private PodApi podApi;

    @Resource
    private NodeApi nodeApi;

    @Override
    public K8sListResponse<PodVO> getPods(String token, String namespace) {
        return podApi.listByNamespace(token, namespace);
    }

    @Override
    public PodSpecResponse getPod(String token, String namespace, String podName) {
        return podApi.get(token, namespace, podName);
    }

    @Override
    public PodSpecResponse createPod(String token, String yaml) {
        return createPod(token, yaml, false);
    }

    @Override
    public PodSpecResponse createPod(String token, String yaml, boolean dryRun) {
        K8sResourceYamlParser.ParsedResource resource =
                K8sResourceYamlParser.parseNamespaced(yaml, "Pod", "v1");
        return dryRun
                ? podApi.create(token, resource.namespace(), resource.body(), true)
                : podApi.create(token, resource.namespace(), resource.body());
    }

    @Override
    public String getPodAllSpec(String token, String namespace, String podName) {
        return podApi.getYaml(token, namespace, podName);
    }

    @Override
    public String getPodLog(String token, String namespace, String podName, String container, Integer tailLines) {
        return podApi.getLog(token, namespace, podName, container, tailLines);
    }

    @Override
    public void deletePod(String token, String namespace, String podName) {
        if (podApi.get(token, namespace, podName) == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "Pod 不存在");
        }
        podApi.delete(token, namespace, podName);
    }

    @Override
    public void forceDeletePod(String token, String namespace, String podName, String expectedUid) {
        if (expectedUid == null || expectedUid.isBlank()) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "必须提供待清理 Pod 的 UID");
        }
        PodSpecResponse pod = podApi.get(token, namespace, podName);
        if (pod == null || pod.getMetadata() == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "Pod 不存在");
        }
        if (!expectedUid.equals(pod.getMetadata().getUid())) {
            throw new BusinessException(ErrorCode.CONFLICT_ERROR, "Pod 已变化，请刷新后重试");
        }
        if (pod.getMetadata().getDeletionTimestamp() == null) {
            throw new BusinessException(ErrorCode.CONFLICT_ERROR, "Pod 尚未进入 Terminating 状态");
        }
        if (pod.getMetadata().getFinalizers() != null && !pod.getMetadata().getFinalizers().isEmpty()) {
            throw new BusinessException(ErrorCode.CONFLICT_ERROR, "Pod 存在 finalizer，请先处理阻塞删除的控制器");
        }
        String nodeName = pod.getSpec() == null ? null : pod.getSpec().getNodeName();
        if (nodeName == null || nodeName.isBlank()) {
            throw new BusinessException(ErrorCode.CONFLICT_ERROR, "Pod 未分配到节点，不能执行失联节点清理");
        }
        var node = nodeApi.get(token, nodeName);
        if (node == null || node.getStatus() == null || node.getStatus().getConditions() == null) {
            throw new BusinessException(ErrorCode.CONFLICT_ERROR, "无法确认节点状态，请刷新后重试");
        }
        boolean nodeOffline = node.getStatus().getConditions().stream()
                .anyMatch(condition -> "Ready".equals(condition.getType())
                        && ("False".equals(condition.getStatus()) || "Unknown".equals(condition.getStatus())));
        if (!nodeOffline) {
            throw new BusinessException(ErrorCode.CONFLICT_ERROR, "节点当前未显示为失联，不能强制移除 Pod");
        }
        podApi.forceDelete(token, namespace, podName, expectedUid);
    }

    @Override
    public PodEphemeralContainersPatchResponse patchEphemeralContainers(String token, String namespace,
            String podName, Map<String, Object> patch, boolean dryRun) {
        if (patch == null || patch.size() != 1 || !(patch.get("spec") instanceof Map<?, ?> spec)
                || spec.size() != 1 || !(spec.get("ephemeralContainers") instanceof List<?> containers)
                || containers.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR,
                    "补丁仅允许非空的 spec.ephemeralContainers 列表");
        }
        for (Object item : containers) {
            if (!(item instanceof Map<?, ?> container)
                    || !(container.get("name") instanceof String name) || name.isBlank()
                    || !(container.get("image") instanceof String image) || image.isBlank()) {
                throw new BusinessException(ErrorCode.PARAMS_ERROR, "临时容器必须包含 name 和 image");
            }
        }
        Map<String, Object> result = podApi.patchEphemeralContainers(token, namespace, podName, patch, dryRun);
        if (result == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "Pod 不存在或临时容器子资源不可用");
        }
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setPrettyFlow(true);
        return new PodEphemeralContainersPatchResponse(result, new Yaml(options).dumpAsMap(result));
    }
}
