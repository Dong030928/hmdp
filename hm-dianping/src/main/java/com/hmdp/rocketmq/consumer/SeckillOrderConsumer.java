package com.hmdp.rocketmq.consumer;

import com.hmdp.entity.VoucherOrder;
import com.hmdp.rocketmq.entity.SeckillOrderMsg;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.utils.RocketMQConstants;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;

@Slf4j
@Service
@RocketMQMessageListener(
        topic = "seckill-order",
        consumerGroup = "${rocketmq.consumer.group}",
        selectorExpression = "create"   // 或 "*"
)
public class SeckillOrderConsumer implements RocketMQListener<SeckillOrderMsg> {

    @Resource
    private IVoucherOrderService voucherOrderService;

    @Override
    public void onMessage(SeckillOrderMsg msg) {

        VoucherOrder vo = new VoucherOrder();
        vo.setId(msg.getOrderId());
        vo.setUserId(msg.getUserId());
        vo.setVoucherId(msg.getVoucherId());

        voucherOrderService.createVoucherOrder(vo);

        log.info("create order success, orderId={}", msg.getOrderId());
    }
}