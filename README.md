Study HMDP

（详细的讲解以及案例去黑马的笔记查看，此笔记只写一些学习过程中偏理论的知识）

## 1. 短信登陆

![image-20250913104218165](.\note-picture\基于Session登录流程图.png)

**ThreadLocal**：前端向后端发起的每一次请求，即为创建了一个线程，当前端访问核心业务的时候，需要校验用户的登陆状态，如果校验通过，则可以直接在每个线程的内部创建一个`Map`将用户的信息保存起来，则后续的所有业务都可以从里面取出。各个线程有独立的空间，互不干扰。



生成随机数用 `hutool` 包下的方法: 

```java
String code = RandomUtil.randomNumbers(6);	
```



<img src=".\note-picture\Session存储及访问流程.png" alt="image-20250913201709077" style="zoom: 33%;" />

核心流程（三步闭环）

1. **Session 创建**
   - 后端首次调用 `session.setAttribute()`时创建 Session
   - 生成唯一 SessionID（如 `JSESSIONID=ABC123`）
   - **数据存储**：Session 内容存于**服务器端**（内存/Redis/数据库）
2. **ID 传递**
   - 通过 `Set-Cookie`响应头将 SessionID 返回浏览器
   - 浏览器自动存储为 Cookie（内存或硬盘）
3. **会话维持**
   - 后续请求**自动携带** Cookie 中的 SessionID
   - 后端通过 SessionID **定位服务器存储**的 Session 数据
   - 业务代码通过 `session.getAttribute()`读取/修改数据



​	在 Java Web 开发中，拦截器（Interceptor）是 Spring MVC 框架提供的关键组件，用于在请求处理的不同阶段执行自定义逻辑。拦截器的三个核心方法 `preHandle`（在控制器方法执行之前被调用）、`postHandle`（在控制器方法执行之后，视图渲染之前被调用）和 `afterCompletion`（在整个请求完成之后或视图渲染完成后被调用）构成了请求处理的生命周期，它们分别在控制器方法执行的不同阶段被调用。

​	拦截器继承 `HandlerInterceptor` 方法，写完拦截方法后，还要在 `MvcConfig` 中进行注册，

`MvcConfig` 继承 `WebMvcConfigurer`。注意`MvcConfig`需要添加注解 `@Configuration`。



​	在写完拦截代码后运行，出现了个问题：

```java
java.lang.ClassCastException: class com.hmdp.entity.User cannot be cast to class com.hmdp.dto.UserDTO 
```

​	解决：在 `/user/login` 接口在存`Session`的时候，将 User 转为 UserDTO，实现如下：

```java
		UserDTO userDTO = new UserDTO();
        BeanUtils.copyProperties(user, userDTO);

        // 保存用户到 Session
        session.setAttribute("user", userDTO);
```



​	真实的项目肯定不止一台服务器，每个 tomcat 中都有一份属于自己的 session，假设用户第一次访问第一台 tomcat，并且把自己的信息存放到第一台服务器的 session 中，但是第二次这个用户访问到了第二台 tomcat，那么在第二台服务器上，肯定没有第一台服务器存放的 session，所以此时整个登录拦截功能就会出现问题。因此我们把 session 换成 redis，redis 数据本身就是共享的，就可以避免 session 共享的问题了。



​	在登录时，需要**将用户信息转为 `Map` 形式，以 `Hash` 类型存入到 `Redis`中，并返回 token 给前端**。用户信息转换为Map格式，通过Hutool包`BeanUtil.beanToMap()`方法:

```java
	// 将User对象转为HashMap存储
    UserDTO userDTO = BeanUtil.copyProperties(user, UserDTO.class);
    Map<String, Object> userMap = BeanUtil.beanToMap(userDTO);

    // 存储
	String token = UUID.randomUUID().toString(true);
    String tokenKey = LOGIN_USER_KEY + token;
    stringRedisTemplate.opsForHash().putAll(tokenKey, userMap);

    // 设置token有效期
    stringRedisTemplate.expire(tokenKey, LOGIN_USER_TTL, TimeUnit.MINUTES);

    // 返回token
    return Result.ok(token);
```



