package com.zhou.goldtask.controller;

import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.util.SaResult;
import cn.hutool.core.date.DateUtil;
import cn.hutool.http.HttpUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.zhou.goldtask.entity.OnePerson;
import com.zhou.goldtask.entity.SwingConfig;
import com.zhou.goldtask.service.Mfa2Service;
import com.zhou.goldtask.service.UserService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;

@Controller
@Slf4j
@RestController
@RequestMapping("/page/company")
@CrossOrigin
@SaCheckLogin
@SaCheckRole("company")
public class CompanyController {
    @Resource
    private MongoTemplate mongoTemplate;
    @Resource
    private UserService userService;
    @Resource
    private Mfa2Service mfa2Service;

    @PostMapping("/saveOne")
    public SaResult saveOne(@RequestBody OnePerson data) {
        SaResult ok = SaResult.ok();
        Query query = new Query();
        query.addCriteria(Criteria.where("_id").is(DateUtil.today()));
        Update update = new Update();
        update.set(data.getName(), data.getDress());
        mongoTemplate.upsert(query, update, "my_company");
        return ok;
    }


    @GetMapping("/findToday")
    public SaResult findToday() {
        SaResult ok = SaResult.ok();
        Query query = new Query();
        query.addCriteria(Criteria.where("_id").is(DateUtil.today()));
        JSONObject one = mongoTemplate.findOne(query, JSONObject.class, "my_company");
        return ok.setData(one);
    }

    /**
     * 跳转接口：根据用户名、密码、跳转id 返回要打开的地址。MFA 由服务端按 mfa2 计算。
     * POST /page/company/jump  { username, password, jumpId }
     */
    @PostMapping("/jump")
    public SaResult jump(@RequestBody JSONObject body) {
        try {
            String username = body == null ? "" : body.getStr("username", "");
            String password = body == null ? "" : body.getStr("password", "");
            String jumpId = body == null ? "" : body.getStr("jumpId", "");
            String mfa = mfa2Service.currentCode("计费", "bill@zhouwx");
            SwingConfig config = userService.getSwingConfig();
            JSONObject sb = new JSONObject();
            sb.putOnce("username", username);
            sb.putOnce("password", password);
            sb.putOnce("validateCode", mfa);
            String res = HttpUtil.get(config.getBillBaseUrl() + "/newbill/console/toLogin?json=" + sb.toString() + "&sessionId=&uiType=vue", 3000);
            String sessionId = JSONUtil.parseObj(res).getJSONObject("data").getStr("sessionId");

            JSONObject sb2 = new JSONObject();
            sb2.putOnce("accountId", jumpId);
            String res2 = HttpUtil.get(config.getBillBaseUrl() + "/newbill/console/getAppUserSession?json=" + sb2.toString() + "&sessionId=" + sessionId + "&uiType=vue", 3000);

            JSONObject data = JSONUtil.parseObj(res2).getJSONObject("data");
            String url = data.getStr("url") + data.getStr("sessionId");
            return SaResult.data(url);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return SaResult.error(e.getMessage());
        } catch (Exception e) {
            log.warn("company jump failed", e);
            return SaResult.error("跳转失败");
        }
    }
}