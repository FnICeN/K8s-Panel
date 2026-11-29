package com.ficn.panel.service.cluster;

import com.ficn.panel.model.dto.cluster.DeploymentSpecResponse;
import com.ficn.panel.model.dto.cluster.K8sListResponse;
import com.ficn.panel.model.dto.cluster.ResourcePatchRequests;
import com.ficn.panel.model.entity.vo.DeploymentVO;
import com.ficn.panel.model.entity.vo.EventVO;
import com.ficn.panel.model.entity.vo.PodVO;

public interface DeploymentService {
    K8sListResponse<DeploymentVO> getDeployments(String token);

    K8sListResponse<DeploymentVO> getDeployments(String token, String namespace);

    DeploymentSpecResponse getDeployment(String token, String namespace, String deploymentName);

    DeploymentSpecResponse createDeployment(String token, String yaml);

    DeploymentSpecResponse createDeployment(String token, String yaml, boolean dryRun);

    String getDeploymentAllSpec(String token, String namespace, String deploymentName);

    K8sListResponse<PodVO> getDeploymentPods(String token, String namespace, String deploymentName);

    String getDeploymentLog(String token, String namespace, String deploymentName, String podName,
                            String container, Integer tailLines);

    K8sListResponse<EventVO> getDeploymentEvents(String token, String namespace, String deploymentName);

    void deleteDeployment(String token, String namespace, String deploymentName);

    DeploymentSpecResponse setReplicas(String token, String namespace, String deploymentName,
                                       ResourcePatchRequests.Replicas request, boolean dryRun);

    DeploymentSpecResponse editAnnotation(String token, String namespace, String deploymentName,
                                           ResourcePatchRequests.Annotation request, boolean dryRun);

    DeploymentSpecResponse setPaused(String token, String namespace, String deploymentName,
                                     ResourcePatchRequests.Paused request, boolean dryRun);

    DeploymentSpecResponse setRollingUpdate(String token, String namespace, String deploymentName,
                                            ResourcePatchRequests.RollingUpdate request, boolean dryRun);
}
