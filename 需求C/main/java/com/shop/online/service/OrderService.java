package com.shop.online.service;

import com.shop.online.common.AuthUser;
import com.shop.online.dto.Requests;
import com.shop.online.dto.Views;
import com.shop.online.exception.BusinessException;
import com.shop.online.repository.AddressRepository;
import com.shop.online.repository.CartRepository;
import com.shop.online.repository.CustomerRepository;
import com.shop.online.repository.OrderRepository;
import com.shop.online.repository.PaymentRepository;
import com.shop.online.repository.ProductRepository;
import com.shop.online.repository.ShipmentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

@Service
public class OrderService {

    public static final String STATUS_PLACED = "PLACED";
    public static final String STATUS_CONFIRMED = "CONFIRMED";
    public static final String STATUS_PREPARED = "PREPARED";
    public static final String STATUS_SHIPPED = "SHIPPED";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_CANCELLED = "CANCELLED";

    public static final String ACTION_PAY = "PAY";

    /**
     * 状态机：只能按顺序推进。
     */
    private static final Map<String, String> NEXT_STATUS = Map.of(
            STATUS_PLACED, STATUS_CONFIRMED,
            STATUS_CONFIRMED, STATUS_PREPARED,
            STATUS_PREPARED, STATUS_SHIPPED,
            STATUS_SHIPPED, STATUS_COMPLETED);

    /**
     * 客户可在「开始发货」前取消。
     */
    private static final Set<String> CUSTOMER_CANCELLABLE =
            Set.of(STATUS_PLACED, STATUS_CONFIRMED, STATUS_PREPARED);

    /**
     * 商家可在「交易完成」前取消。
     */
    private static final Set<String> SELLER_CANCELLABLE =
            Set.of(STATUS_PLACED, STATUS_CONFIRMED, STATUS_PREPARED, STATUS_SHIPPED);

    private static final DateTimeFormatter ORDER_NO_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final OrderRepository orderRepository;
    private final ProductRepository productRepository;
    private final CartRepository cartRepository;
    private final CustomerRepository customerRepository;
    private final AddressRepository addressRepository;
    private final PaymentRepository paymentRepository;
    private final ShipmentRepository shipmentRepository;
    private final ShipmentService shipmentService;

    public OrderService(OrderRepository orderRepository,
                        ProductRepository productRepository,
                        CartRepository cartRepository,
                        CustomerRepository customerRepository,
                        AddressRepository addressRepository,
                        PaymentRepository paymentRepository,
                        ShipmentRepository shipmentRepository,
                        ShipmentService shipmentService) {
        this.orderRepository = orderRepository;
        this.productRepository = productRepository;
        this.cartRepository = cartRepository;
        this.customerRepository = customerRepository;
        this.addressRepository = addressRepository;
        this.paymentRepository = paymentRepository;
        this.shipmentRepository = shipmentRepository;
        this.shipmentService = shipmentService;
    }

