package com.shop.online.service;

import com.shop.online.common.AuthUser;
import com.shop.online.dto.Requests;
import com.shop.online.dto.Views;
import com.shop.online.exception.BusinessException;
import com.shop.online.repository.AfterSaleRepository;
import com.shop.online.repository.OrderRepository;
import com.shop.online.repository.PaymentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 商品级售后：买家提交问题单，商家线下协商后登记处理结果。
 */
@Service
public class AfterSaleService {

    public static final String STATUS_SUBMITTED = "SUBMITTED";
    public static final String STATUS_NEGOTIATING = "NEGOTIATING";
    public static final String STATUS_CLOSED = "CLOSED";

    private static final Set<String> RESULT_TYPES = Set.of(
            "RETURN", "REFUND", "RETURN_AND_REFUND", "CLOSE_ONLY");
    private static final Set<String> REFUND_RESULTS = Set.of("REFUND", "RETURN_AND_REFUND");
    private static final Set<String> ALLOWED_IMAGE_TYPES = Set.of(
            "image/jpeg", "image/png", "image/webp");
    private static final int MAX_IMAGES = 5;
    private static final long MAX_IMAGE_SIZE = 5L * 1024 * 1024;
    private static final DateTimeFormatter NO_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final AfterSaleRepository afterSaleRepository;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;

    public AfterSaleService(AfterSaleRepository afterSaleRepository,
                            OrderRepository orderRepository,
                            PaymentRepository paymentRepository) {
        this.afterSaleRepository = afterSaleRepository;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
    }

    @Transactional
    public Views.AfterSaleView create(long customerId, long orderId, long productId,
                                      String title, String description, List<MultipartFile> images) {
        String safeTitle = requireText(title, 100, "售后标题不能为空", "售后标题不能超过 100 个字符");
        String safeDescription = requireText(description, 1000, "问题描述不能为空", "问题描述不能超过 1000 个字符");
        List<MultipartFile> validImages = validateImages(images);

        OrderRepository.OrderLockRow order = orderRepository.lockById(orderId)
                .orElseThrow(() -> BusinessException.notFound("订单不存在"));
        if (order.customerId() != customerId) {
            throw BusinessException.notFound("订单不存在");
        }
        if (order.paymentStatus() == null) {
            throw BusinessException.conflict("仅线上配送订单支持商品售后");
        }
        if (!OrderService.STATUS_COMPLETED.equals(order.status())) {
            throw BusinessException.conflict("仅已完成的订单可以申请售后");
        }
        OrderRepository.OrderItemRow item = orderRepository.findItem(orderId, productId)
                .orElseThrow(() -> BusinessException.notFound("订单中不存在该商品"));
        if (afterSaleRepository.hasOpen(orderId, productId)) {
            throw BusinessException.conflict("该商品已有进行中的售后申请，请勿重复提交");
        }

        long id = afterSaleRepository.insert(generateNo(), orderId, item.productId(),
                customerId, safeTitle, safeDescription, STATUS_SUBMITTED);
        for (MultipartFile file : validImages) {
            try {
                afterSaleRepository.insertImage(id, safeFileName(file.getOriginalFilename()),
                        file.getContentType(), file.getSize(), file.getBytes());
            } catch (IOException e) {
                throw BusinessException.badRequest("读取上传图片失败，请重新上传");
            }
        }
        return get(id, AuthUser.ROLE_CUSTOMER, customerId);
    }

    public List<Views.AfterSaleView> list(long customerId, String status) {
        return afterSaleRepository.findByCustomer(customerId, normalizeStatusFilter(status)).stream()
                .map(row -> toView(row, AuthUser.ROLE_CUSTOMER))
                .toList();
    }

    public List<Views.AfterSaleView> listAll(String status) {
        return afterSaleRepository.findAll(normalizeStatusFilter(status)).stream()
                .map(row -> toView(row, AuthUser.ROLE_SELLER))
                .toList();
    }