​	由 Spring 创建或者管理的对象可以帮忙使用依赖注入（比如类上边有`@Configuration @Component`等等的注解），而自己定义创建的对象需要自己手动进行构造函数注入。



## 2. 商户查询缓存

### Redis 存储和解析

#### Map

​	`StringRedisTemplate `要求所有的 Key 和 Value 必须为 String 类型，所以在存 Map 时，如果字段存在非 String 类型，转换方法如下：

```java
Map<String, Object> shopMap = BeanUtil.beanToMap(shop, new HashMap<>(),
                CopyOptions.create()
                        .setIgnoreNullValue(true)
                        .setFieldValueEditor((fieldName, fieldValue) -> {
                            if (fieldValue == null) return "";
                            return fieldValue.toString();
                        }));
```



​	从 Redis 中拿到 Map 并解析出来的方法：

```java
UserDTO userDTO = BeanUtil.fillBeanWithMap(user, new UserDTO(), false);
Shop shop = BeanUtil.fillBeanWithMap(cachedShop, new Shop(), false);
```



#### JSON

```java
// 转JSON
List<ShopType> typeList = query().orderByAsc("sort").list();
String typeJsonStr = JSONUtil.toJsonStr(typeList);
stringRedisTemplate.opsForValue().set(tokenKey, typeJsonStr, RedisConstants.CACHE_SHOP_TYPE_TTL, TimeUnit.DAYS);

// 解析Json
String cacheShopType = stringRedisTemplate.opsForValue().get(tokenKey);
List<ShopType> typeList = JSONUtil.toList(cacheShopType, ShopType.class);
```



### 数据库和缓存一致

​	先操作数据库，再删除缓存。

​	注意要用 `@Transactional` 添加事务回滚，保证二者操作的原子性。



### 缓存穿透问题

与黑马讲的JSON方式不同，此处我是按Hash类型来进行缓存的，并通过在MySQL未命中时，在缓存中添加对应包含`<"isNULL", "true">`的键值对，客户端再次访问时，会通过`map.containsKey("isNULL")`的方法来判断数据库中是否含有该商铺。

```java
 @Override
    public Result getById(Long id) {
        String tokenKey = RedisConstants.CACHE_SHOP_KEY + id;

        // 从 Redis 中查找商品
        Map<Object, Object> cachedShop = stringRedisTemplate.opsForHash().entries(tokenKey);

        // 如果 Redis 命中了 空对象 标记，直接返回
        if (cachedShop.containsKey("isNull")) {
            log.info("Redis Hit NULL Object");

            return Result.fail("商铺不存在！");
        }

        // 若 Redis 中存在，直接返回
        if (!cachedShop.isEmpty()) {
            Shop shop = BeanUtil.fillBeanWithMap(cachedShop, new Shop(), false);
            log.info("Redis Hit!");
            return Result.ok(shop);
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

            return Result.fail("Sorry, this shop is not exist!");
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
        return Result.ok(shop);
    }
```

缓存空对象时记得给添加较短的一个过期时间，以至于数据库中更新后，能及时在Redis中缓存过来。



### 缓存击穿问题

通过**互斥锁**以及**添加逻辑过期字段**两种方法来解决缓存击穿问题

逻辑过期和互斥锁两种方法，天然地防住了缓存穿透问题，原因：

互斥锁方法：当大量请求同时击穿一个不存在的id时，**只会有一个线程去查数据库**，其他线程阻塞等待。如果去查数据库的线程查到的是null，则写入缓存空对象（即便没写，下一次请求仍旧是只有一个线程打到数据库，其他线程还是被锁挡住，但是还是最好写缓存空对象，因为不这样做的话每次都会有大量请求等待那一个线程去访问数据库，会影响用户性能）。穿透问题已经被锁“限流”住了。