    /**
     * 从购物车勾选商品下单：校验库存与售价、扣减库存、生成订单、清理购物车。
     * 传 deliveryAddressId 时创建 C 配送订单（待支付 + 地址快照），否则保持 B 线下交易订单。
     */
    @Transactional
    public Views.OrderView create(long customerId, Requests.Checkout request) {
        List<Long> productIds = request.productIds() == null ? List.of()
                : request.productIds().stream().filter(Objects::nonNull).distinct().sorted().toList();
        if (productIds.isEmpty()) {
            throw BusinessException.badRequest("请选择要下单的商品");
        }
        if (productIds.size() > 50) {
            throw BusinessException.badRequest("单次最多下单 50 种商品");
        }

        cartRepository.lockCustomer(customerId);
        CustomerRepository.CustomerRow customer = customerRepository.findById(customerId)
                .orElseThrow(() -> BusinessException.notFound("客户不存在"));

        List<CartRepository.CartRow> cartRows = cartRepository.listByIds(customerId, productIds);
        if (cartRows.size() != productIds.size()) {
            throw BusinessException.badRequest("购物车已变动，请刷新后重新选择商品");
        }
        Map<Long, Integer> quantities = new HashMap<>();
        for (CartRepository.CartRow row : cartRows) {
            quantities.put(row.productId(), row.quantity());
        }

        List<ProductRepository.ProductLockRow> products = productRepository.lockByIds(productIds);
        if (products.size() != productIds.size()) {
            throw BusinessException.badRequest("购物车中的商品已不存在");
        }

        BigDecimal total = BigDecimal.ZERO;
        for (ProductRepository.ProductLockRow product : products) {
            int quantity = quantities.get(product.id());
            if (!ProductService.STATUS_ON_SALE.equals(product.status())) {
                throw BusinessException.badRequest(product.name() + " 已下架");
            }
            if (product.stock() < quantity) {
                throw BusinessException.badRequest(product.name() + " 库存不足");
            }
            total = total.add(product.price().multiply(BigDecimal.valueOf(quantity)));
        }
        total = total.setScale(2, RoundingMode.HALF_UP);

        for (ProductRepository.ProductLockRow product : products) {
            int quantity = quantities.get(product.id());
            int stock = product.stock() - quantity;
            String status = stock == 0 ? ProductService.STATUS_OFF_SHELF : product.status();
            String reason = stock == 0 ? ProductService.REASON_SOLD_OUT : product.offShelfReason();
            productRepository.updateStockAndSales(
                    product.id(), stock, product.sales() + quantity, status, reason);
        }

        String tradePlace = null;
        String paymentStatus = null;
        Long addressId = null;
        String receiverName = null;
        String receiverPhone = null;
        String deliveryAddress = null;

        if (request.deliveryAddressId() != null) {
            AddressRepository.AddressRow address =
                    addressRepository.findById(request.deliveryAddressId())
                            .filter(item -> item.customerId() == customerId)
                            .orElseThrow(() -> BusinessException.notFound("收货地址不存在"));
            paymentStatus = PaymentService.PAYMENT_PENDING;
            addressId = address.id();
            receiverName = address.receiverName();
            receiverPhone = address.receiverPhone();
            deliveryAddress = joinAddress(address.region(), address.detailAddress());
        } else {
            tradePlace = request.tradePlace() == null || request.tradePlace().isBlank()
                    ? customer.defaultTradePlace()
                    : request.tradePlace().trim();
        }

        long orderId = orderRepository.insertOrder(
                generateOrderNo(), customerId, STATUS_PLACED, paymentStatus, total,
                tradePlace, addressId, receiverName, receiverPhone, deliveryAddress);
        for (ProductRepository.ProductLockRow product : products) {
            int quantity = quantities.get(product.id());
            orderRepository.insertItem(orderId, product.id(), product.name(),
                    product.price(), quantity, product.imageUrl());
        }
        cartRepository.deleteMany(customerId, productIds);
        orderRepository.logStatus(orderId, null, STATUS_PLACED, AuthUser.ROLE_CUSTOMER, customerId, "客户下单");

        return get(orderId, AuthUser.ROLE_CUSTOMER, customerId);
    }

    public List<Views.OrderView> listByCustomer(long customerId) {
        return assemble(orderRepository.findByCustomer(customerId), AuthUser.ROLE_CUSTOMER);
    }

    public List<Views.OrderView> listAll() {
        return assemble(orderRepository.findAll(), AuthUser.ROLE_SELLER);
    }

    public List<Views.OrderView> listByCustomerForSeller(long customerId) {
        customerRepository.findById(customerId)
                .orElseThrow(() -> BusinessException.notFound("客户不存在"));
        return assemble(orderRepository.findByCustomer(customerId), AuthUser.ROLE_SELLER);
    }

    public Views.OrderView get(long orderId, String role, Long customerId) {
        OrderRepository.OrderRow row = orderRepository.findById(orderId)
                .orElseThrow(() -> BusinessException.notFound("订单不存在"));
        if (AuthUser.ROLE_CUSTOMER.equals(role) && customerId != null
                && row.customerId() != customerId) {
            throw BusinessException.notFound("订单不存在");
        }
        List<OrderRepository.OrderItemRow> items = orderRepository.findItems(List.of(orderId));
        ShipmentRepository.ShipmentRow shipment = shipmentRepository.findByOrderId(orderId).orElse(null);
        PaymentRepository.RefundRow refund = paymentRepository.findCancelRefunds(List.of(orderId))
                .get(orderId);
        return toView(row, items, role, shipment, refund);
    }

    /**
     * 商家登记模拟签收，保持订单为 SHIPPED。重复登记只产生一个签收节点。
     */
    @Transactional
    public Views.OrderView sign(long orderId) {
        var order = orderRepository.lockById(orderId)
                .orElseThrow(() -> BusinessException.notFound("订单不存在"));
        if (!STATUS_SHIPPED.equals(order.status()) || order.paymentStatus() == null) {
            throw BusinessException.conflict("仅已发货的配送订单可以模拟签收");
        }
        if (!shipmentRepository.findByOrderId(orderId).orElseThrow().signed()) {
            shipmentService.sign(orderId);
        }
        return get(orderId, AuthUser.ROLE_SELLER, null);
    }

