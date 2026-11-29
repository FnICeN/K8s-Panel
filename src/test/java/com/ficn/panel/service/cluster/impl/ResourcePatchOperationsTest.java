package com.ficn.panel.service.cluster.impl;

import com.ficn.panel.client.k8s.DeploymentApi;
import com.ficn.panel.client.k8s.NodeApi;
import com.ficn.panel.client.k8s.ServiceApi;
import com.ficn.panel.exception.BusinessException;
import com.ficn.panel.exception.ErrorCode;
import com.ficn.panel.model.entity.Deployment;
import com.ficn.panel.model.entity.Service;
import com.ficn.panel.model.dto.cluster.DeploymentSpecResponse;
import com.ficn.panel.model.dto.cluster.NodeSpecResponse;
import com.ficn.panel.model.dto.cluster.ResourcePatchRequests;
import com.ficn.panel.model.dto.cluster.ServiceSpecResponse;
import com.ficn.panel.service.cluster.ResourcePatchPayloads;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ResourcePatchOperationsTest {
    @Test
    void secondBatchUsesScopedPatchesAndDryRun() {
        DeploymentApi deploymentApi = mock(DeploymentApi.class);
        DeploymentServiceImpl deployments = new DeploymentServiceImpl();
        ReflectionTestUtils.setField(deployments, "deploymentApi", deploymentApi);
        ServiceApi serviceApi = mock(ServiceApi.class);
        ServiceServiceImpl services = new ServiceServiceImpl();
        ReflectionTestUtils.setField(services, "serviceApi", serviceApi);

        var paused = ResourcePatchPayloads.paused(new ResourcePatchRequests.Paused(true, "rv"));
        when(deploymentApi.patch("token", "demo", "web", paused, true))
                .thenReturn(new DeploymentSpecResponse());
        deployments.setPaused("token", "demo", "web", new ResourcePatchRequests.Paused(true, "rv"), true);
        verify(deploymentApi).patch("token", "demo", "web", paused, true);

        DeploymentSpecResponse currentDeployment = new DeploymentSpecResponse();
        currentDeployment.setSpec(new Deployment.DeploymentSpec());
        when(deploymentApi.get("token", "demo", "web")).thenReturn(currentDeployment);
        var rolling = ResourcePatchPayloads.rollingUpdate(
                new ResourcePatchRequests.RollingUpdate(1, "25%", "rv"));
        when(deploymentApi.patch("token", "demo", "web", rolling, false))
                .thenReturn(new DeploymentSpecResponse());
        deployments.setRollingUpdate("token", "demo", "web",
                new ResourcePatchRequests.RollingUpdate(1, "25%", "rv"), false);
        verify(deploymentApi).patch("token", "demo", "web", rolling, false);

        ServiceSpecResponse currentService = new ServiceSpecResponse();
        currentService.setSpec(new Service.ServiceSpec());
        when(serviceApi.get("token", "demo", "front")).thenReturn(currentService);
        var affinity = ResourcePatchPayloads.sessionAffinity(
                new ResourcePatchRequests.SessionAffinity("ClientIP", "rv"));
        when(serviceApi.patch("token", "demo", "front", affinity, true))
                .thenReturn(new ServiceSpecResponse());
        services.setSessionAffinity("token", "demo", "front",
                new ResourcePatchRequests.SessionAffinity("ClientIP", "rv"), true);
        verify(serviceApi).patch("token", "demo", "front", affinity, true);
    }

    @Test
    void secondBatchRejectsUnsupportedTypesAndMissingResources() {
        DeploymentApi deploymentApi = mock(DeploymentApi.class);
        DeploymentServiceImpl deployments = new DeploymentServiceImpl();
        ReflectionTestUtils.setField(deployments, "deploymentApi", deploymentApi);
        ServiceApi serviceApi = mock(ServiceApi.class);
        ServiceServiceImpl services = new ServiceServiceImpl();
        ReflectionTestUtils.setField(services, "serviceApi", serviceApi);

        assertThatThrownBy(() -> deployments.setRollingUpdate("token", "demo", "missing",
                new ResourcePatchRequests.RollingUpdate(1, "25%", "rv"), true))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> services.setSessionAffinity("token", "demo", "missing",
                new ResourcePatchRequests.SessionAffinity("None", "rv"), true))
                .isInstanceOf(BusinessException.class);

        Deployment.DeploymentStrategy strategy = new Deployment.DeploymentStrategy();
        strategy.setType("Recreate");
        Deployment.DeploymentSpec deploymentSpec = new Deployment.DeploymentSpec();
        deploymentSpec.setStrategy(strategy);
        DeploymentSpecResponse recreate = new DeploymentSpecResponse();
        recreate.setSpec(deploymentSpec);
        when(deploymentApi.get("token", "demo", "recreate")).thenReturn(recreate);
        assertThatThrownBy(() -> deployments.setRollingUpdate("token", "demo", "recreate",
                new ResourcePatchRequests.RollingUpdate(1, "25%", "rv"), true))
                .isInstanceOf(BusinessException.class);

        Service.ServiceSpec serviceSpec = new Service.ServiceSpec();
        serviceSpec.setType("ExternalName");
        ServiceSpecResponse external = new ServiceSpecResponse();
        external.setSpec(serviceSpec);
        when(serviceApi.get("token", "demo", "external")).thenReturn(external);
        assertThatThrownBy(() -> services.setSessionAffinity("token", "demo", "external",
                new ResourcePatchRequests.SessionAffinity("ClientIP", "rv"), true))
                .isInstanceOf(BusinessException.class);

        var conflict = new BusinessException(ErrorCode.CONFLICT_ERROR);
        when(deploymentApi.patch("token", "demo", "conflict",
                ResourcePatchPayloads.paused(new ResourcePatchRequests.Paused(true, "rv")), false))
                .thenThrow(conflict);
        assertThatThrownBy(() -> deployments.setPaused("token", "demo", "conflict",
                new ResourcePatchRequests.Paused(true, "rv"), false)).isSameAs(conflict);
    }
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