逻辑过期：缓存永远不过期，只在数据逻辑过期时**异步更新**。逻辑过期方案本身就是为热点 key 设计的，所以会在系统启动或版本发布时通过预热任务把这些 key **提前加载到 Redis** 中，并设置较长的逻辑过期时间（比如 30~60 分钟）。 因此正常运行期间，这些 key 是**永远不会物理过期**的，缓存未命中只可能发生在启动阶段或异常情况下，此时直接返回 null 或走降级数据库查询即可。

#### 添加逻辑字段(此方法调试了好久)

注意点：

	1. 释放锁的时机，是在线程池调用的函数里。
	1. 二次检查的时候不要用递归，就正常再查一次Redis即可

（递归的话，抢到锁的线程再次调用本方法 → 又会走到“过期”判断 → 又尝试获取锁 → 但锁已经被自己持有 → trylock 返回 false → 直接返回旧的 shop（跳过了二次检查的意义）。）



“expireTime ”是具体类型（LocalDateTime），Hutool 能自动正确转换。

"data" 字段在 RedisData 类中声明的是 Object 类型，**Hutool 不知道你具体想转成什么业务对象**，所以它默认把这个字段解析成最通用的 JSON 对象：

- 如果使用 FastJSON → 变成 JSONObject
- 如果使用 Jackson → 变成 LinkedHashMap
- 如果使用 Gson → 也类似

在黑马项目中使用的就是 FastJSON，所以这里 redisData.getData() 返回的就是一个 JSONObject。

```java
public Shop queryWithLogicalExpire(Long id) {
        String tokenKey = RedisConstants.CACHE_SHOP_KEY + id;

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
        Shop shop = JSONUtil.toBean(jsonObject, Shop.class);
        LocalDateTime expireTime = redisData.getExpireTime();

        // 4. 未过期则返回商铺信息
        if (expireTime.isAfter(LocalDateTime.now())) {
            return shop;
        }

        // 5. 过期，进行缓存重建
        // 5.1 尝试获取锁
        String lockKey = RedisConstants.LOCK_SHOP_KEY + id;
        boolean isLock = trylock(lockKey);

        // 5.2. 如果获取锁失败，则返回旧的商铺信息
        if (!isLock) return shop;

        // 5.3 获取锁成功，则重建缓存
        // 5.4. 二次检查缓存是否更新
        String jsonAfterLock = stringRedisTemplate.opsForValue().get(tokenKey);
        if (StrUtil.isNotBlank(jsonAfterLock)) {
            RedisData newRedisData = JSONUtil.toBean(jsonAfterLock, RedisData.class);
            JSONObject newData = (JSONObject) newRedisData.getData();

            Shop newShop = JSONUtil.toBean(newData, Shop.class);
            if (newRedisData.getExpireTime().isAfter(LocalDateTime.now())) {
                return newShop;
            }
        }

        // 5.5. 通过线程池，创建独立线程更新缓存
        CACHE_BUILD_EXECUTOR.submit(() -> {
            try {
                this.saveShop2Redis(id, 10L);
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                unlock(lockKey);
            }
        });

        // 5.5. 返回结果
        return shop;
}
```



### 封装Redis工具类（重点）

基于StringRedisTemplate封装一个缓存工具类，满足下列需求：

* 方法1：将任意Java对象序列化为json并存储在string类型的key中，并且可以设置TTL过期时间
* 方法2：将任意Java对象序列化为json并存储在string类型的key中，并且可以设置逻辑过期时间，用于处理缓存击穿问题

* 方法3：根据指定的key查询缓存，并反序列化为指定类型，利用缓存空值的方式解决缓存穿透问题
* 方法4：根据指定的key查询缓存，并反序列化为指定类型，需要利用逻辑过期解决缓存击穿问题将逻辑进行封装



#### CacheClient.java类

```java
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
```



应用：