    @Transactional
    public Views.OrderView changeStatus(long orderId, String targetStatus,
                                        String carrierCode, String trackingNo) {
        OrderRepository.OrderLockRow lock = orderRepository.lockById(orderId)
                .orElseThrow(() -> BusinessException.notFound("订单不存在"));
        String expected = NEXT_STATUS.get(lock.status());
        if (expected == null) {
            throw BusinessException.conflict("当前订单状态不可继续推进");
        }
        if (!expected.equals(targetStatus)) {
            throw BusinessException.conflict("订单状态已变动，请刷新后重试");
        }
        boolean deliveryOrder = lock.paymentStatus() != null;
        if (STATUS_CONFIRMED.equals(targetStatus) && deliveryOrder
                && !PaymentService.PAYMENT_PAID.equals(lock.paymentStatus())) {
            throw BusinessException.conflict("订单尚未支付，商家不能确认");
        }
        if (STATUS_SHIPPED.equals(targetStatus) && deliveryOrder) {
            shipmentService.ship(orderId, carrierCode, trackingNo);
        }

        if (deliveryOrder && STATUS_COMPLETED.equals(targetStatus)
                && !shipmentRepository.findByOrderId(orderId).orElseThrow().signed()) {
            throw BusinessException.conflict("请先登记模拟签收，再完成交易");
        }
        orderRepository.updateStatus(orderId, targetStatus);
        if (STATUS_SHIPPED.equals(targetStatus) && deliveryOrder) {
            orderRepository.markShipped(orderId, LocalDateTime.now());
        }
        orderRepository.logStatus(orderId, lock.status(), targetStatus,
                AuthUser.ROLE_SELLER, null, "商家推进订单状态");
        return get(orderId, AuthUser.ROLE_SELLER, null);
    }

    /**
     * 取消订单并回补库存。
     * 客户：开始发货前可取消；商家：交易完成前可取消。
     * 已支付的 C 订单取消时，写入一笔幂等的整单模拟退款，原支付记录保留。
     */
    @Transactional
    public Views.OrderView cancel(long orderId, String role, Long customerId) {
        OrderRepository.OrderLockRow lock = orderRepository.lockById(orderId)
                .orElseThrow(() -> BusinessException.notFound("订单不存在"));

        boolean seller = AuthUser.ROLE_SELLER.equals(role);
        if (seller) {
            if (!SELLER_CANCELLABLE.contains(lock.status())) {
                throw BusinessException.conflict("订单已交易完成或已取消，无法取消");
            }
        } else {
            if (customerId == null || lock.customerId() != customerId) {
                throw BusinessException.notFound("订单不存在");
            }
            if (!CUSTOMER_CANCELLABLE.contains(lock.status())) {
                throw BusinessException.conflict("订单已开始发货，无法取消");
            }
        }

        List<OrderRepository.OrderItemRow> items = orderRepository.findItems(List.of(orderId));
        List<Long> productIds = items.stream()
                .map(OrderRepository.OrderItemRow::productId)
                .distinct()
                .sorted()
                .toList();
        Map<Long, ProductRepository.ProductLockRow> locked = productRepository.lockByIds(productIds)
                .stream()
                .collect(Collectors.toMap(ProductRepository.ProductLockRow::id, product -> product));

        for (OrderRepository.OrderItemRow item : items) {
            ProductRepository.ProductLockRow product = locked.get(item.productId());
            if (product == null) {
                continue;
            }
            int stock = product.stock() + item.quantity();
            int sales = Math.max(0, product.sales() - item.quantity());
            String status = product.status();
            String reason = product.offShelfReason();
            if (ProductService.STATUS_OFF_SHELF.equals(status)
                    && ProductService.REASON_SOLD_OUT.equals(reason)) {
                // 因库存为 0 自动下架的商品，取消订单后恢复上架
                status = ProductService.STATUS_ON_SALE;
                reason = null;
            }
            productRepository.updateStockAndSales(product.id(), stock, sales, status, reason);
        }

        if (PaymentService.PAYMENT_PAID.equals(lock.paymentStatus())) {
            paymentRepository.insertRefund(lock.id(), null, "ORDER_CANCEL",
                    "ORDER_CANCEL:" + lock.id(), lock.totalAmount(), "订单取消，整单模拟退款");
        }

        String cancelledBy = seller ? AuthUser.ROLE_SELLER : AuthUser.ROLE_CUSTOMER;
        orderRepository.cancel(orderId, cancelledBy, seller ? "商家取消订单" : "客户取消订单");
        orderRepository.logStatus(orderId, lock.status(), STATUS_CANCELLED,
                cancelledBy, customerId, seller ? "商家取消订单" : "客户取消订单");
        return get(orderId, role, customerId);
    }

