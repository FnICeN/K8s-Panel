package com.ficn.panel.client.k8s;

import com.ficn.panel.model.dto.cluster.DeploymentSpecResponse;
import com.ficn.panel.model.dto.cluster.NodeSpecResponse;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ResourcePatchApiTest {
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
