package com.ficn.panel.service.user.impl;

import com.ficn.panel.exception.BusinessException;
import com.ficn.panel.exception.ErrorCode;
import com.ficn.panel.exception.ThrowUtils;
import com.ficn.panel.model.entity.User;
import com.ficn.panel.service.user.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import static com.ficn.panel.constant.UserConstant.DEVICE_CODE;
import static com.ficn.panel.constant.UserConstant.REQUIRED_AUTH_SCOPE;
import static com.ficn.panel.constant.UserConstant.USER_LOGIN_STATE;

@Service
@Slf4j
public class UserServiceImpl implements UserService {
    @Override
    public User getLoginUser(HttpServletRequest httpServletRequest) {
        ThrowUtils.throwIf(httpServletRequest == null, ErrorCode.PARAMS_ERROR);
        User loginUser = (User) httpServletRequest.getSession().getAttribute(USER_LOGIN_STATE);
        ThrowUtils.throwIf(loginUser == null, ErrorCode.NOT_LOGIN_ERROR, "从Session获取用户失败，请登录");
        return loginUser;
    }

    @Override
    public boolean userLogout(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || (session.getAttribute(USER_LOGIN_STATE) == null
                && session.getAttribute(REQUIRED_AUTH_SCOPE) == null && session.getAttribute(DEVICE_CODE) == null)) {
            throw new BusinessException(ErrorCode.NOT_LOGIN_ERROR, "还未登录，不能注销");
        }
        // Gatekeeper 发起增量认证时已经清除了登录态，注销仍应结束未完成的认证。
        session.removeAttribute(USER_LOGIN_STATE);
        session.removeAttribute(REQUIRED_AUTH_SCOPE);
        session.removeAttribute(DEVICE_CODE);
        return true;
    }
}
