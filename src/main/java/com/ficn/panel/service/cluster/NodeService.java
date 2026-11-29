package com.ficn.panel.service.cluster;

import com.ficn.panel.model.dto.cluster.K8sListResponse;
import com.ficn.panel.model.dto.cluster.NodeSpecResponse;
import com.ficn.panel.model.dto.cluster.ResourcePatchRequests;
import com.ficn.panel.model.entity.vo.NodeMetricsVO;
import com.ficn.panel.model.entity.vo.NodeVO;

public interface NodeService {
    K8sListResponse<NodeVO> getNodes(String token);
    K8sListResponse<NodeMetricsVO> getNodeMetrics(String token);
    NodeSpecResponse getNodeSpec(String token, String nodeName);
    String getNodeAllSpec(String token, String nodeName);
    NodeSpecResponse setSchedulability(String token, String nodeName,
                                       ResourcePatchRequests.Schedulability request, boolean dryRun);
    NodeSpecResponse editAnnotation(String token, String nodeName,
                                    ResourcePatchRequests.Annotation request, boolean dryRun);
}
