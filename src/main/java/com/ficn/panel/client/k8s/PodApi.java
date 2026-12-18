package com.ficn.panel.client.k8s;

import com.ficn.panel.model.dto.cluster.K8sListResponse;
import com.ficn.panel.model.dto.cluster.PodSpecResponse;
import com.ficn.panel.model.entity.vo.PodVO;
import lombok.RequiredArgsConstructor;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
@RequiredArgsConstructor
public class PodApi {

    private final K8sHttpClient k8sHttpClient;

    public K8sListResponse<PodVO> listAll(String token) {
        return k8sHttpClient.get(token, K8sApiPaths.PODS, new ParameterizedTypeReference<>() {
        });
    }

    public K8sListResponse<PodVO> listByNamespace(String token, String namespace) {
        return k8sHttpClient.get(token, K8sApiPaths.namespacePods(namespace), new ParameterizedTypeReference<>() {
        });
    }

    public K8sListResponse<PodVO> listByNode(String token, String nodeName) {
        return k8sHttpClient.get(token, K8sApiPaths.nodePods(nodeName), new ParameterizedTypeReference<>() {
        });
    }

    public PodSpecResponse get(String token, String namespace, String podName) {
        return k8sHttpClient.get(token, K8sApiPaths.pod(namespace, podName), PodSpecResponse.class);
    }

    public PodSpecResponse create(String token, String namespace, Object body) {
        return k8sHttpClient.post(token, K8sApiPaths.namespacePods(namespace), body, PodSpecResponse.class);
    }

    public PodSpecResponse create(String token, String namespace, Object body, boolean dryRun) {
        return k8sHttpClient.post(token, K8sApiPaths.withDryRun(K8sApiPaths.namespacePods(namespace), dryRun), body, PodSpecResponse.class);
    }

    public String getYaml(String token, String namespace, String podName) {
        return k8sHttpClient.getYaml(token, K8sApiPaths.pod(namespace, podName));
    }

    public String getLog(String token, String namespace, String podName, String container, Integer tailLines) {
        return k8sHttpClient.getText(token, K8sApiPaths.podLog(namespace, podName, container, tailLines));
    }

    public void delete(String token, String namespace, String podName) {
        k8sHttpClient.delete(token, K8sApiPaths.pod(namespace, podName));
    }

    public void forceDelete(String token, String namespace, String podName, String uid) {
        k8sHttpClient.delete(token, K8sApiPaths.pod(namespace, podName), Map.of(
                "apiVersion", "v1",
                "kind", "DeleteOptions",
                "gracePeriodSeconds", 0,
                "preconditions", Map.of("uid", uid)));
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> patchEphemeralContainers(String token, String namespace, String podName,
                                                         Object patch, boolean dryRun) {
        return k8sHttpClient.patchMerge(token,
                K8sApiPaths.withDryRun(K8sApiPaths.podEphemeralContainers(namespace, podName), dryRun),
                patch, Map.class);
    }
}
