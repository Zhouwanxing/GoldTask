package com.zhou.goldtask.service;

import cn.hutool.core.codec.Base32;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.digest.HmacAlgorithm;
import cn.hutool.crypto.digest.otp.HOTP;
import cn.hutool.crypto.digest.otp.TOTP;
import cn.hutool.json.JSONObject;
import com.zhou.goldtask.entity.Mfa2Entity;
import com.zhou.goldtask.entity.SwingConfig;
import com.zhou.goldtask.utils.aes.AESUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 身份验证器 2.0：增删改查，secret AES-GCM 加密落库、读取时解密下发。
 * 加密密钥来自环境变量 {@code MY_KEY}（PBKDF2 派生，进程内缓存）。
 */
@Service
@Slf4j
public class Mfa2Service {
    private static final String COLLECTION = "my_mfa_all";
    private static final Set<Integer> VALID_DIGITS = new HashSet<>(Arrays.asList(6, 7, 8));

    @Resource
    private MongoTemplate mongoTemplate;
    @Resource
    private UserService userService;

    // MARK: 查询

    public List<JSONObject> list() throws Exception {
        Query query = new Query().with(Sort.by(Sort.Direction.ASC, "createTime"));
        List<Mfa2Entity> entities = mongoTemplate.find(query, Mfa2Entity.class, COLLECTION);
        List<JSONObject> result = new ArrayList<>();
        for (Mfa2Entity entity : entities) {
            result.add(toView(entity));
        }
        return result;
    }

    /**
     * 按发行方和账号查找 mfa2 条目，返回当前验证码。
     */
    public String currentCode(String issuer, String account) throws Exception {
        String issuerValue = StrUtil.trim(issuer);
        String accountValue = StrUtil.trim(account);
        if (StrUtil.isBlank(issuerValue) || StrUtil.isBlank(accountValue)) {
            throw new IllegalArgumentException("issuer 和 account 不能为空");
        }
        Query query = new Query();
        query.addCriteria(Criteria.where("issuer").is(issuerValue).and("account").is(accountValue));
        Mfa2Entity entity = mongoTemplate.findOne(query, Mfa2Entity.class, COLLECTION);
        if (entity == null) {
            throw new IllegalArgumentException("未找到对应的验证器");
        }
        String secret = decrypt(entity.getSecret(), entity.get_id());
        return generateCode(secret, entity);
    }

    // MARK: 新增

