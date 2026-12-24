package com.zhou.goldtask.utils;

import cn.hutool.core.date.DateUtil;
import cn.hutool.http.HttpRequest;
import com.zhou.goldtask.entity.Mp4ConfigEntity;
import com.zhou.goldtask.entity.SwingConfig;
import org.apache.commons.lang3.StringUtils;
import org.ssssssss.magicapi.core.context.MagicUser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class RuntimeData {
    private static RuntimeData instance = null;

    private SwingConfig swingConfig;
    private Mp4ConfigEntity mp4Config;

    private String ajkCookie;
    private final List<String> onlineDay = new ArrayList<>();
    private final Map<String, MagicUser> users = new HashMap<>();

    public void online() {
        onlineDay.add(DateUtil.today() + (DateUtil.thisHour(true) < 10 ? "0" : "1"));
    }

    public boolean isOnline() {
        return onlineDay.contains(DateUtil.today() + (DateUtil.thisHour(true) < 10 ? "0" : "1"));
    }

    private RuntimeData() {
        instance = this;
    }

    public static RuntimeData getInstance() {
        if (instance == null) {
            new RuntimeData();
        }
        return instance;
    }

    public SwingConfig getSwingConfig() {
        return swingConfig;
    }

    public void setSwingConfig(SwingConfig swingConfig) {
        this.swingConfig = swingConfig;
    }

    public String getAjkCookie(String baseUrl) {
        String current = null;
        try {
            Map<String, List<String>> headers = HttpRequest.get(baseUrl).timeout(5000).execute().headers();
            List<String> cookies = headers.get("Set-Cookie");
            current = String.join(";", cookies);
        } catch (Exception ignored) {
        }
        if (StringUtils.isNotBlank(current)) {
            this.ajkCookie = current;
        }
        return this.ajkCookie;
    }

    public Mp4ConfigEntity getMp4Config() {
        return mp4Config;
    }

    public void setMp4Config(Mp4ConfigEntity mp4Config) {
        this.mp4Config = mp4Config;
    }

    public Map<String, MagicUser> getUsers() {
        return users;
    }

    public void addUser(MagicUser user) {
        users.put(user.getId(), user);
    }
}