Study HMDP

（详细的讲解以及案例去黑马的笔记查看，此笔记只写一些学习过程中偏理论的知识）

### 短信登陆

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

