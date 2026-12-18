package com.ficn.panel.client.k8s;

import com.ficn.panel.exception.BusinessException;
import com.ficn.panel.exception.ErrorCode;
import com.ficn.panel.model.dto.cluster.K8sListResponse;
import com.ficn.panel.model.entity.vo.PodVO;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.core.ParameterizedTypeReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import org.mockito.ArgumentCaptor;
import java.util.Map;

class PodApiTest {
    @Test
    void deleteTargetsOnlyTheNamedPod() {
        K8sHttpClient client = mock(K8sHttpClient.class);

        new PodApi(client).delete("token", "demo", "web-1");

        verify(client, only()).delete("token", "/api/v1/namespaces/demo/pods/web-1");
    }

    @Test
    void forceDeleteUsesZeroGracePeriodAndUidPrecondition() {
        K8sHttpClient client = mock(K8sHttpClient.class);
        new PodApi(client).forceDelete("token", "demo", "web-1", "uid-1");

        ArgumentCaptor<Object> body = ArgumentCaptor.forClass(Object.class);
        verify(client).delete(eq("token"), eq("/api/v1/namespaces/demo/pods/web-1"), body.capture());
        assertThat(body.getValue()).isEqualTo(Map.of(
                "apiVersion", "v1", "kind", "DeleteOptions", "gracePeriodSeconds", 0,
                "preconditions", Map.of("uid", "uid-1")));
    }


    @Test
    void getLogMakesOneDirectKubernetesRequest() {
        K8sHttpClient client = mock(K8sHttpClient.class);
        String path = "/api/v1/namespaces/demo/pods/web-1/log?container=app&tailLines=500";
        when(client.getText("token", path)).thenReturn("line one");

        String logs = new PodApi(client).getLog("token", "demo", "web-1", "app", 500);

        assertThat(logs).isEqualTo("line one");
        verify(client, only()).getText("token", path);
    }

    @Test
    void listByNodeMakesOneClusterWidePodsRequestWithFieldSelector() {
        K8sHttpClient client = mock(K8sHttpClient.class);
        String path = "/api/v1/pods?fieldSelector=spec.nodeName%3Dworker-1";
        K8sListResponse<PodVO> expected = new K8sListResponse<>();
        when(client.get(eq("token"), eq(path),
                ArgumentMatchers.<ParameterizedTypeReference<K8sListResponse<PodVO>>>any()))
                .thenReturn(expected);

        K8sListResponse<PodVO> result = new PodApi(client).listByNode("token", "worker-1");

        assertThat(result).isSameAs(expected);
        verify(client, only()).get(eq("token"), eq(path),
                ArgumentMatchers.<ParameterizedTypeReference<K8sListResponse<PodVO>>>any());
    }

    @Test
    void listByNodeRejectsInvalidNodeNameBeforeRequestingKubernetes() {
        K8sHttpClient client = mock(K8sHttpClient.class);

        assertThatThrownBy(() -> new PodApi(client).listByNode("token", "worker-1,metadata.name=x"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ErrorCode.PARAMS_ERROR.getCode()));
        assertThatThrownBy(() -> new PodApi(client).listByNode("token", " "))
                .isInstanceOf(BusinessException.class);

        verifyNoInteractions(client);
    }
}
