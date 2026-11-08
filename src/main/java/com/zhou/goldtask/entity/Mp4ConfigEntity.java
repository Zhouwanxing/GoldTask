package com.zhou.goldtask.entity;

import lombok.Data;

@Data
public class Mp4ConfigEntity {
    private String _id;
    private String key;
    private String iv;
    private String baseUrl;
    private String apiUrl;
    private int count;
    private String m3u8Url;
}