    public Views.AfterSaleView get(long id, String role, Long ownerId) {
        AfterSaleRepository.AfterSaleRow row = afterSaleRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("售后单不存在"));
        if (AuthUser.ROLE_CUSTOMER.equals(role) && (ownerId == null || row.customerId() != ownerId)) {
            throw BusinessException.notFound("售后单不存在");
        }
        return toView(row, role);
    }

    /**
     * 商家登记协商状态与结案结果。涉及退款时校验该明细累计退款上限。
     */
    @Transactional
    public Views.AfterSaleView updateStatus(long id, Requests.AfterSaleStatusUpdate request) {
        AfterSaleRepository.AfterSaleRow row = afterSaleRepository.lockById(id)
                .orElseThrow(() -> BusinessException.notFound("售后单不存在"));
        String target = normalizeTargetStatus(request.status());

        if (STATUS_NEGOTIATING.equals(target)) {
            if (STATUS_CLOSED.equals(row.status())) {
                throw BusinessException.conflict("售后单已结案，无法再标记协商中");
            }
            afterSaleRepository.updateStatus(id, STATUS_NEGOTIATING, row.resultType(),
                    row.refundAmount(), firstNonNull(request.merchantRemark(), row.merchantRemark()), null);
            return get(id, AuthUser.ROLE_SELLER, null);
        }

        if (STATUS_CLOSED.equals(row.status())) {
            throw BusinessException.conflict("售后单已结案");
        }
        if (!STATUS_NEGOTIATING.equals(row.status())) throw BusinessException.conflict("请先登记协商");
        String resultType = normalizeResultType(request.resultType());
        if ("CLOSE_ONLY".equals(resultType) && (request.merchantRemark() == null || request.merchantRemark().isBlank())) {
            throw BusinessException.badRequest("无退换退款结案必须注明原因");
        }
        BigDecimal refundAmount = normalizeRefundAmount(resultType, request.refundAmount());

        if (refundAmount.signum() > 0) {
            OrderRepository.OrderItemRow item = orderRepository.lockItem(row.orderId(), row.productId())
                    .orElseThrow(() -> BusinessException.notFound("订单明细不存在"));
            BigDecimal paid = item.price().multiply(BigDecimal.valueOf(item.quantity()))
                    .setScale(2, RoundingMode.HALF_UP);
            BigDecimal already = afterSaleRepository.sumClosedRefund(row.orderId(), row.productId());
            BigDecimal remaining = paid.subtract(already);
            if (refundAmount.compareTo(remaining) > 0) {
                throw BusinessException.conflict("退款金额超过该商品明细的剩余实付金额（可退 "
                        + remaining.setScale(2, RoundingMode.HALF_UP) + " 元）");
            }
            paymentRepository.insertRefund(row.orderId(), id, "AFTER_SALE",
                    "AFTER_SALE:" + id, refundAmount, "商品售后模拟退款");
            orderRepository.addRefundedAmount(row.orderId(), row.productId(), refundAmount);
        }

        LocalDateTime closedAt = LocalDateTime.now();
        afterSaleRepository.updateStatus(id, STATUS_CLOSED, resultType, refundAmount,
                request.merchantRemark(), closedAt);
        return get(id, AuthUser.ROLE_SELLER, null);
    }

    /**
     * 售后图片以二进制存放，仅买家本人或商家可读取。
     */
    public AfterSaleRepository.ImageContent image(long id, long imageId, String role, Long ownerId) {
        AfterSaleRepository.AfterSaleRow row = afterSaleRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("售后单不存在"));
        if (AuthUser.ROLE_CUSTOMER.equals(role) && (ownerId == null || row.customerId() != ownerId)) {
            throw BusinessException.notFound("售后单不存在");
        }
        AfterSaleRepository.ImageRow meta = afterSaleRepository.findImageMeta(imageId)
                .filter(item -> item.afterSaleId() == id)
                .orElseThrow(() -> BusinessException.notFound("图片不存在"));
        return afterSaleRepository.findImage(meta.id())
                .orElseThrow(() -> BusinessException.notFound("图片不存在"));
    }

    private Views.AfterSaleView toView(AfterSaleRepository.AfterSaleRow row, String role) {
        List<Views.AfterSaleImageView> images = new ArrayList<>();
        String prefix = AuthUser.ROLE_SELLER.equals(role) ? "/api/admin" : "/api/customers/me";
        for (AfterSaleRepository.ImageRow image : afterSaleRepository.findImages(row.id())) {
            images.add(new Views.AfterSaleImageView(
                    image.id(),
                    image.fileName(),
                    image.contentType(),
                    image.fileSize(),
                    prefix + "/after-sales/" + row.id() + "/images/" + image.id()));
        }
        BigDecimal paid = row.itemPrice().multiply(BigDecimal.valueOf(row.itemQuantity()))
                .setScale(2, RoundingMode.HALF_UP);
        return new Views.AfterSaleView(
                row.id(),
                row.afterSaleNo(),
                row.orderId(),
                row.orderNo(),
                row.productId(),
                row.productName(),
                row.title(),
                row.description(),
                row.status(),
                row.resultType(),
                row.refundAmount(),
                paid,
                row.itemRefundedAmount(),
                row.merchantRemark(),
                images,
                row.createdAt(),
                row.updatedAt(),
                row.closedAt());
    }

    private List<MultipartFile> validateImages(List<MultipartFile> images) {
        if (images == null || images.isEmpty()) {
            return List.of();
        }
        List<MultipartFile> result = new ArrayList<>();
        for (MultipartFile file : images) {
            if (file == null || file.isEmpty()) {
                continue;
            }
            if (result.size() >= MAX_IMAGES) {
                throw BusinessException.badRequest("最多上传 " + MAX_IMAGES + " 张问题图片");
            }
            if (file.getSize() > MAX_IMAGE_SIZE) {
                throw BusinessException.badRequest("单张图片不能超过 5MB");
            }
            String contentType = file.getContentType() == null
                    ? "" : file.getContentType().toLowerCase(Locale.ROOT);
            if (!ALLOWED_IMAGE_TYPES.contains(contentType)) {
                throw BusinessException.badRequest("图片格式仅支持 jpg、png、webp");
            }
            result.add(file);
        }
        return result;
    }

    private String requireText(String value, int max, String blankMessage, String tooLongMessage) {
        if (value == null || value.isBlank()) {
            throw BusinessException.badRequest(blankMessage);
        }
        String trimmed = value.trim();
        if (trimmed.length() > max) {
            throw BusinessException.badRequest(tooLongMessage);
        }
        return trimmed;
    }

    private String normalizeStatusFilter(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String value = status.trim().toUpperCase(Locale.ROOT);
        if (!Set.of(STATUS_SUBMITTED, STATUS_NEGOTIATING, STATUS_CLOSED).contains(value)) {
            throw BusinessException.badRequest("状态仅支持 SUBMITTED、NEGOTIATING、CLOSED");
        }
        return value;
    }

    private String normalizeTargetStatus(String status) {
        String value = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        if (!STATUS_NEGOTIATING.equals(value) && !STATUS_CLOSED.equals(value)) {
            throw BusinessException.badRequest("售后状态仅支持 NEGOTIATING（协商中）或 CLOSED（已结案）");
        }
        return value;
    }

    private String normalizeResultType(String resultType) {
        String value = resultType == null ? "" : resultType.trim().toUpperCase(Locale.ROOT);
        if (!RESULT_TYPES.contains(value)) {
            throw BusinessException.badRequest(
                    "处理结果仅支持 RETURN、REFUND、RETURN_AND_REFUND、CLOSE_ONLY");
        }
        return value;
    }

    private BigDecimal normalizeRefundAmount(String resultType, BigDecimal refundAmount) {
        if (REFUND_RESULTS.contains(resultType)) {
            if (refundAmount == null || refundAmount.signum() <= 0) {
                throw BusinessException.badRequest("退款类处理结果必须填写大于 0 的退款金额");
            }
            return refundAmount.setScale(2, RoundingMode.HALF_UP);
        }
        if (refundAmount != null && refundAmount.signum() > 0) {
            throw BusinessException.badRequest("该处理结果不涉及退款，退款金额应为空");
        }
        return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    }

    private String firstNonNull(String first, String second) {
        return first == null || first.isBlank() ? second : first;
    }

    private String safeFileName(String name) {
        if (name == null || name.isBlank()) {
            return "image";
        }
        String cleaned = name.replaceAll("[\\\\/\\r\\n]", "_").trim();
        return cleaned.length() > 200 ? cleaned.substring(cleaned.length() - 200) : cleaned;
    }

    private String generateNo() {
        return "AS" + LocalDateTime.now().format(NO_FORMAT)
                + String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
    }
}