    private List<Views.OrderView> assemble(List<OrderRepository.OrderRow> rows, String role) {
        if (rows.isEmpty()) {
            return List.of();
        }
        List<Long> orderIds = rows.stream().map(OrderRepository.OrderRow::id).toList();
        List<OrderRepository.OrderItemRow> items = orderRepository.findItems(orderIds);
        Map<Long, List<OrderRepository.OrderItemRow>> grouped = new LinkedHashMap<>();
        for (OrderRepository.OrderItemRow item : items) {
            grouped.computeIfAbsent(item.orderId(), key -> new ArrayList<>()).add(item);
        }
        Map<Long, ShipmentRepository.ShipmentRow> shipments = shipmentRepository.findByOrderIds(orderIds);
        Map<Long, PaymentRepository.RefundRow> refunds = paymentRepository.findCancelRefunds(orderIds);

        List<Views.OrderView> views = new ArrayList<>(rows.size());
        for (OrderRepository.OrderRow row : rows) {
            views.add(toView(row, grouped.getOrDefault(row.id(), List.of()), role,
                    shipments.get(row.id()), refunds.get(row.id())));
        }
        return views;
    }

    private Views.OrderView toView(OrderRepository.OrderRow row,
                                   List<OrderRepository.OrderItemRow> items,
                                   String role,
                                   ShipmentRepository.ShipmentRow shipment,
                                   PaymentRepository.RefundRow refund) {
        List<Views.OrderItemView> itemViews = items.stream()
                .map(item -> new Views.OrderItemView(
                        item.productId(),
                        item.productName(),
                        item.price(),
                        item.quantity(),
                        item.imageUrl(),
                        item.refundedAmount() == null ? BigDecimal.ZERO : item.refundedAmount()))
                .toList();

        Views.DeliveryAddressSnapshot deliveryAddress = row.addressId() == null
                ? null
                : new Views.DeliveryAddressSnapshot(
                row.addressId(), row.receiverName(), row.receiverPhone(), row.deliveryAddress());

        Views.ShipmentView shipmentView = shipment == null
                ? null
                : new Views.ShipmentView(
                shipment.carrierCode(), shipment.carrierName(), shipment.trackingNo(),
                shipment.shippedAt(), shipment.updatedAt(), shipment.signed());

        Views.RefundSummaryView refundView = refund == null
                ? null
                : new Views.RefundSummaryView(
                refund.refundType(), refund.amount(), refund.status(),
                refund.createdAt(), refund.remark());

        return new Views.OrderView(
                row.id(),
                row.orderNo(),
                row.customerId(),
                row.buyerName(),
                row.buyerPhone(),
                row.tradePlace(),
                row.status(),
                row.paymentStatus(),
                row.paymentChannel(),
                row.totalAmount(),
                deliveryAddress,
                shipmentView,
                refundView,
                row.paidAt(),
                row.createdAt(),
                itemViews,
                allowedActions(row.status(), row.paymentStatus(), role, shipment),
                row.cancelledBy());
    }

    /**
     * 根据当前身份、订单状态与支付状态，返回前端可直接渲染的可执行动作。
     */
    private List<String> allowedActions(String status, String paymentStatus, String role, ShipmentRepository.ShipmentRow shipment) {
        List<String> actions = new ArrayList<>();
        if (AuthUser.ROLE_CUSTOMER.equals(role) && PaymentService.PAYMENT_PAID.equals(paymentStatus)) {
            if (STATUS_SHIPPED.equals(status) || STATUS_COMPLETED.equals(status)) actions.add("TRACK");
            if (STATUS_COMPLETED.equals(status)) actions.add("AFTER_SALE");
        }
        if (STATUS_CANCELLED.equals(status) || STATUS_COMPLETED.equals(status)) {
            return actions;
        }
        if (AuthUser.ROLE_SELLER.equals(role)) {
            String next = NEXT_STATUS.get(status);
            boolean blocked = STATUS_CONFIRMED.equals(next)
                    && paymentStatus != null
                    && !PaymentService.PAYMENT_PAID.equals(paymentStatus);
            if (STATUS_COMPLETED.equals(next) && shipment != null && !shipment.signed()) {
                actions.add("SIGN");
            } else if (next != null && !blocked) {
                actions.add(next);
            }
            if (SELLER_CANCELLABLE.contains(status)) {
                actions.add(STATUS_CANCELLED);
            }
        } else {
            if (PaymentService.PAYMENT_PENDING.equals(paymentStatus)) {
                actions.add(ACTION_PAY);
            }
            if (CUSTOMER_CANCELLABLE.contains(status)) {
                actions.add(STATUS_CANCELLED);
            }
        }
        return actions;
    }

    private String joinAddress(String region, String detailAddress) {
        if (region == null || region.isBlank()) {
            return detailAddress;
        }
        return region + " " + detailAddress;
    }

    private String generateOrderNo() {
        return LocalDateTime.now().format(ORDER_NO_FORMAT)
                + String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
    }
}
