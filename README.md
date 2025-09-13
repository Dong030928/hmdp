Study HMDP~

### 短信登陆

![image-20250913104218165](C:\Code\Java\hmdp\note-picture\基于Session登录流程图.png)

**ThreadLocal**：前端向后端发起的每一次请求，即为创建了一个线程，当前端访问核心业务的时候，需要校验用户的登陆状态，如果校验通过，则可以直接在每个线程的内部创建一个`Map`将用户的信息保存起来，则后续的所有业务都可以从里面取出。各个线程有独立的空间，互不干扰。

生成随机数用 `hutool` 包下的方法: 

```java
String code = RandomUtil.randomNumbers(6);	
```



<img src="C:\Code\Java\hmdp\note-picture\Session存储及访问流程.png" alt="image-20250913201709077" style="zoom: 33%;" />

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
