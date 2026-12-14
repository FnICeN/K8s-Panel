package com.ficn.panel.constant;

public interface UserConstant {
    String USER_LOGIN_STATE = "user_login_state";
    String DEVICE_CODE = "device_code";
    // 仅供 Gatekeeper 引导后的下一次成功取码使用。
    String REQUIRED_AUTH_SCOPE = "required_auth_scope";
}
