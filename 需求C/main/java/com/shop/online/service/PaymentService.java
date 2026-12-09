package com.shop.online.service;

import com.shop.online.dto.Requests;
import com.shop.online.dto.Views;
import com.shop.online.exception.BusinessException;
import com.shop.online.repository.OrderRepository;
import com.shop.online.repository.PaymentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Set;

/**
 * 课程演示用的线上支付。四种渠道统一走本地模拟，不接真实收单，不发生真实扣款。
 */
@Service
public class PaymentService {

    public static final String PAYMENT_PENDING = "PENDING_PAYMENT";
    public static final String PAYMENT_PAID = "PAID";

    private static final Set<String> CHANNELS = Set.of("BANK_CARD", "CREDIT_CARD", "ALIPAY", "WECHAT");

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;

    public PaymentService(OrderRepository orderRepository, PaymentRepository paymentRepository) {
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
    }

    /**
     * 模拟支付并确认订单。
     * 同一 requestId 重复提交返回首次结果；独立 requestId 重放成功结果也只落一笔成功支付。
     */
    @Transactional
    public Views.PaymentResultView pay(long customerId, long orderId, Requests.Payment request) {
        String channel = normalizeChannel(request.channel());
        boolean simulateFail = "FAIL".equals(normalizeSimulateResult(request.simulateResult()));
        String requestId = request.requestId().trim();

        OrderRepository.OrderLockRow lock = orderRepository.lockById(orderId)
                .orElseThrow(() -> BusinessException.notFound("订单不存在"));
        if (lock.customerId() != customerId) {
            throw BusinessException.notFound("订单不存在");
        }
        if (lock.paymentStatus() == null) {
            throw BusinessException.conflict("该订单为线下交易订单，不支持线上支付");
        }
        if (OrderService.STATUS_CANCELLED.equals(lock.status())) {
            throw BusinessException.conflict("订单已取消，无法支付");
        }
        if (PAYMENT_PAID.equals(lock.paymentStatus())) {
            return paidResult(lock, requestId);
        }

        var existing = paymentRepository.findAttempt(orderId, requestId);
        if (existing.isPresent()) {
            return new Views.PaymentResultView(lock.id(), lock.orderNo(), lock.status(),
                    lock.paymentStatus(), toAttempt(existing.get()));
        }

        if (simulateFail) {
            long attemptId = paymentRepository.insertAttempt(
                    orderId, requestId, channel, lock.totalAmount(), "FAILED", "模拟支付失败");
            return new Views.PaymentResultView(lock.id(), lock.orderNo(), lock.status(),
                    PAYMENT_PENDING, new Views.PaymentAttemptView(
                    attemptId, requestId, channel, lock.totalAmount(), "FAILED", "模拟支付失败",
                    LocalDateTime.now()));
        }

        LocalDateTime now = LocalDateTime.now();
        long attemptId = paymentRepository.insertAttempt(
                orderId, requestId, channel, lock.totalAmount(), "SUCCESS", null);
        paymentRepository.insertSuccess(orderId, requestId, channel, lock.totalAmount(), now);
        orderRepository.markPaid(orderId, now);
        return new Views.PaymentResultView(lock.id(), lock.orderNo(), lock.status(),
                PAYMENT_PAID, new Views.PaymentAttemptView(
                attemptId, requestId, channel, lock.totalAmount(), "SUCCESS", null, now));
    }

    private Views.PaymentResultView paidResult(OrderRepository.OrderLockRow lock, String requestId) {
        PaymentRepository.SuccessRow success = paymentRepository.findSuccess(lock.id())
                .orElseThrow(() -> BusinessException.conflict("支付记录缺失，请联系管理员"));
        Views.PaymentAttemptView attempt = paymentRepository.findAttempt(lock.id(), requestId)
                .map(this::toAttempt)
                .orElseGet(() -> new Views.PaymentAttemptView(
                        0L, success.requestId(), success.channel(), success.amount(),
                        "SUCCESS", null, success.paidAt()));
        return new Views.PaymentResultView(lock.id(), lock.orderNo(), lock.status(),
                PAYMENT_PAID, attempt);
    }

    private Views.PaymentAttemptView toAttempt(PaymentRepository.AttemptRow row) {
        return new Views.PaymentAttemptView(
                row.id(), row.requestId(), row.channel(), row.amount(),
                row.result(), row.failureReason(), row.createdAt());
    }

    private String normalizeChannel(String channel) {
        String value = channel == null ? "" : channel.trim().toUpperCase(Locale.ROOT);
        if (!CHANNELS.contains(value)) {
            throw BusinessException.badRequest("支付渠道仅支持 BANK_CARD、CREDIT_CARD、ALIPAY、WECHAT");
        }
        return value;
    }

    private String normalizeSimulateResult(String simulateResult) {
        if (simulateResult == null || simulateResult.isBlank()) {
            return "SUCCESS";
        }
        String value = simulateResult.trim().toUpperCase(Locale.ROOT);
        if (!"SUCCESS".equals(value) && !"FAIL".equals(value)) {
            throw BusinessException.badRequest("simulateResult 仅支持 SUCCESS 或 FAIL");
        }
        return value;
    }
}
