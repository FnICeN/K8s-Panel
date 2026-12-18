package com.ficn.panel.controller;

import com.ficn.panel.common.BaseResponse;
import com.ficn.panel.config.OidcPropertiesConfig;
import com.ficn.panel.exception.BusinessException;
import com.ficn.panel.exception.ErrorCode;
import com.ficn.panel.exception.GatekeeperReauthRequiredException;
import com.ficn.panel.exception.GlobalExceptionHandler;
import com.ficn.panel.model.dto.auth.DeviceCodeResponse;
import com.ficn.panel.model.dto.auth.PollTokenResponse;
import com.ficn.panel.model.dto.enums.AuthScopeEnum;
import com.ficn.panel.model.entity.User;
import com.ficn.panel.service.auth.AuthService;
import com.ficn.panel.service.user.impl.UserServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static com.ficn.panel.constant.UserConstant.DEVICE_CODE;
import static com.ficn.panel.constant.UserConstant.REQUIRED_AUTH_SCOPE;
import static com.ficn.panel.constant.UserConstant.USER_LOGIN_STATE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class AuthControllerTest {

    @Mock
    private AuthService authService;

    private AuthController authController;

    @BeforeEach
    void setUp() {
        authController = new AuthController();
        ReflectionTestUtils.setField(authController, "authService", authService);
        ReflectionTestUtils.setField(authController, "userService", new UserServiceImpl());
    }

    @Test
    void logoutClearsPanelAndBrowserCanReachKeycloakWithoutPanelSession() throws Exception {
        var config = new OidcPropertiesConfig();
        config.setIssuer("https://sso.example.org/auth/realms/test/");
        ReflectionTestUtils.setField(authController, "oidcPropertiesConfig", config);
        var mvc = MockMvcBuilders.standaloneSetup(authController).build();
        var session = new MockHttpSession();
        session.setAttribute(USER_LOGIN_STATE, new User("access", "id"));

        mvc.perform(post("/auth/logout").session(session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(true));
        assertThat(session.getAttribute(USER_LOGIN_STATE)).isNull();
        mvc.perform(get("/auth/keycloak-logout").param("redirect_uri", "https://other.example.org"))
                .andExpect(status().isFound())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(redirectedUrl("https://sso.example.org/auth/realms/test/protocol/openid-connect/logout"));
    }

    @Test
    void logoutWhilePollingDoesNotRestorePreviousUser() {
        var request = new MockHttpServletRequest();
        var session = request.getSession();
        session.setAttribute(DEVICE_CODE, "old-code");
        when(authService.pollToken("old-code")).thenAnswer(invocation -> {
            authController.logout(request);
            return new PollTokenResponse();
        });

        assertThatThrownBy(() -> authController.pollToken(request)).isInstanceOf(BusinessException.class);
        assertThat(session.getAttribute(USER_LOGIN_STATE)).isNull();
    }

    @Test
    void getDeviceCodeUsesRequiredAuthScopeFromSession() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(REQUIRED_AUTH_SCOPE, AuthScopeEnum.RE_AUTH_DEVICE);
        DeviceCodeResponse deviceCodeResponse = new DeviceCodeResponse();
        deviceCodeResponse.setDeviceCode("device-code");
        when(authService.getDeviceCode(AuthScopeEnum.RE_AUTH_DEVICE)).thenReturn(deviceCodeResponse);

        BaseResponse<DeviceCodeResponse> response = authController.getDeviceCode(session);

        assertThat(response.getCode()).isZero();
        assertThat(session.getAttribute(DEVICE_CODE)).isEqualTo("device-code");
        assertThat(session.getAttribute(REQUIRED_AUTH_SCOPE)).isNull();
        verify(authService).getDeviceCode(AuthScopeEnum.RE_AUTH_DEVICE);
    }

    @Test
    void getDeviceCodeUsesCombinedScopeStringFromSession() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(REQUIRED_AUTH_SCOPE, "openid Reauth TOTP SQ");
        DeviceCodeResponse deviceCodeResponse = new DeviceCodeResponse();
        deviceCodeResponse.setDeviceCode("device-code");
        when(authService.getDeviceCode("openid Reauth TOTP SQ")).thenReturn(deviceCodeResponse);

        BaseResponse<DeviceCodeResponse> response = authController.getDeviceCode(session);

        assertThat(response.getCode()).isZero();
        assertThat(session.getAttribute(DEVICE_CODE)).isEqualTo("device-code");
        assertThat(session.getAttribute(REQUIRED_AUTH_SCOPE)).isNull();
        verify(authService).getDeviceCode("openid Reauth TOTP SQ");
    }

    @Test
    void refreshingBeforeTokenExchangeStartsFirstAuthInTheSameSession() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpSession session = new MockHttpSession();
        request.setSession(session);
        session.setAttribute(USER_LOGIN_STATE, new User("old-access", "old-id"));
        String scope = "openid Reauth TOTP SQ";
        new GlobalExceptionHandler().gatekeeperReauthRequiredExceptionHandler(
                new GatekeeperReauthRequiredException("SCOPE:" + scope, scope, AuthScopeEnum.RE_AUTH_TOTP),
                request);

        DeviceCodeResponse mfa = new DeviceCodeResponse();
        mfa.setDeviceCode("mfa-device-code");
        when(authService.getDeviceCode(scope)).thenReturn(mfa);
        DeviceCodeResponse initial = new DeviceCodeResponse();
        initial.setDeviceCode("initial-device-code");
        when(authService.getDeviceCode(AuthScopeEnum.FIRST_AUTH)).thenReturn(initial);

        assertThat(authController.getDeviceCode(session).getData()).isSameAs(mfa);
        // 用户没有完成增量认证，刷新后路由守卫检查登录态并重新取码。
        assertThat(authController.getLoginStatus(session).getData()).isFalse();
        assertThat(authController.getDeviceCode(session).getData()).isSameAs(initial);
        assertThat(session.getAttribute(DEVICE_CODE)).isEqualTo("initial-device-code");
        verify(authService).getDeviceCode(scope);
    }

    @Test
    void replacingDeviceCodeFromLegacySessionDiscardsAlreadyUsedScope() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(DEVICE_CODE, "old-mfa-code");
        session.setAttribute(REQUIRED_AUTH_SCOPE, "openid Reauth TOTP");
        DeviceCodeResponse initial = new DeviceCodeResponse();
        initial.setDeviceCode("new-initial-code");
        when(authService.getDeviceCode(AuthScopeEnum.FIRST_AUTH)).thenReturn(initial);

        assertThat(authController.getDeviceCode(session).getData()).isSameAs(initial);
        assertThat(session.getAttribute(DEVICE_CODE)).isEqualTo("new-initial-code");
        assertThat(session.getAttribute(REQUIRED_AUTH_SCOPE)).isNull();
    }

    @Test
    void failedDeviceCodeRequestKeepsRequiredScopeForRetry() {
        MockHttpSession session = new MockHttpSession();
        String scope = "openid Reauth SQ";
        session.setAttribute(REQUIRED_AUTH_SCOPE, scope);
        DeviceCodeResponse valid = new DeviceCodeResponse();
        valid.setDeviceCode("retry-code");
        when(authService.getDeviceCode(scope)).thenReturn(new DeviceCodeResponse(), valid);

        assertThatThrownBy(() -> authController.getDeviceCode(session)).isInstanceOf(BusinessException.class);
        assertThat(session.getAttribute(REQUIRED_AUTH_SCOPE)).isEqualTo(scope);
        assertThat(session.getAttribute(DEVICE_CODE)).isNull();
        assertThat(authController.getDeviceCode(session).getData()).isSameAs(valid);
        assertThat(session.getAttribute(REQUIRED_AUTH_SCOPE)).isNull();
    }

    @Test
    void getDeviceCodeFallsBackToFirstAuthWithoutRequiredScope() {
        MockHttpSession session = new MockHttpSession();
        DeviceCodeResponse deviceCodeResponse = new DeviceCodeResponse();
        deviceCodeResponse.setDeviceCode("device-code");
        when(authService.getDeviceCode(AuthScopeEnum.FIRST_AUTH)).thenReturn(deviceCodeResponse);

        authController.getDeviceCode(session);

        verify(authService).getDeviceCode(AuthScopeEnum.FIRST_AUTH);
    }

    @Test
    void pollTokenWithoutDeviceCodeDoesNotContactOidc() {
        assertThatThrownBy(() -> authController.pollToken(new MockHttpServletRequest()))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(authService);
    }

    @Test
    void pollTokenKeepsDeviceCodeUntilSuccessAndClearsTemporaryState() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(REQUIRED_AUTH_SCOPE, AuthScopeEnum.RE_AUTH_DEVICE);
        session.setAttribute(DEVICE_CODE, "device-code");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(session);

        PollTokenResponse pollTokenResponse = new PollTokenResponse();
        pollTokenResponse.setAccessToken("access-token");
        pollTokenResponse.setIdToken("id-token");
        when(authService.pollToken("device-code"))
                .thenThrow(new BusinessException(ErrorCode.OPERATION_ERROR, "authorization_pending"))
                .thenReturn(pollTokenResponse);

        assertThatThrownBy(() -> authController.pollToken(request)).isInstanceOf(BusinessException.class);
        assertThat(session.getAttribute(DEVICE_CODE)).isEqualTo("device-code");
        authController.pollToken(request);

        assertThat(session.getAttribute(USER_LOGIN_STATE))
                .isInstanceOfSatisfying(User.class, user -> {
                    assertThat(user.getAccessToken()).isEqualTo("access-token");
                    assertThat(user.getIdToken()).isEqualTo("id-token");
                });
        assertThat(session.getAttribute(REQUIRED_AUTH_SCOPE)).isNull();
        assertThat(session.getAttribute(DEVICE_CODE)).isNull();
    }
}
