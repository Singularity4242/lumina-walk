package com.luminawalk.service.impl;


import com.luminawalk.dto.Result;
import com.luminawalk.dto.UserDTO;
import com.luminawalk.entity.VoucherOrder;
import com.luminawalk.service.IPaymentService;
import com.luminawalk.service.IVoucherOrderService;
import com.luminawalk.utils.UserHolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;


import static com.luminawalk.utils.RedisConstants.SECKILL_ORDER_PENDING_KEY;

@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentServiceImpl implements IPaymentService {

    private final IVoucherOrderService voucherOrderService;
    private final StringRedisTemplate stringRedisTemplate;


    @Override
    public Result createPayment(Long orderId, Integer payType) {
        boolean updated = voucherOrderService.lambdaUpdate()
                .eq(VoucherOrder::getId, orderId)
                .eq(VoucherOrder::getStatus, VoucherOrder.STATUS_UNPAID)
                .set(VoucherOrder::getPayType, payType)
                .update();
        if (!updated) {
            return Result.fail(voucherOrderService.getById(orderId) == null ? "订单不存在" : "订单状态不正确");
        }

        log.info("创建支付订单：订单ID={}, 支付方式={}", orderId, payType);
        return Result.ok("支付订单创建成功");
    }

    @Override
    public Result simulatePaymentCallback(Long orderId) {
        return handlePaymentCallback(orderId);
    }

    @Override
    public Result wechatPayCallback(Long orderId) {
        log.info("收到微信支付回调：订单ID={}", orderId);
        return handlePaymentCallback(orderId);
    }

    @Override
    public Result alipayCallback(Long orderId) {
        log.info("收到支付宝支付回调：订单ID={}", orderId);
        return handlePaymentCallback(orderId);
    }

    private Result handlePaymentCallback(Long orderId) {
        try {
            LocalDateTime now = LocalDateTime.now();
            boolean paid = voucherOrderService.lambdaUpdate()
                    .eq(VoucherOrder::getId, orderId)
                    .eq(VoucherOrder::getStatus, VoucherOrder.STATUS_UNPAID)
                    .set(VoucherOrder::getStatus, VoucherOrder.STATUS_PAID)
                    .set(VoucherOrder::getPayTime, now)
                    .set(VoucherOrder::getUpdateTime, now)
                    .update();
            if (paid) {
                log.info("订单支付成功，订单ID={}", orderId);
                return Result.ok("支付成功");
            }

            VoucherOrder order = voucherOrderService.getById(orderId);
            if (order == null) {
                return Result.fail("订单不存在！");
            }

            if (VoucherOrder.STATUS_PAID.equals(order.getStatus())) {
                log.info("订单已支付，订单ID={}", orderId);
                return Result.ok("订单已支付");
            }

            log.warn("订单状态不正确，无法支付，订单ID={}, 状态={}", orderId, order.getStatus());
            return Result.fail("订单状态不正确");
        } catch (Exception e) {
            log.error("支付回调处理异常，订单ID={}", orderId, e);
            return Result.fail("支付回调处理失败");
        }
    }

    @Override
    public Result checkPaymentStatus(Long orderId) {
        VoucherOrder order = voucherOrderService.getById(orderId);
        if (order != null) {
            return Result.ok(order.getStatus());
        }

        UserDTO user = UserHolder.getUser();
        String pendingUserId = stringRedisTemplate.opsForValue().get(SECKILL_ORDER_PENDING_KEY + orderId);
        if (!StringUtils.hasText(pendingUserId)) {
            return Result.fail("订单不存在");
        }
        if (user == null || user.getId() == null || !pendingUserId.equals(String.valueOf(user.getId()))) {
            return Result.fail("订单不属于当前用户");
        }
        return Result.ok(0);
    }
}