    /**
     * 保存并返回新建条目的视图（secret 为解密后明文）。
     */
    public JSONObject saveOne(JSONObject body) throws Exception {
        if (body == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        Mfa2Entity entity;
        String uri = body.getStr("uri");
        if (StrUtil.isNotBlank(uri)) {
            entity = parseOtpauthUri(uri);
        } else {
            entity = fromManual(body);
        }
        if (body.containsKey("remark")) {
            entity.setRemark(StrUtil.trim(body.getStr("remark")));
        }
        // 先校验密钥可解码且能生成验证码，再加密落库
        validateCanGenerate(entity);
        entity.set_id(IdUtil.objectId());
        long now = System.currentTimeMillis();
        entity.setCreateTime(now);
        entity.setUpdateTime(now);
        entity.setSecret(encrypt(entity.getSecret()));
        mongoTemplate.insert(entity, COLLECTION);
        return toView(entity);
    }

    // MARK: 修改（仅发行方 / 账号名 / 备注）

    /**
     * 更新并返回最新视图。secret 及 otpauth 参数一律忽略。
     */
    public JSONObject updateOne(JSONObject body) throws Exception {
        if (body == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        String id = StrUtil.trim(body.getStr("id"));
        if (StrUtil.isBlank(id)) {
            id = StrUtil.trim(body.getStr("_id"));
        }
        if (StrUtil.isBlank(id)) {
            throw new IllegalArgumentException("id 不能为空");
        }
        Mfa2Entity entity = mongoTemplate.findById(id, Mfa2Entity.class, COLLECTION);
        if (entity == null) {
            throw new IllegalArgumentException("条目不存在");
        }
        if (body.containsKey("issuer")) {
            entity.setIssuer(StrUtil.blankToDefault(StrUtil.trim(body.getStr("issuer")), "未命名"));
        }
        if (body.containsKey("account")) {
            String account = StrUtil.trim(body.getStr("account"));
            if (StrUtil.isBlank(account)) {
                throw new IllegalArgumentException("账号名不能为空");
            }
            entity.setAccount(account);
        }
        if (body.containsKey("remark")) {
            entity.setRemark(StrUtil.trim(body.getStr("remark")));
        }
        entity.setUpdateTime(System.currentTimeMillis());
        mongoTemplate.save(entity, COLLECTION);
        return toView(entity);
    }

    // MARK: 删除

    public void deleteOne(String id) {
        if (StrUtil.isBlank(id)) {
            throw new IllegalArgumentException("id 不能为空");
        }
        Query query = new Query(Criteria.where("_id").is(id));
        long n = mongoTemplate.remove(query, COLLECTION).getDeletedCount();
        if (n == 0) {
            throw new IllegalArgumentException("条目不存在");
        }
    }

    // MARK: 视图与转换

    private JSONObject toView(Mfa2Entity entity) throws Exception {
        JSONObject view = new JSONObject();
        view.set("id", entity.get_id());
        view.set("_id", entity.get_id());
        view.set("issuer", StrUtil.blankToDefault(entity.getIssuer(), "未命名"));
        view.set("account", StrUtil.nullToDefault(entity.getAccount(), ""));
        view.set("remark", StrUtil.nullToDefault(entity.getRemark(), ""));
        view.set("secret", decrypt(entity.getSecret(), entity.get_id()));
        view.set("digits", entity.getDigits() != null ? entity.getDigits() : 6);
        view.set("period", entity.getPeriod() != null && entity.getPeriod() > 0 ? entity.getPeriod() : 30);
        view.set("algorithm", StrUtil.blankToDefault(entity.getAlgorithm(), "SHA1"));
        view.set("type", StrUtil.blankToDefault(entity.getType(), "totp"));
        view.set("counter", entity.getCounter() != null ? entity.getCounter() : 0L);
        view.set("createTime", entity.getCreateTime());
        view.set("updateTime", entity.getUpdateTime());
        return view;
    }

    private Mfa2Entity fromManual(JSONObject body) {
        String secret = normalizeSecret(body.getStr("secret"));
        if (StrUtil.isBlank(secret)) {
            throw new IllegalArgumentException("请填写密钥");
        }
        if (isNotValidBase32(secret)) {
            throw new IllegalArgumentException("密钥必须是有效的 Base32");
        }
        String account = StrUtil.trim(body.getStr("account"));
        if (StrUtil.isBlank(account)) {
            throw new IllegalArgumentException("请填写账号名");
        }
        int digits = body.getInt("digits", 6);
        int period = body.getInt("period", 30);
        String algorithm = StrUtil.blankToDefault(body.getStr("algorithm"), "SHA1").toUpperCase();
        String type = StrUtil.blankToDefault(body.getStr("type"), "totp").toLowerCase();
        return Mfa2Entity.builder()
                .secret(secret)
                .issuer(StrUtil.blankToDefault(StrUtil.trim(body.getStr("issuer")), "未命名"))
                .account(account)
                .digits(VALID_DIGITS.contains(digits) ? digits : 6)
                .period(period > 0 ? period : 30)
                .algorithm(algorithm)
                .type("hotp".equals(type) ? "hotp" : "totp")
                .counter(body.getLong("counter", 0L))
                .build();
    }

    private String encrypt(String plainSecret) throws Exception {
        SwingConfig config = userService.getSwingConfig();
        return AESUtil.encryptByMyKey(plainSecret, config.getMessageSecret());
    }

    private String decrypt(String cipherSecret, String id) throws Exception {
        SwingConfig config = userService.getSwingConfig();
        return AESUtil.decryptByMyKey(cipherSecret, config.getMessageSecret());
    }

    // MARK: 校验
    private void validateCanGenerate(Mfa2Entity entity) {
        try {
            generateCode(entity.getSecret(), entity);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("密钥无法生成有效验证码");
        }
    }

    private String generateCode(String plainSecret, Mfa2Entity entity) {
        byte[] keyBytes = Base32.decode(normalizeSecret(plainSecret));
        int digits = entity.getDigits() != null ? entity.getDigits() : 6;
        HmacAlgorithm algorithm = resolveAlgorithm(entity.getAlgorithm());
        int code;
        if ("hotp".equalsIgnoreCase(entity.getType())) {
            long counter = entity.getCounter() != null ? entity.getCounter() : 0L;
            code = new HOTP(digits, algorithm, keyBytes).generate(counter);
        } else {
            int period = entity.getPeriod() != null && entity.getPeriod() > 0 ? entity.getPeriod() : 30;
            code = new TOTP(Duration.ofSeconds(period), digits, algorithm, keyBytes).generate(Instant.now());
        }
        return String.format("%0" + digits + "d", code);
    }

    private HmacAlgorithm resolveAlgorithm(String algorithm) {
        String alg = StrUtil.blankToDefault(algorithm, "SHA1").toUpperCase().replace("HMAC", "");
        if ("SHA256".equals(alg)) {
            return HmacAlgorithm.HmacSHA256;
        }
        if ("SHA512".equals(alg)) {
            return HmacAlgorithm.HmacSHA512;
        }
        return HmacAlgorithm.HmacSHA1;
    }

    private String normalizeSecret(String secret) {
        return StrUtil.nullToDefault(secret, "").replaceAll("\\s+", "").toUpperCase();
    }

    private boolean isNotValidBase32(String secret) {
        if (StrUtil.isBlank(secret) || !secret.matches("^[A-Z2-7]+=*$")) {
            return true;
        }
        return secret.replaceAll("=+$", "").length() < 8;
    }


    public Mfa2Entity parseOtpauthUri(String uri) {
        String trimmed = StrUtil.trim(uri);
        if (StrUtil.isBlank(trimmed) || !trimmed.toLowerCase().startsWith("otpauth://")) {
            throw new IllegalArgumentException("URI 必须以 otpauth:// 开头");
        }
        String rest = trimmed.substring("otpauth://".length());
        int slash = rest.indexOf('/');
        if (slash < 0) {
            throw new IllegalArgumentException("URI 格式无效");
        }
        String type = rest.substring(0, slash).toLowerCase();
        if (!"totp".equals(type) && !"hotp".equals(type)) {
            throw new IllegalArgumentException("仅支持 totp / hotp 类型");
        }
        String pathAndQuery = rest.substring(slash + 1);
        String labelPart;
        String queryPart = "";
        int q = pathAndQuery.indexOf('?');
        if (q >= 0) {
            labelPart = pathAndQuery.substring(0, q);
            queryPart = pathAndQuery.substring(q + 1);
        } else {
            labelPart = pathAndQuery;
        }
        JSONObject params = parseQuery(queryPart);
        String secret = normalizeSecret(params.getStr("secret"));
        if (StrUtil.isBlank(secret)) {
            throw new IllegalArgumentException("URI 中缺少 secret");
        }
        if (isNotValidBase32(secret)) {
            throw new IllegalArgumentException("secret 不是有效的 Base32");
        }
        String issuer = StrUtil.nullToDefault(params.getStr("issuer"), "");
        String account;
        String label = urlDecode(labelPart);
        int colon = label.indexOf(':');
        if (colon >= 0) {
            String labelIssuer = label.substring(0, colon).trim();
            account = label.substring(colon + 1).trim();
            if (StrUtil.isBlank(issuer)) {
                issuer = labelIssuer;
            }
        } else {
            account = label.trim();
        }
        int digits = params.getInt("digits", 6);
        int period = params.getInt("period", 30);
        String algorithm = StrUtil.blankToDefault(params.getStr("algorithm"), "SHA1").toUpperCase();
        long counter = params.getLong("counter", 0L);
        return Mfa2Entity.builder()
                .secret(secret)
                .issuer(StrUtil.blankToDefault(issuer, "未命名"))
                .account(StrUtil.blankToDefault(account, "未命名账号"))
                .digits(VALID_DIGITS.contains(digits) ? digits : 6)
                .period(period > 0 ? period : 30)
                .algorithm(algorithm)
                .type(type)
                .counter(counter)
                .build();
    }

    private JSONObject parseQuery(String query) {
        JSONObject params = new JSONObject();
        if (StrUtil.isBlank(query)) {
            return params;
        }
        for (String pair : query.split("&")) {
            if (StrUtil.isBlank(pair)) {
                continue;
            }
            int eq = pair.indexOf('=');
            if (eq < 0) {
                params.set(urlDecode(pair), "");
            } else {
                params.set(urlDecode(pair.substring(0, eq)), urlDecode(pair.substring(eq + 1)));
            }
        }
        return params;
    }

    private String urlDecode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return value;
        }
    }


}
