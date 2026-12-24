package com.zhou.goldtask.config;

import cn.hutool.core.util.StrUtil;
import com.zhou.goldtask.service.UserService;
import com.zhou.goldtask.utils.RuntimeData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.ssssssss.magicapi.core.context.MagicUser;
import org.ssssssss.magicapi.core.exception.MagicLoginException;
import org.ssssssss.magicapi.core.interceptor.AuthorizationInterceptor;

import javax.annotation.Resource;
import java.util.Map;

/**
 * 自定义用户名密码登录
 */
@Component  //注入到Spring容器中
@Slf4j
public class CustomAuthorizationInterceptor implements AuthorizationInterceptor {
    @Resource
    private UserService userService;

    /**
     * 配置是否需要登录
     */
    @Override
    public boolean requireLogin() {
        return true;
    }

    /**
     * 根据Token获取User
     */
    @Override
    public MagicUser getUserByToken(String token) throws MagicLoginException {
        Map<String, MagicUser> users = RuntimeData.getInstance().getUsers();
        for (MagicUser user : users.values()) {
            if (user.getToken().equals(token)) {
                return user;
            }
        }
        throw new MagicLoginException("token无效");
    }

    @Override
    public MagicUser login(String username, String password) throws MagicLoginException {
        if (userService.isExistUser(username, password)) {
            return genToken(username);
        }
        throw new MagicLoginException("用户名或密码错误");
    }

    private MagicUser genToken(String userName) {
        String token = StrUtil.uuid();
        MagicUser magicUser = new MagicUser(userName, userName, token);
        RuntimeData.getInstance().addUser(magicUser);
        return magicUser;
    }
}