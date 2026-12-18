package com.ficn.panel.service.cluster.impl;

import com.ficn.panel.client.k8s.PodApi;
import com.ficn.panel.client.k8s.NodeApi;
import com.ficn.panel.exception.BusinessException;
import com.ficn.panel.model.dto.cluster.NodeSpecResponse;
import com.ficn.panel.model.dto.cluster.PodSpecResponse;
import com.ficn.panel.model.entity.Node;
import com.ficn.panel.model.entity.ObjectMeta;
import com.ficn.panel.model.entity.Pod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
class PodServiceImplTest {

    @Mock
    private PodApi podApi;

    @Mock
    private NodeApi nodeApi;

    private PodServiceImpl podService;

    @BeforeEach
    void setUp() {
        podService = new PodServiceImpl();
        ReflectionTestUtils.setField(podService, "podApi", podApi);
        ReflectionTestUtils.setField(podService, "nodeApi", nodeApi);
    }

    @Test
    void deletePodDelegatesSinglePodDeletionWithoutChangingDeployment() {
        when(podApi.get("token", "demo", "web-1")).thenReturn(new PodSpecResponse());

        podService.deletePod("token", "demo", "web-1");

        verify(podApi).get("token", "demo", "web-1");
        verify(podApi).delete("token", "demo", "web-1");
    }

