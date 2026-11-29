package com.ficn.panel.service.cluster.impl;

import com.ficn.panel.client.k8s.ServiceApi;
import com.ficn.panel.exception.BusinessException;
import com.ficn.panel.exception.ErrorCode;
import com.ficn.panel.model.dto.cluster.K8sListResponse;
import com.ficn.panel.model.dto.cluster.ResourcePatchRequests;
import com.ficn.panel.model.dto.cluster.ServiceSpecResponse;
import com.ficn.panel.model.entity.vo.ServiceVO;
import com.ficn.panel.parser.K8sResourceYamlParser;
import com.ficn.panel.service.cluster.ServiceService;
import com.ficn.panel.service.cluster.ResourcePatchPayloads;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

@Service
public class ServiceServiceImpl implements ServiceService {
    @Resource
    private ServiceApi serviceApi;

    @Override
    public K8sListResponse<ServiceVO> getServices(String token, String namespace) {
        return serviceApi.listByNamespace(token, namespace);
    }

    @Override
    public ServiceSpecResponse getService(String token, String namespace, String serviceName) {
        return serviceApi.get(token, namespace, serviceName);
    }

    @Override
    public ServiceSpecResponse createService(String token, String yaml) {
        return createService(token, yaml, false);
    }

    @Override
    public ServiceSpecResponse createService(String token, String yaml, boolean dryRun) {
        K8sResourceYamlParser.ParsedResource resource =
                K8sResourceYamlParser.parseNamespaced(yaml, "Service", "v1");
        return dryRun
                ? serviceApi.create(token, resource.namespace(), resource.body(), true)
                : serviceApi.create(token, resource.namespace(), resource.body());
    }

    @Override
    public String getServiceAllSpec(String token, String namespace, String serviceName) {
        return serviceApi.getYaml(token, namespace, serviceName);
    }

    @Override
    public void deleteService(String token, String namespace, String serviceName) {
        serviceApi.delete(token, namespace, serviceName);
    }

    @Override
    public ServiceSpecResponse setSessionAffinity(String token, String namespace, String serviceName,
                                                  ResourcePatchRequests.SessionAffinity request, boolean dryRun) {
        var payload = ResourcePatchPayloads.sessionAffinity(request);
        ServiceSpecResponse current = serviceApi.get(token, namespace, serviceName);
        if (current == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "Service 不存在");
        }
        if (current.getSpec() != null && "ExternalName".equals(current.getSpec().getType())) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "ExternalName Service 不支持会话保持");
        }
        ServiceSpecResponse result = serviceApi.patch(token, namespace, serviceName, payload, dryRun);
        if (result == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND_ERROR, "Service 不存在");
        }
        return result;
    }
}
