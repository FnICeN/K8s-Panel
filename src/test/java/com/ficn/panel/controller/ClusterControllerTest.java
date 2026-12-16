package com.ficn.panel.controller;

import com.ficn.panel.common.BaseResponse;
import com.ficn.panel.exception.BusinessException;
import com.ficn.panel.exception.ErrorCode;
import com.ficn.panel.model.dto.cluster.K8sListResponse;
import com.ficn.panel.model.entity.User;
import com.ficn.panel.model.entity.vo.PodVO;
import com.ficn.panel.service.cluster.NodeService;
import com.ficn.panel.service.user.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClusterControllerTest {

    @Mock
    private UserService userService;
    @Mock
    private NodeService nodeService;

    private ClusterController clusterController;

    @BeforeEach
    void setUp() {
        clusterController = new ClusterController();
        ReflectionTestUtils.setField(clusterController, "userService", userService);
        ReflectionTestUtils.setField(clusterController, "nodeService", nodeService);
    }

    @Test
    void getNodePodsUsesLoginUserTokenAndReturnsPodList() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        User user = new User("access-token", "id-token");
        K8sListResponse<PodVO> expected = new K8sListResponse<>();
        expected.setItems(List.of(new PodVO()));
        when(userService.getLoginUser(request)).thenReturn(user);
        when(nodeService.getNodePods("id-token", "worker-1")).thenReturn(expected);

        BaseResponse<K8sListResponse<PodVO>> response = clusterController.getNodePods("worker-1", request);

        assertThat(response.getCode()).isZero();
        assertThat(response.getData()).isSameAs(expected);
        verify(nodeService, only()).getNodePods("id-token", "worker-1");
    }

    @Test
    void getNodePodsRejectsUnauthenticatedUser() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        when(userService.getLoginUser(request)).thenReturn(null);

        assertThatThrownBy(() -> clusterController.getNodePods("worker-1", request))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ErrorCode.NOT_LOGIN_ERROR.getCode()));
        verifyNoInteractions(nodeService);
    }

    @Test
    void getNodePodsPropagatesRbacFailureDirectly() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        when(userService.getLoginUser(request)).thenReturn(new User("access-token", "id-token"));
        BusinessException forbidden = new BusinessException(ErrorCode.FORBIDDEN_ERROR,
                "No permission to access Kubernetes resource");
        when(nodeService.getNodePods("id-token", "worker-1")).thenThrow(forbidden);

        assertThatThrownBy(() -> clusterController.getNodePods("worker-1", request))
                .isSameAs(forbidden);
        verify(nodeService, only()).getNodePods("id-token", "worker-1");
    }

    @Test
    void getNodePodsReturnsNotFoundWhenServiceReturnsNull() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        when(userService.getLoginUser(request)).thenReturn(new User("access-token", "id-token"));
        when(nodeService.getNodePods("id-token", "missing")).thenReturn(null);

        assertThatThrownBy(() -> clusterController.getNodePods("missing", request))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ErrorCode.NOT_FOUND_ERROR.getCode()));
    }
}
