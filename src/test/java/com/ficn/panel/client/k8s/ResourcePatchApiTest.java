package com.ficn.panel.client.k8s;

import com.ficn.panel.model.dto.cluster.DeploymentSpecResponse;
import com.ficn.panel.model.dto.cluster.NodeSpecResponse;
import com.ficn.panel.model.dto.cluster.ServiceSpecResponse;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ResourcePatchApiTest {
    @Test
    void servicePatchUsesEncodedPathAndDryRunAll() {
        K8sHttpClient http = mock(K8sHttpClient.class);
        ServiceApi services = new ServiceApi(http);
        Map<String, Object> patch = Map.of("metadata", Map.of("resourceVersion", "rv"),
                "spec", Map.of("sessionAffinity", "ClientIP"));

        services.patch("token", "team a", "front end", patch, true);
        verify(http).patchMerge("token", "/api/v1/namespaces/team%20a/services/front%20end?dryRun=All",
                patch, ServiceSpecResponse.class);
    }
    @Test
    void nodeAndDeploymentPatchUseResourcePathsAndDryRunOnlyWhenRequested() {
        K8sHttpClient http = mock(K8sHttpClient.class);
        NodeApi nodes = new NodeApi(http);
        DeploymentApi deployments = new DeploymentApi(http);
        Map<String, Object> patch = Map.of("metadata", Map.of("resourceVersion", "rv"));

        nodes.patch("token", "worker 1", patch, true);
        verify(http).patchMerge("token", "/api/v1/nodes/worker%201?dryRun=All",
                patch, NodeSpecResponse.class);

        deployments.patch("token", "team a", "web", patch, false);
        verify(http).patchMerge("token", "/apis/apps/v1/namespaces/team%20a/deployments/web",
                patch, DeploymentSpecResponse.class);
    }
}