```java
 @Resource
 private CacheClient cacheClient;

 @Override
 public Result queryById(Long id) {
        // 缓存空对象方法解决缓存穿透
//        Shop shop = cacheClient.queryWithPassThrough(
//                RedisConstants.CACHE_SHOP_KEY, id, Shop.class,
//                this::getById, RedisConstants.CACHE_SHOP_TTL, TimeUnit.MINUTES
//        );


        // 添加逻辑过期字段解决缓存击穿
        Shop shop = cacheClient.queryWithLogicalExpire(
                RedisConstants.CACHE_SHOP_KEY, id, Shop.class,
                this::getById, 10L, TimeUnit.SECONDS
        );
     
        if (shop == null) {
            return Result.fail("Shop is not exist!");
        }

        return Result.ok(shop);
    }
```



注意方法3中缓存空对象的时间不是用所传的参数:

```java
if (r == null) {
    set(tokenKey, "", RedisConstants.CACHE_NULL_TTL, TimeUnit.MINUTES);
    return null;
}
```



## 3.优惠券秒杀

### 全局ID生成器

​	一种在分布式系统下用来生成全局唯一ID的工具

​	Redis的String数据结构有自增功能，但是安全性不容易保证，因此可以通过“符号位(1bit) + 时间戳(31bit) + 序列号(32bit)”的方式来拼接。

全局唯一ID生成策略：

1. UUID
2. Redis自增
3. SnowFlake雪花算法
4. 数据库自增（单列出来一张表用来做自增）

Redis自增策略：

1. 每天一个Key，方便统计订单量。
2. ID构造为：符号位(1bit) + 时间戳(31bit) + 序列号(32bit)



### 实现秒杀下单

涉及到两张及两张表以上的业务逻辑，记得加`@Transactional`

## [⭐️乐观锁和悲观锁](https://javaguide.cn/java/concurrent/java-concurrent-questions-02.html#⭐️乐观锁和悲观锁)

```java
boolean success = seckillVoucherService.update()
                .setSql("stock = stock - 1")
                .eq("voucher_id", voucherId)
                .gt("stock", 0)
                .update();
```



在高并发秒杀/优惠券发放系统中，**单一库存记录（单行/键）会成为全链路的最大串行瓶颈与热点**，其根本原因在于：

1. 存储层锁粒度过粗
   - MySQL InnoDB 行锁、次键锁（Gap/Next-Key Lock）导致大量线程在同一行上发生锁等待与锁升级，甚至引发死锁检测开销。
   - Redis 单 key 成为超级热点，引发单线程执行器排队、CPU 100% 以及频繁的缓存行伪共享（false sharing）。
2. **原子操作竞争放大** 无论是 UPDATE ... WHERE stock > 0 的乐观锁重试，还是 DECR/INCRBY 的单指令 CAS，都会退化为串行执行，实际吞吐被限制在单核/单实例级别（MySQL ~5k TPS，Redis 单 key ~100k QPS）。
3. **缓存一致性与网络放大效应** 单热点会引发大规模缓存失效风暴（thundering herd）、MQ 堆积、DB 主从延迟激增，形成系统级雪崩。

**业界一致的解决方案是对库存进行多维度热分散（Hotspot Dispersion）**，核心思想是**将单一逻辑库存 → 多条物理计数单元**，常见层次如下：

- **L0**：Nginx/OpenResty Lua 共享内存槽位（百～千级 QPS 直接本地拦截）
- **L1**：进程内分段计数器（LongAdder/AtomicLongArray 8～64 段，百万级 QPS 本地消化）
- **L2**：Redis 分桶/分片（64～1024 个独立 key，通常配合 Lua 脚本原子扣减）
- **L3**：分布式锁/事务表仅用于最终一致性补偿

通过上述多层、粗粒度到细粒度的库存拆分，将原来集中在单一行/单 key 上的指数级锁竞争，转化为大量独立计数单元的近似无锁并行操作，使系统整体吞吐量提升 1～3 个数量级，同时将超卖风险控制在可补偿的千分级以内。



### 一人一单功能

