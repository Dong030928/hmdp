package com.hmdp.rocketmq.entity;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class SeckillOrderMsg implements Serializable {

    private Long orderId;

    private Long userId;

    private Long voucherId;

}
