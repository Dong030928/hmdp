package com.hmdp.utils;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 通过添加逻辑过期时间解决缓存击穿问题
 */
@Data
public class  RedisData {
    private LocalDateTime expireTime;   // 逻辑过期时间
    private Object data;    // 存进 Redis 的数据
}
