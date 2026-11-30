package com.zhou.goldtask.entity;

import com.zhou.goldtask.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * 身份验证器 2.0：secret 以 AES-GCM 密文落库，其余字段明文。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("my_mfa_all")
@Document("my_mfa_all")
public class Mfa2Entity {
    @Id
    private String _id;
    /** Base32 密钥的 AES-GCM 密文（Base64），仅服务端持有明文 */
    private String secret;
    /** 发行方 */
    private String issuer;
    /** 账号名 */
    private String account;
    /** 备注 */
    private String remark;
    private Integer digits;
    private Integer period;
    private String algorithm;
    /** totp / hotp */
    private String type;
    /** HOTP 计数器 */
    private Long counter;
    private Long createTime;
    private Long updateTime;
}