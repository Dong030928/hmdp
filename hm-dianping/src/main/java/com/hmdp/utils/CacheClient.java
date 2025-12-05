package com.hmdp.utils;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.bean.copier.CopyOptions;
import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hmdp.entity.Shop;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

@Slf4j
@Component
public class CacheClient {

    // 线程池
    private static final ExecutorService CACHE_BUILD_EXECUTOR = Executors.newFixedThreadPool(10);

    private StringRedisTemplate stringRedisTemplate;

    public CacheClient(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    // 将任意 Java 对象序列化为 json 并存储在 string 类型的 key 中，并且可以设置 TTL 过期时间
    public void set(String key, Object value, Long time, TimeUnit unit) {
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(value), time, unit);
    }

    // 将任意 Java 对象序列化为 json 并存储在 string 类型的 key 中，并且可以设置逻辑过期时间，用于处理缓存击穿问题
    public void setWithLogicalExpire(String key, Object value, Long time, TimeUnit unit) {
        RedisData redisData = new RedisData();
        redisData.setData(value);
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(unit.toSeconds(time)));

        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(redisData));
    }

    // 根据指定的 key 查询缓存，并反序列化为指定类型，利用缓存空值的方式解决缓存穿透问题（）
    public <R, ID> R queryWithPassThrough(String keyPreFix, ID id, Class<R> type,
                                          Function<ID, R  > dbFallback, Long time, TimeUnit unit) {
        String tokenKey = keyPreFix + id;

        // 从 Redis 中查找商品
        String json = stringRedisTemplate.opsForValue().get(tokenKey);

        // 若 Redis 中存在，直接返回
        if (StrUtil.isNotBlank(json)) { // 字符串是否为非空白，非空白的定义如下： 不为 null, 不为空字符串："" 不为空格、全角空格、制表符、换行符，等不可见字符
            log.info("Redis Hit!");
            return JSONUtil.toBean(json, type);
        }

        // 如果 Redis 命中了缓存的空字符串""，直接返回
        if (json != null) {
            log.info("Redis Hit NULL");
            return null;
        }

        // 若 Redis 中不存在，则去 MySQL 中查询
        log.info("Redis Miss!");
        R r = dbFallback.apply(id);

        // 若 MySQL 中也不存在，则返回错误
        if (r == null) {
            set(tokenKey, "", RedisConstants.CACHE_NULL_TTL, TimeUnit.MINUTES);      // 注意空对象的过期时间不用传的参数

            log.info("MySQL Miss!");

            return null;
        }

        // 若 MySQL 中存在，则将查询到的结果加入到 Redis 中
        this.set(tokenKey, r, time, unit);
        log.info("MySQL Hit!");

        // 返回结果
        return r;
    }

    // 根据指定的 key 查询缓存，并反序列化为指定类型，需要利用逻辑过期解决缓存击穿问题将逻辑进行封装
    public <R, ID> R queryWithLogicalExpire(String keyPreFix, ID id, Class<R> type,
                                            Function<ID, R> dbFallback, Long time, TimeUnit unit) {
        String tokenKey = keyPreFix + id;

        // 1. 热点Key已经通过JSON形式提前预热到Redis中了，从 Redis 中查找商品
        String json = stringRedisTemplate.opsForValue().get(tokenKey);

        // 2. 判断缓存是否命中
        if (StrUtil.isBlank(json)) {
            // 未命中则返回空
            return null;
        }

        // 3. 命中则去判断缓存的逻辑过期字段是否有效
        RedisData redisData = JSONUtil.toBean(json, RedisData.class);
        JSONObject jsonObject = (JSONObject) redisData.getData();
        R r = JSONUtil.toBean(jsonObject, type);
        LocalDateTime expireTime = redisData.getExpireTime();

        // 4. 未过期则返回商铺信息
        if (expireTime.isAfter(LocalDateTime.now())) {
            return r;
        }

        // 5. 过期，进行缓存重建
        // 5.1 尝试获取锁
        String lockKey = RedisConstants.LOCK_SHOP_KEY + id;
        boolean isLock = trylock(lockKey);

        // 5.2. 如果获取锁失败，则返回旧的商铺信息
        if (!isLock) return r;

        // 5.3 获取锁成功，则重建缓存
        // 5.4. 二次检查缓存是否更新
        String jsonAfterLock = stringRedisTemplate.opsForValue().get(tokenKey);
        if (StrUtil.isNotBlank(jsonAfterLock)) {
            RedisData newRedisData = JSONUtil.toBean(jsonAfterLock, RedisData.class);
            JSONObject newData = (JSONObject) newRedisData.getData();

            R newR = JSONUtil.toBean(newData, type);
            if (newRedisData.getExpireTime().isAfter(LocalDateTime.now())) {
                return newR;
            }
        }

        // 5.5. 通过线程池，创建独立线程更新缓存
        CACHE_BUILD_EXECUTOR.submit(() -> {
            try {
                Thread.sleep(200);
                R r1 = dbFallback.apply(id);
                this.setWithLogicalExpire(tokenKey, r1, time, unit);
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                unlock(lockKey);
            }
        });

        // 5.5. 返回结果
        return r;
    }

    public boolean trylock(String key) {
        Boolean flag = stringRedisTemplate.opsForValue().setIfAbsent(key, "1");
        return BooleanUtil.isTrue(flag);
    }

    public void unlock(String key) {
        stringRedisTemplate.delete(key);
    }
}
