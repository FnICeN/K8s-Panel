package com.ficn.panel.service.cluster.impl;

import com.ficn.panel.client.k8s.DeploymentApi;
import com.ficn.panel.client.k8s.NodeApi;
import com.ficn.panel.exception.BusinessException;
import com.ficn.panel.model.dto.cluster.DeploymentSpecResponse;
import com.ficn.panel.model.dto.cluster.NodeSpecResponse;
import com.ficn.panel.model.dto.cluster.ResourcePatchRequests;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ResourcePatchOperationsTest {
    @Test
    void passesDryRunAndScopedPatchToDeploymentAndNodeApis() {
        DeploymentApi deploymentApi = mock(DeploymentApi.class);
        DeploymentServiceImpl deployments = new DeploymentServiceImpl();
        ReflectionTestUtils.setField(deployments, "deploymentApi", deploymentApi);
        NodeApi nodeApi = mock(NodeApi.class);
        NodeServiceImpl nodes = new NodeServiceImpl();
        ReflectionTestUtils.setField(nodes, "nodeApi", nodeApi);

        Map<String, Object> replicas = Map.of("metadata", Map.of("resourceVersion", "rv"),
                "spec", Map.of("replicas", 3));
        when(deploymentApi.patch("token", "demo", "web", replicas, true))
                .thenReturn(new DeploymentSpecResponse());
        deployments.setReplicas("token", "demo", "web", new ResourcePatchRequests.Replicas(3, "rv"), true);
        verify(deploymentApi).patch("token", "demo", "web", replicas, true);

        Map<String, Object> schedulability = Map.of("metadata", Map.of("resourceVersion", "rv"),
                "spec", Map.of("unschedulable", true));
        when(nodeApi.patch("token", "worker", schedulability, false)).thenReturn(new NodeSpecResponse());
        nodes.setSchedulability("token", "worker",
                new ResourcePatchRequests.Schedulability(true, "rv"), false);
        verify(nodeApi).patch("token", "worker", schedulability, false);
    }

    @Test
    void missingResourcesProduceNotFoundErrors() {
        DeploymentServiceImpl deployments = new DeploymentServiceImpl();
        ReflectionTestUtils.setField(deployments, "deploymentApi", mock(DeploymentApi.class));
        NodeServiceImpl nodes = new NodeServiceImpl();
        ReflectionTestUtils.setField(nodes, "nodeApi", mock(NodeApi.class));

        assertThatThrownBy(() -> deployments.editAnnotation("token", "demo", "missing",
                new ResourcePatchRequests.Annotation("example.com/owner", "ops", false, "rv"), true))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> nodes.editAnnotation("token", "missing",
                new ResourcePatchRequests.Annotation("example.com/owner", null, true, "rv"), false))
                .isInstanceOf(BusinessException.class);
    }
}
