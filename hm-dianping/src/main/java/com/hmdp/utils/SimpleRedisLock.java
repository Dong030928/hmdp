package com.hmdp.utils;

import cn.hutool.core.lang.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.concurrent.TimeUnit;

public class SimpleRedisLock implements ILock {

    private StringRedisTemplate stringRedisTemplate;
    private final String KEY_PREFIX = "lock:";
    private final String ID_PREFIX = UUID.randomUUID().toString(true) + "-";
    private final String name;

    public SimpleRedisLock(String name, StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.name = name;
    }

    @Override
    public boolean trylock(Long timeoutSec) {
        // 获取锁标识
        String lockKey = KEY_PREFIX + name;
        String lockValue = ID_PREFIX + Thread.currentThread().getName();

        // 获取锁
        Boolean isSuccess = stringRedisTemplate.opsForValue()
                .setIfAbsent(lockKey, lockValue, timeoutSec, TimeUnit.SECONDS);

        return Boolean.TRUE.equals(isSuccess);
    }

    @Override
    public void unlock() {
        String curLockValue = ID_PREFIX + Thread.currentThread().getName();
        String lockValue = stringRedisTemplate.opsForValue().get(KEY_PREFIX + name);

        if (curLockValue.equals(lockValue)) {
            stringRedisTemplate.delete(KEY_PREFIX + name);
        }
    }

}
