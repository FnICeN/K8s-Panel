package com.ficn.panel.controller;

import com.ficn.panel.common.BaseResponse;
import com.ficn.panel.common.ResultUtils;
import com.ficn.panel.config.OidcPropertiesConfig;
import com.ficn.panel.exception.ErrorCode;
import com.ficn.panel.exception.ThrowUtils;
import com.ficn.panel.model.dto.auth.DeviceCodeResponse;
import com.ficn.panel.model.dto.auth.PollTokenResponse;
import com.ficn.panel.model.dto.enums.AuthScopeEnum;
import com.ficn.panel.model.entity.User;
import com.ficn.panel.service.auth.AuthService;
import com.ficn.panel.service.user.UserService;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.UriComponentsBuilder;

import static com.ficn.panel.constant.UserConstant.DEVICE_CODE;
import static com.ficn.panel.constant.UserConstant.REQUIRED_AUTH_SCOPE;
import static com.ficn.panel.constant.UserConstant.USER_LOGIN_STATE;

@RestController
@RequestMapping("/auth")
public class AuthController {

    @Resource
    private UserService userService;
    @Resource
    private AuthService authService;
    @Resource
    private OidcPropertiesConfig oidcPropertiesConfig;

    @GetMapping("/devicecode")
    public BaseResponse<DeviceCodeResponse> getDeviceCode(HttpSession session) {
        // 旧版本可能同时保留设备码和已使用的 scope。重新取码即放弃上一轮认证。
        // 新的 Gatekeeper 引导会先移除旧设备码，所以不会在这里被清掉。
        if (session.getAttribute(DEVICE_CODE) != null) {
            session.removeAttribute(DEVICE_CODE);
            session.removeAttribute(REQUIRED_AUTH_SCOPE);
        }
        Object requiredScope = session.getAttribute(REQUIRED_AUTH_SCOPE);
        DeviceCodeResponse deviceCodeResponse = requestDeviceCode(requiredScope);
        ThrowUtils.throwIf(deviceCodeResponse == null || !StringUtils.hasText(deviceCodeResponse.getDeviceCode()),
                ErrorCode.OPERATION_ERROR, "获取设备码认证地址失败");
        // scope 已绑定到本次设备码，轮询只需要设备码。中途刷新重新取码应从初次认证开始。
        session.setAttribute(DEVICE_CODE, deviceCodeResponse.getDeviceCode());
        session.removeAttribute(REQUIRED_AUTH_SCOPE);
        return ResultUtils.success(deviceCodeResponse);
    }

    /**
     * session 里可能存的是 scope 字符串（Gatekeeper 要求的组合），也可能是旧会话里的认证类型枚举。
     */
    private DeviceCodeResponse requestDeviceCode(Object requiredScope) {
        if (requiredScope instanceof String scope && StringUtils.hasText(scope)) {
            return authService.getDeviceCode(scope);
        }
        AuthScopeEnum authScopeEnum = requiredScope instanceof AuthScopeEnum enumValue
                ? enumValue
                : AuthScopeEnum.FIRST_AUTH;
        return authService.getDeviceCode(authScopeEnum);
    }

    @GetMapping("/polltoken")
    public BaseResponse<PollTokenResponse> pollToken(HttpServletRequest httpServletRequest) {
        ThrowUtils.throwIf(httpServletRequest == null, ErrorCode.PARAMS_ERROR);
        HttpSession session = httpServletRequest.getSession();
        String deviceCode = (String) session.getAttribute(DEVICE_CODE);
        ThrowUtils.throwIf(!StringUtils.hasText(deviceCode), ErrorCode.OPERATION_ERROR, "请先获取设备码");
        // 获取token
        PollTokenResponse pollTokenResponse = authService.pollToken(deviceCode);
        ThrowUtils.throwIf(pollTokenResponse == null, ErrorCode.OPERATION_ERROR, "获取token失败");
        // 等待 Keycloak 响应期间可能已注销或重新取码，不能恢复上一轮登录态。
        ThrowUtils.throwIf(!deviceCode.equals(session.getAttribute(DEVICE_CODE)),
                ErrorCode.OPERATION_ERROR, "本次认证已取消，请重新登录");
        // 保存User到session
        User user = new User(pollTokenResponse.getAccessToken(), pollTokenResponse.getIdToken());
        session.setAttribute(USER_LOGIN_STATE, user);
        session.removeAttribute(DEVICE_CODE);
        session.removeAttribute(REQUIRED_AUTH_SCOPE);
        return ResultUtils.success(pollTokenResponse);
    }

    @GetMapping("/status")
    public BaseResponse<Boolean> getLoginStatus(HttpSession session) {
        return ResultUtils.success(session.getAttribute(USER_LOGIN_STATE) != null);
    }

    @RequestMapping(value = "/logout", method = {RequestMethod.GET, RequestMethod.POST})
    public BaseResponse<Boolean> logout(HttpServletRequest request) {
        boolean logout = userService.userLogout(request);
        return ResultUtils.success(logout);
    }

    // 必须由浏览器顶层导航携带 Keycloak Cookie。本地会话过期后也能单独打开确认页。
    @GetMapping("/keycloak-logout")
    public ResponseEntity<Void> keycloakLogout() {
        var endpoint = UriComponentsBuilder.fromUriString(oidcPropertiesConfig.getIssuer())
                .pathSegment("protocol", "openid-connect", "logout")
                .build().toUri();
        return ResponseEntity.status(HttpStatus.FOUND)
                .cacheControl(CacheControl.noStore())
                .location(endpoint)
                .build();
    }
}
