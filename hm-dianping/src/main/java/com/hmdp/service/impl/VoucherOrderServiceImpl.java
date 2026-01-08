package com.hmdp.service.impl;

import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.rocketmq.entity.SeckillOrderMsg;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.RocketMQConstants;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.redisson.api.RedissonClient;
import org.springframework.aop.framework.AopContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.PostConstruct;
import javax.annotation.Resource;
import java.util.Collections;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * <p>
 *  服务实现类
 * </p>
 */
@Slf4j
@Service
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {

    @Resource
    private ISeckillVoucherService seckillVoucherService;

    @Resource
    private RedisIdWorker redisIdWorker;        // 全局ID生成

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private RedissonClient redissonClient;      // 分布式锁 Redisson

    @Resource
    private RocketMQTemplate rocketMQTemplate;

//    private BlockingQueue<VoucherOrder> orderTasks = new ArrayBlockingQueue<>(1024 * 1024);      // 阻塞队列

    private ExecutorService SECKILL_ORDER_EXECUTOR = Executors.newSingleThreadExecutor();

    @Resource
    private IVoucherOrderService proxy;

    /**
     * 在类初始化后，就开始提交任务
     */
//    @PostConstruct
//    private void init() {
//        SECKILL_ORDER_EXECUTOR.submit(new VoucherOrderHandler());
//    }
//
//    private class VoucherOrderHandler implements Runnable {
//
//        @Override
//        public void run() {
//            while (true) {
//                try {
//                    VoucherOrder voucherOrder = orderTasks.take();
//
//                    proxy.createVoucherOrder(voucherOrder);
//                } catch (Exception e) {
//                    log.error("处理订单异常", e);
//                }
//
//            }
//        }
//    }

    private static final DefaultRedisScript<Long> SECKILL_SCRIPT;
    static {
        SECKILL_SCRIPT = new DefaultRedisScript<>();
        SECKILL_SCRIPT.setLocation(new ClassPathResource("seckill.lua"));
        SECKILL_SCRIPT.setResultType(Long.class);
    }

    @Override
    public Result seckillVoucherByScript(Long voucherId) {
        Long userId = UserHolder.getUser().getId();
        long orderId = redisIdWorker.nextId("order");

        // Lua 脚本实现秒杀库存、一人一单、是否抢购成功的逻辑
        Long result = stringRedisTemplate.execute(
                SECKILL_SCRIPT,
                Collections.emptyList(),
                String.valueOf(voucherId), String.valueOf(userId), String.valueOf(orderId)
        );
        int r = result.intValue();
        if (r != 0) {
            return Result.fail(r == 1 ? "优惠券库存不足，谢谢参与！" : "请勿重复抢购");
        }

        // 抢购成功
        // 将订单信息发送到 MQ
        String destination = RocketMQConstants.SECKILL_TOPIC + ":" + RocketMQConstants.SECKILL_TAG;
        SeckillOrderMsg msg = new SeckillOrderMsg(orderId, userId, voucherId);

        try {
            log.info("发送下单...");
            rocketMQTemplate.syncSend(destination, msg);
            log.info("发送下单消息成功！");
        } catch (Exception e) {
            log.error("发送下单消息失败，orderId={}", orderId, e);
            return Result.fail("系统繁忙，请稍后重试");
        }

        return Result.ok(orderId);
    }

//    @Override
//    public Result seckillVoucherByScript(Long voucherId) {
//        Long userId = UserHolder.getUser().getId();
//
//        // Lua 脚本实现秒杀库存、一人一单、是否抢购成功的逻辑
//        Long result = stringRedisTemplate.execute(
//                SECKILL_SCRIPT,
//                Collections.emptyList(),
//                String.valueOf(voucherId), String.valueOf(userId)
//        );
//        int r = result.intValue();
//        if (r != 0) {
//            return Result.fail(r == 1 ? "优惠券库存不足，谢谢参与！" : "请勿重复抢购");
//        }
//
//        // 抢购成功
//        // 创建订单实体
//        VoucherOrder voucherOrder = new VoucherOrder();
//        long orderId = redisIdWorker.nextId("order");
//        voucherOrder.setId(orderId);        // 订单 ID
//        voucherOrder.setUserId(userId);     // 用户 ID
//        voucherOrder.setVoucherId(voucherId);   // 优惠券 ID
//
//        // 将订单信息保存到阻塞队列
//        if (!orderTasks.offer(voucherOrder)) {
//            return Result.fail("系统繁忙，请稍后再试！");
//        }
//
//        return Result.ok(orderId);
//    }

    /**
    @Override
    public Result seckillVoucher(Long voucherId) {
        // 1. 根据 id 查询优惠券
        SeckillVoucher seckillVoucher = seckillVoucherService.getById(voucherId);

        // 2. 判断是否开始
        if (seckillVoucher.getBeginTime().isAfter(LocalDateTime.now())) {
            return Result.fail("尚未到活动时间！");
        }

        // 3. 判断是否结束
        if (seckillVoucher.getEndTime().isBefore(LocalDateTime.now())) {
            return Result.fail("活动已经结束！");
        }

        // 4. 判断优惠券的库存是否充足
        if (seckillVoucher.getStock() <= 0) {
            return Result.fail("优惠券已被抢光！");
        }

        Long userId = UserHolder.getUser().getId();

        // Redis 实现分布式锁
//        SimpleRedisLock lock = new SimpleRedisLock("order:" + userId, stringRedisTemplate);
        RLock lock = redissonClient.getLock("order:" + userId);
        boolean isLock = lock.tryLock();

        if (!isLock) {
            return Result.fail("服务器繁忙，请稍后再试！");
        }

        try {
            IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
            return proxy.createVoucherOrder(voucherId);
        } finally {
            lock.unlock();
        }

    }
*/

    @Override
    @Transactional
    public void createVoucherOrder(VoucherOrder voucherOrder) {
        Long userId = voucherOrder.getUserId();
        int count = query().eq("user_id", userId).eq("voucher_id", voucherOrder.getVoucherId()).count();
        if (count > 0) {
            log.info("不可重复领取！");
            return;
        }

        // 扣减库存
        boolean success = seckillVoucherService.update()
                .setSql("stock = stock - 1")
                .eq("voucher_id", voucherOrder.getVoucherId())
                .gt("stock", 0)
                .update();
        if (!success) {
            log.info("优惠券已被抢光！");
            return;
        }

        save(voucherOrder);
    }
}
