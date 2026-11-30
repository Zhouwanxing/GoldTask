package com.zhou.goldtask.controller;

import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.util.SaResult;
import cn.hutool.json.JSONObject;
import com.zhou.goldtask.service.Mfa2Service;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

/**
 * 身份验证器 2.0 接口（Sa-Token 登录鉴权，secret 加密存储、读取时解密下发）
 * GET  /page/mfa2/list
 * POST /page/mfa2/saveOne   { uri, remark? } 或 { issuer, account, secret, remark? }
 * POST /page/mfa2/updateOne { id, issuer?, account?, remark? }（secret 不可改）
 * POST /page/mfa2/deleteOne { id }
 */
@RestController
@Slf4j
@RequestMapping("/page/mfa2")
@SaCheckLogin
public class Mfa2Controller {
    @Resource
    private Mfa2Service mfa2Service;

    @GetMapping("/list")
    public SaResult list() {
        try {
            return SaResult.data(mfa2Service.list());
        } catch (IllegalStateException e) {
            // 解密失败等状态错误要明确返回 500，不能落到全局 401 让客户端误以为要重新登录
            return SaResult.error(e.getMessage());
        } catch (Exception e) {
            log.warn("查询 MFA2 失败", e);
            return SaResult.error("查询失败");
        }
    }

    @PostMapping("/saveOne")
    public SaResult saveOne(@RequestBody JSONObject body) {
        try {
            return SaResult.data(mfa2Service.saveOne(body));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return SaResult.error(e.getMessage());
        } catch (Exception e) {
            log.warn("保存 MFA2 失败", e);
            return SaResult.error("保存失败");
        }
    }

    @PostMapping("/updateOne")
    public SaResult updateOne(@RequestBody JSONObject body) {
        try {
            return SaResult.data(mfa2Service.updateOne(body));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return SaResult.error(e.getMessage());
        } catch (Exception e) {
            log.warn("更新 MFA2 失败", e);
            return SaResult.error("更新失败");
        }
    }

    @PostMapping("/deleteOne")
    public SaResult deleteOne(@RequestBody JSONObject body) {
        try {
            String id = body == null ? null : body.getStr("id");
            if (id == null && body != null) {
                id = body.getStr("_id");
            }
            mfa2Service.deleteOne(id);
            return SaResult.ok();
        } catch (IllegalArgumentException | IllegalStateException e) {
            return SaResult.error(e.getMessage());
        } catch (Exception e) {
            log.warn("删除 MFA2 失败", e);
            return SaResult.error("删除失败");
        }
    }
}
