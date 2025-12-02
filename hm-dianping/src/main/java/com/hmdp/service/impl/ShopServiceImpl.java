package com.hmdp.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.bean.copier.CopyOptions;
import cn.hutool.core.util.BooleanUtil;
import com.hmdp.dto.Result;
import com.hmdp.entity.Shop;
import com.hmdp.mapper.ShopMapper;
import com.hmdp.service.IShopService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.RedisConstants;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * <p>
 *  服务实现类
 * </p>
 */
@Slf4j
@Service
public class ShopServiceImpl extends ServiceImpl<ShopMapper, Shop> implements IShopService {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private ShopMapper shopMapper;

    @Override
    public Result getById(Long id) {
        // 缓存空对象方法实现缓存穿透
        // Shop shop = queryWithPassThrough(id);

        // 互斥锁方法实现缓存击穿
        Shop shop = queryWithMutex(id);
        if (shop == null) {
            return Result.fail("Shop is not exist!");
        }

        return Result.ok(shop);
    }

    public Shop queryWithMutex(Long id) {
        String tokenKey = RedisConstants.CACHE_SHOP_KEY + id;

        // 1. 从 Redis 中查找商品
        Map<Object, Object> cachedShop = stringRedisTemplate.opsForHash().entries(tokenKey);

        // 2. 判断缓存是否存在
        // 2.1. 如果 Redis 命中了 空对象 标记，直接返回
        if (cachedShop.containsKey("isNull")) {
            log.info("Redis Hit NULL Object");
            return null;
        }

        // 2.2. 若 Redis 中存在，直接返回
        if (!cachedShop.isEmpty()) {
            Shop shop = BeanUtil.fillBeanWithMap(cachedShop, new Shop(), false);
            log.info("Redis Hit!");
            return shop;
        }

        // 2.3. 若 Redis 中不存在，则尝试获取锁，重建缓存
        log.info("Redis Miss!");

        // 3. 重建缓存
        String lockKey = "lock:shop:" + id;
        Shop shop = null;
        try {
            boolean isLock = trylock(lockKey);

            // 3.1. 如果获取锁失败
            if (!isLock) {
                log.info("Acquire lock failed!");
                Thread.sleep(50);
                return queryWithMutex(id);
            }

            // 3.2. 获取锁成功，则去数据库查询，并重建数据库
            log.info("Acquire lock success! Building Redis Cache...");

            // !!!获取锁后也要记得二次检查，DoubleCheck!!!!!
            cachedShop = stringRedisTemplate.opsForHash().entries(tokenKey);
            if (!cachedShop.isEmpty()) {
                shop = BeanUtil.fillBeanWithMap(cachedShop, new Shop(), false);
                log.info("Redis Hit while thread acquiring lock!");
                return shop;
            }

            shop = shopMapper.selectById(id);

            Thread.sleep(200);  // 由于访问本地数据库会很快，故休眠一段时间来模拟真实企业中重建缓存访问数据库所要的时间

            // 若 MySQL 中也不存在，则在Redis中缓存一个空对象，返回 null
            if (shop == null) {
                Map<Object, Object> emptyMap = new HashMap<>();
                emptyMap.put("isNull", "true");

                stringRedisTemplate.opsForHash().putAll(tokenKey, emptyMap);
                stringRedisTemplate.expire(tokenKey, RedisConstants.CACHE_NULL_TTL, TimeUnit.MINUTES);

                log.info("MySQL Miss!");

                return null;
            }

            // 若 MySQL 中存在，则将查询到的结果加入到 Redis 中
            Map<String, Object> shopMap = BeanUtil.beanToMap(shop, new HashMap<>(),
                    CopyOptions.create()
                            .setIgnoreNullValue(true)
                            .setFieldValueEditor((fieldName, fieldValue) -> {
                                if (fieldValue == null) return "";
                                return fieldValue.toString();
                            }));

            log.info("MySQL Hit!");

            stringRedisTemplate.opsForHash().putAll(tokenKey, shopMap);
            stringRedisTemplate.expire(tokenKey, RedisConstants.CACHE_SHOP_TTL, TimeUnit.MINUTES);

        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        } finally {
            unlock(lockKey);
        }

        return shop;
    }

    public Shop queryWithPassThrough(Long id) {
        String tokenKey = RedisConstants.CACHE_SHOP_KEY + id;

        // 从 Redis 中查找商品
        Map<Object, Object> cachedShop = stringRedisTemplate.opsForHash().entries(tokenKey);

        // 如果 Redis 命中了 空对象 标记，直接返回
        if (cachedShop.containsKey("isNull")) {
            log.info("Redis Hit NULL Object");

            return null;
        }

        // 若 Redis 中存在，直接返回
        if (!cachedShop.isEmpty()) {
            Shop shop = BeanUtil.fillBeanWithMap(cachedShop, new Shop(), false);
            log.info("Redis Hit!");
            return shop;
        }

        // 若 Redis 中不存在，则去 MySQL 中查询
        log.info("Redis Miss!");

        Shop shop = shopMapper.selectById(id);

        // 若 MySQL 中也不存在，则返回错误
        if (shop == null) {
            Map<Object, Object> emptyMap = new HashMap<>();
            emptyMap.put("isNull", "true");

            stringRedisTemplate.opsForHash().putAll(tokenKey, emptyMap);
            stringRedisTemplate.expire(tokenKey, RedisConstants.CACHE_NULL_TTL, TimeUnit.MINUTES);

            log.info("MySQL Miss!");

            return null;
        }

        // 若 MySQL 中存在，则将查询到的结果加入到 Redis 中
        Map<String, Object> shopMap = BeanUtil.beanToMap(shop, new HashMap<>(),
                CopyOptions.create()
                        .setIgnoreNullValue(true)
                        .setFieldValueEditor((fieldName, fieldValue) -> {
                            if (fieldValue == null) return "";
                            return fieldValue.toString();
                        }));

        log.info("MySQL Hit!");

        stringRedisTemplate.opsForHash().putAll(tokenKey, shopMap);
        stringRedisTemplate.expire(tokenKey, RedisConstants.CACHE_SHOP_TTL, TimeUnit.MINUTES);

        // 返回结果
        return shop;
    }

    public boolean trylock(String key) {
        Boolean flag = stringRedisTemplate.opsForValue().setIfAbsent(key, "1");
        return BooleanUtil.isTrue(flag);
    }

    public void unlock(String key) {
        stringRedisTemplate.delete(key);
    }

    @Override
    @Transactional
    public Result updateShop(Shop shop) {

        Long id = shop.getId();
        if (id == null) {
            return Result.fail("Shop Id is Empty!");
        }

        // 写入数据库，删除缓存
        updateById(shop);
        stringRedisTemplate.delete(RedisConstants.CACHE_SHOP_KEY + id);

        return Result.ok();
    }
}
