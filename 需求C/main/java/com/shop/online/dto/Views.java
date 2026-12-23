package com.shop.online.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 所有响应视图对象，字段命名与前端 api.js 契约一致。
 */
public final class Views {

    private Views() {
    }

    public record LoginResult(String token, String role, String username, long id) {
    }

    public record ProductView(
            long id,
            String name,
            String description,
            BigDecimal price,
            int stock,
            String imageUrl,
            List<String> images,
            Long categoryId,
            String categoryName,
            String status,
            int sales,
            LocalDateTime createdAt) {
    }

    public record CartItemView(
            long productId,
            String name,
            BigDecimal price,
            int stock,
            int quantity,
            String imageUrl) {
    }

    public record OrderItemView(
            long productId,
            String name,
            BigDecimal price,
            int quantity,
            String imageUrl,
            BigDecimal refundedAmount) {
    }

    /**
     * 下单时固化的收货地址快照，后续编辑地址簿不影响历史订单。
     */
    public record DeliveryAddressSnapshot(
            Long addressId,
            String receiverName,
            String receiverPhone,
            String detailAddress) {
    }

    public record ShipmentView(
            String carrierCode,
            String carrierName,
            String trackingNo,
            LocalDateTime shippedAt,
            LocalDateTime updatedAt, boolean signed) {
    }

    /**
     * 整单模拟退款摘要（仅已支付订单取消时产生）。
     */
    public record RefundSummaryView(
            String type,
            BigDecimal amount,
            String status,
            LocalDateTime refundedAt,
            String remark) {
    }

    public record OrderView(
            long id,
            String orderNo,
            long customerId,
            String buyerName,
            String buyerPhone,
            String tradePlace,
            String status,
            String paymentStatus,
            String paymentChannel,
            BigDecimal totalAmount,
            DeliveryAddressSnapshot deliveryAddress,
            ShipmentView shipment,
            RefundSummaryView refundSummary,
            LocalDateTime paidAt,
            LocalDateTime createdAt,
            List<OrderItemView> items,
            List<String> allowedActions,
            String cancelledBy) {
    }

    public record TrackingNodeView(
            String code,
            String description,
            LocalDateTime occurredAt) {
    }

    public record TrackingView(
            long orderId,
            String orderNo,
            String orderStatus,
            String carrierCode,
            String carrierName,
            String trackingNo,
            LocalDateTime shippedAt,
            LocalDateTime updatedAt,
            List<TrackingNodeView> nodes) {
    }

    public record AddressView(
            long id,
            String receiverName,
            String receiverPhone,
            String region,
            String detailAddress,
            boolean isDefault,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    public record PaymentAttemptView(
            long id,
            String requestId,
            String channel,
            BigDecimal amount,
            String result,
            String failureReason,
            LocalDateTime createdAt) {
    }

    public record PaymentResultView(
            long orderId,
            String orderNo,
            String orderStatus,
            String paymentStatus,
            PaymentAttemptView attempt) {
    }

    public record AfterSaleImageView(
            long id,
            String fileName,
            String contentType,
            long fileSize,
            String url) {
    }

    public record AfterSaleView(
            long id,
            String afterSaleNo,
            long orderId,
            String orderNo,
            long productId,
            String productName,
            String title,
            String description,
            String status,
            String resultType,
            BigDecimal refundAmount,
            BigDecimal itemPaidAmount,
            BigDecimal refundedAmount,
            String merchantRemark,
            List<AfterSaleImageView> images,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            LocalDateTime closedAt) {
    }

    public record CategoryView(long id, String name, Long parentId, List<CategoryView> children) {
    }

    public record CustomerView(
            long id,
            String username,
            String phone,
            String defaultTradePlace,
            LocalDateTime createdAt,
            long orderCount,
            BigDecimal totalSpent) {
    }
}