    @Test
    void deletePodRejectsMissingPod() {
        assertThatThrownBy(() -> podService.deletePod("token", "demo", "missing"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Pod 不存在");
        verify(podApi, only()).get("token", "demo", "missing");
    }

    @Test
    void forceDeleteRequiresTerminatingPodOnOfflineNodeAndPreservesUid() {
        when(podApi.get("token", "demo", "web-1")).thenReturn(pod("uid-1", "2026-12-17T05:55:27Z"));
        when(nodeApi.get("token", "worker-1")).thenReturn(node("Unknown"));

        podService.forceDeletePod("token", "demo", "web-1", "uid-1");

        verify(podApi).forceDelete("token", "demo", "web-1", "uid-1");
    }

    @Test
    void forceDeleteRejectsStaleUid() {
        when(podApi.get("token", "demo", "web-1")).thenReturn(pod("new-uid", "2026-12-17T05:55:27Z"));

        assertThatThrownBy(() -> podService.forceDeletePod("token", "demo", "web-1", "old-uid"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Pod 已变化");
        verify(podApi, never()).forceDelete(eq("token"), eq("demo"), eq("web-1"), eq("old-uid"));
    }

    @Test
    void forceDeleteRejectsPodNotDeletingOrNodeStillReady() {
        when(podApi.get("token", "demo", "web-1"))
                .thenReturn(pod("uid-1", null), pod("uid-1", "2026-12-17T05:55:27Z"));
        assertThatThrownBy(() -> podService.forceDeletePod("token", "demo", "web-1", "uid-1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("尚未进入 Terminating");

        when(nodeApi.get("token", "worker-1")).thenReturn(node("True"));
        assertThatThrownBy(() -> podService.forceDeletePod("token", "demo", "web-1", "uid-1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("未显示为失联");
        verify(podApi, never()).forceDelete(eq("token"), eq("demo"), eq("web-1"), eq("uid-1"));
    }

    @Test
    void forceDeleteRejectsPodWithFinalizer() {
        PodSpecResponse pod = pod("uid-1", "2026-12-17T05:55:27Z");
        pod.getMetadata().setFinalizers(List.of("example.com/cleanup"));
        when(podApi.get("token", "demo", "web-1")).thenReturn(pod);

        assertThatThrownBy(() -> podService.forceDeletePod("token", "demo", "web-1", "uid-1"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("finalizer");
        verify(podApi, never()).forceDelete(eq("token"), eq("demo"), eq("web-1"), eq("uid-1"));
    }

    private static PodSpecResponse pod(String uid, String deletionTimestamp) {
        PodSpecResponse pod = new PodSpecResponse();
        ObjectMeta metadata = new ObjectMeta();
        metadata.setUid(uid);
        metadata.setDeletionTimestamp(deletionTimestamp);
        pod.setMetadata(metadata);
        Pod.PodSpec spec = new Pod.PodSpec();
        spec.setNodeName("worker-1");
        pod.setSpec(spec);
        return pod;
    }

    private static NodeSpecResponse node(String readyStatus) {
        NodeSpecResponse node = new NodeSpecResponse();
        Node.NodeStatus status = new Node.NodeStatus();
        Node.NodeStatus.Condition ready = new Node.NodeStatus.Condition();
        ready.setType("Ready");
        ready.setStatus(readyStatus);
        status.setConditions(List.of(ready));
        node.setStatus(status);
        return node;
    }

    @Test
    void createPodParsesYamlAndRemovesServerManagedFields() {
        when(podApi.create(eq("token"), eq("demo"), org.mockito.ArgumentMatchers.any()))
                .thenReturn(new PodSpecResponse());
        String yaml = """
                apiVersion: v1
                kind: Pod
                metadata:
                  name: nginx
                  namespace: demo
                  uid: old-uid
                  resourceVersion: "123"
                  generation: 1
                  creationTimestamp: "2026-05-26T00:00:00Z"
                  managedFields: []
                  selfLink: /api/v1/namespaces/demo/pods/nginx
                spec:
                  containers:
                    - name: nginx
                      image: nginx:latest
                status:
                  phase: Running
                """;

        podService.createPod("token", yaml);

        ArgumentCaptor<Object> bodyCaptor = ArgumentCaptor.forClass(Object.class);
        verify(podApi).create(eq("token"), eq("demo"), bodyCaptor.capture());
        Map<?, ?> body = (Map<?, ?>) bodyCaptor.getValue();
        Map<?, ?> metadata = (Map<?, ?>) body.get("metadata");
        assertThat(body.containsKey("status")).isFalse();
        assertThat(metadata.containsKey("uid")).isFalse();
        assertThat(metadata.containsKey("resourceVersion")).isFalse();
        assertThat(metadata.containsKey("generation")).isFalse();
        assertThat(metadata.containsKey("creationTimestamp")).isFalse();
        assertThat(metadata.containsKey("managedFields")).isFalse();
        assertThat(metadata.containsKey("selfLink")).isFalse();
        assertThat(metadata.get("name")).isEqualTo("nginx");
        assertThat(metadata.get("namespace")).isEqualTo("demo");
    }

    @Test
    void createPodPassesDryRunToKubernetesApi() {
        String yaml = """
                apiVersion: v1
                kind: Pod
                metadata:
                  name: nginx
                  namespace: demo
                spec:
                  containers:
                    - name: nginx
                      image: nginx:latest
                """;

        podService.createPod("token", yaml, true);

        verify(podApi).create(eq("token"), eq("demo"), org.mockito.ArgumentMatchers.any(), eq(true));
    }

    @Test
    void createPodRejectsMissingNamespace() {
        String yaml = """
                apiVersion: v1
                kind: Pod
                metadata:
                  name: nginx
                spec:
                  containers:
                    - name: nginx
                      image: nginx:latest
                """;

        assertThatThrownBy(() -> podService.createPod("token", yaml))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("namespace 不能为空");
    }

    @Test
    void createPodRejectsBlankYaml() {
        assertThatThrownBy(() -> podService.createPod("token", "  "))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("YAML 配置不能为空");
    }

    @Test
    void createPodRejectsNonPodResource() {
        String yaml = """
                apiVersion: v1
                kind: Service
                metadata:
                  name: nginx
                  namespace: demo
                """;

        assertThatThrownBy(() -> podService.createPod("token", yaml))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("资源类型 kind 必须是 Pod");
    }

    @Test
    void createPodRejectsMultipleYamlDocuments() {
        String yaml = """
                apiVersion: v1
                kind: Pod
                metadata:
                  name: nginx
                  namespace: demo
                ---
                apiVersion: v1
                kind: Pod
                metadata:
                  name: busybox
                  namespace: demo
                """;

        assertThatThrownBy(() -> podService.createPod("token", yaml))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("只支持部署单个 Pod YAML 文档");
    }
}
