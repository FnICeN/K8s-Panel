package com.ficn.panel.service.user.impl;

import com.ficn.panel.exception.BusinessException;
import com.ficn.panel.model.entity.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

import static com.ficn.panel.constant.UserConstant.DEVICE_CODE;
import static com.ficn.panel.constant.UserConstant.REQUIRED_AUTH_SCOPE;
import static com.ficn.panel.constant.UserConstant.USER_LOGIN_STATE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UserServiceImplTest {
    private final UserServiceImpl userService = new UserServiceImpl();

    @ParameterizedTest
    @ValueSource(strings = {REQUIRED_AUTH_SCOPE, DEVICE_CODE})
    void logoutCancelsPendingAuthenticationWithoutLoginState(String attribute) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.getSession().setAttribute(attribute, "pending");

        assertThat(userService.userLogout(request)).isTrue();
        assertThat(request.getSession().getAttribute(attribute)).isNull();
    }

    @Test
    void logoutClearsLoginAndTemporaryAuthState() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        var session = request.getSession();
        session.setAttribute(USER_LOGIN_STATE, new User("access", "id"));
        session.setAttribute(REQUIRED_AUTH_SCOPE, "openid Reauth SQ");
        session.setAttribute(DEVICE_CODE, "old-code");

        assertThat(userService.userLogout(request)).isTrue();
        assertThat(session.getAttribute(USER_LOGIN_STATE)).isNull();
        assertThat(session.getAttribute(REQUIRED_AUTH_SCOPE)).isNull();
        assertThat(session.getAttribute(DEVICE_CODE)).isNull();
    }

    @Test
    void logoutWithoutSessionStillReportsNotLoggedIn() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        assertThatThrownBy(() -> userService.userLogout(request)).isInstanceOf(BusinessException.class);
        assertThat(request.getSession(false)).isNull();
    }
}