不建议把`synchronized`加在方法上，因为如果这样，每个请求过来之后都会加上锁，从而让业务变成了串行执行，严重影响了性能。因此只需要针对不同的用户（userId）加上不同的锁就可以了（悲观锁）。

注意在释放锁的时候一定是要在事务提交后，而通过`@Transactional`注解标识的方法，是在方法结束之后才提交事务的，因此悲观锁的范围应该是一整个方法。

**在同一个类里，@Transactional 方法 A 调用了本类中另一个 @Transactional 方法 B，为什么事务完全不生效？**

答： **因为你直接调用的是 this.B()，走的不是 Spring 的代理对象，而是直接走原生对象，Spring 的 AOP 切面（包括 @Transactional）完全被绕过。**



解决方案：通过AOP拿到代理对象

```java
		Long userId = UserHolder.getUser().getId();

/**
*在 Java 中，synchronized 锁的是对象的内存地址，而非字符串的内容。Long.toString() 返回的是堆上新的 String 实例，不同线程拿到的是不同对象，导致锁失效。必须通过 .intern() 将字符串放入常量池，才能保证同一个用户在整个 JVM 生命周期内始终持有同一把锁对象，从而实现正确、高效的‘按用户分片锁’（per-user locking）。
*/
        synchronized (userId.toString().intern()) {
            IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
            return proxy.createVoucherOrder(voucherId);
        }
```

引入依赖：

```xml
<dependency>
    <groupId>org.aspectj</groupId>
    <artifactId>aspectjweaver</artifactId>
</dependency>
```

在启动类上添加注解 `@EnableAspectJAutoProxy(exposeProxy = true)`



单体项目在单机下，`synchronized`可以锁住。但是如果在集群下（项目部署在多个服务器以实现负载均衡），便会有多个tomcat，也即多个JVM，而每个JVM内部的锁监视器相互独立，因此每一个服务器至少有一个都会成功，存在线程安全问题。

要实现多个JVM只能使用同一把锁，分布式锁应运而生。



## 4. 分布式锁

基于 Redis 实现分布式锁时需要实现的两个基本方法：

* 获取锁：

  * 互斥：确保只能有一个线程获取锁
  * 非阻塞：尝试一次，成功返回true，失败返回false

  ```markdown
  SET lock thread1 NX EX 10
  # NX是互斥，EX是设置超时时间
  ```

  

* 释放锁：

  * 手动释放
  * 超时释放：获取锁时添加一个超时时间




**负载均衡：**

使用 Nginx 反向代理，只需要写下这样一段配置：

```
upstream backend {
    server 192.168.1.10;
    server 192.168.1.11;
    server 192.168.1.12;
}

location / {
    proxy_pass http://backend;
}
```

由 3 台服务器组成了一个集群，Nginx 会自动把收到的请求分配给它们。







## 开发中遇到的问题

### 逻辑过期方案查询商铺时为空

1.在使用逻辑过期方案查询商铺时，发现同一个 id 在 Controller 能收到参数，但 Service 层却直接返回 null。 

经过排查发现，根本不是 Spring 传参丢失，而是该 id 并未在系统启动时完成预热，导致逻辑过期方案在第一行判断 Redis key 不存在时直接 return null，连数据库都不查；而互斥锁方案会穿透到数据库，因此能正常返回。 这造成了『同一个 id、两种方案结果完全相反』的假象。 最终结论：逻辑过期方案的命门在于『必须提前预热』，否则等同于自废武功。



2.现象：使用互斥锁方案查询时，无法命中通过逻辑过期方式预热到 Redis 的数据 

根本原因：两种方案在同一个 key 下使用了完全不同的数据结构—— 逻辑过期存的是 RedisData（外层结构：{expireTime + data{Shop}}） 互斥锁存的是纯 Shop 实体（散装 field-value） 导致同 key 异结构，互相完全读不到，造成“缓存明明在，但就是查不到”的终极玄学 bug 解决方案：全局统一数据结构（推荐全项目使用 String + JSON），所有缓存操作强制走统一工具类 CacheClient，杜绝 Hash 与 String 混用
