package com.shop.online.dto;

import javax.validation.constraints.DecimalMin;
import javax.validation.constraints.Min;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotEmpty;
import javax.validation.constraints.NotNull;
import javax.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/**
 * 所有请求体 DTO。
 */
public final class Requests {

    private Requests() {
    }

    public record Login(
            @NotBlank(message = "用户名不能为空") String username,
            @NotBlank(message = "密码不能为空") String password) {
    }

    public record Register(
            @NotBlank(message = "用户名不能为空")
            @Size(min = 3, max = 20, message = "用户名长度需为 3-20 个字符") String username,
            @NotBlank(message = "密码不能为空")
            @Size(min = 6, max = 32, message = "密码长度需为 6-32 个字符") String password,
            @NotBlank(message = "电话不能为空")
            @Size(max = 20, message = "电话长度不能超过 20 个字符") String phone,
            @NotBlank(message = "默认交易地点不能为空")
            @Size(max = 200, message = "默认交易地点不能超过 200 个字符") String defaultTradePlace) {
    }

    public record ProductSave(
            @NotBlank(message = "商品名称不能为空")
            @Size(max = 100, message = "商品名称不能超过 100 个字符") String name,
            @NotNull(message = "商品价格不能为空")
            @DecimalMin(value = "0.01", message = "商品价格必须大于 0") BigDecimal price,
            @NotNull(message = "库存数量不能为空")
            @Min(value = 0, message = "库存数量不能为负数") Integer stock,
            String description,
            String imageUrl,
            List<String> images,
            Long categoryId) {
    }

    public record CartAdd(
            @NotNull(message = "商品 ID 不能为空") Long productId,
            @Min(value = 1, message = "数量至少为 1") int quantity) {
    }

    public record CartUpdate(
            @Min(value = 1, message = "数量至少为 1") int quantity) {
    }

    /**
     * 下单：传 deliveryAddressId 即创建 C 配送订单（待支付）；
     * 不传则保持 B 的线下交易订单行为。
     */
    public record Checkout(
            @NotEmpty(message = "请选择要下单的商品") List<Long> productIds,
            Long deliveryAddressId,
            String tradePlace) {
    }

    public record StatusChange(
            @NotBlank(message = "目标状态不能为空") String status,
            @Size(max = 20, message = "承运商编码不能超过 20 个字符") String carrierCode,
            @Size(max = 64, message = "运单号不能超过 64 个字符") String trackingNo) {
    }

    public record AddressSave(
            @NotBlank(message = "收件人不能为空")
            @Size(max = 50, message = "收件人不能超过 50 个字符") String receiverName,
            @NotBlank(message = "收件电话不能为空")
            @Size(max = 20, message = "收件电话不能超过 20 个字符") String receiverPhone,
            @Size(max = 100, message = "省市区不能超过 100 个字符") String region,
            @NotBlank(message = "详细地址不能为空")
            @Size(max = 200, message = "详细地址不能超过 200 个字符") String detailAddress,
            Boolean isDefault) {
    }

    /**
     * simulateResult 仅用于课程演示：SUCCESS（默认）或 FAIL。
     */
    public record Payment(
            @NotBlank(message = "支付渠道不能为空")
            @Size(max = 20, message = "支付渠道不能超过 20 个字符") String channel,
            @NotBlank(message = "请求标识不能为空")
            @Size(max = 64, message = "请求标识不能超过 64 个字符") String requestId,
            @Size(max = 20, message = "模拟结果取值不正确") String simulateResult) {
    }

    public record AfterSaleStatusUpdate(
            @NotBlank(message = "目标状态不能为空") String status,
            @Size(max = 30, message = "处理结果取值不正确") String resultType,
            @DecimalMin(value = "0.00", message = "退款金额不能为负数") BigDecimal refundAmount,
            @Size(max = 500, message = "商家备注不能超过 500 个字符") String merchantRemark) {
    }

    public record CategorySave(
            @NotBlank(message = "类别名称不能为空")
            @Size(max = 50, message = "类别名称不能超过 50 个字符") String name,
            Long parentId,
            Integer sortOrder) {
    }

    public record PasswordChange(
            @NotBlank(message = "原密码不能为空") String oldPassword,
            @NotBlank(message = "新密码不能为空")
            @Size(min = 6, max = 32, message = "新密码长度需为 6-32 个字符") String newPassword) {
    }

    public record CartToFavorite(
            @NotEmpty(message = "请选择要收藏的商品") List<Long> productIds) {
    }
}
