package com.shop.online.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 订单与订单明细数据访问。C 迭代起订单表为 customer_order / customer_order_item。
 */
@Repository
public class OrderRepository {

    private static final String BASE_SELECT =
            "SELECT o.id, o.order_no, o.customer_id, o.buyer_name, o.buyer_phone, " +
                    "o.status, o.payment_status, payment.channel AS payment_channel, o.total_amount, o.trade_location AS trade_place, o.address_id, " +
                    "o.receiver_name, o.receiver_phone, o.delivery_address, o.paid_at, o.shipped_at, " +
                    "o.cancel_actor AS cancelled_by, o.created_at " +
                    "FROM customer_order o LEFT JOIN payment_record payment ON payment.order_id = o.id ";

    private final JdbcTemplate jdbc;

    public OrderRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record OrderRow(long id,
                           String orderNo,
                           long customerId,
                           String buyerName,
                           String buyerPhone,
                           String status,
                           String paymentStatus,
                           String paymentChannel,
                           BigDecimal totalAmount,
                           String tradePlace,
                           Long addressId,
                           String receiverName,
                           String receiverPhone,
                           String deliveryAddress,
                           LocalDateTime paidAt,
                           LocalDateTime shippedAt,
                           String cancelledBy,
                           LocalDateTime createdAt) {
    }

    public record OrderItemRow(long orderId,
                               long productId,
                               String productName,
                               BigDecimal price,
                               int quantity,
                               String imageUrl,
                               BigDecimal refundedAmount) {
    }

    public record OrderLockRow(long id,
                               String orderNo,
                               long customerId,
                               String status,
                               String paymentStatus,
                               BigDecimal totalAmount) {
    }

    private static final RowMapper<OrderRow> ROW_MAPPER = (rs, i) -> {
        long addressId = rs.getLong("address_id");
        Long address = rs.wasNull() ? null : addressId;
        return new OrderRow(
                rs.getLong("id"),
                rs.getString("order_no"),
                rs.getLong("customer_id"),
                rs.getString("buyer_name"),
                rs.getString("buyer_phone"),
                rs.getString("status"),
                rs.getString("payment_status"),
                rs.getString("payment_channel"),
                rs.getBigDecimal("total_amount"),
                rs.getString("trade_place"),
                address,
                rs.getString("receiver_name"),
                rs.getString("receiver_phone"),
                rs.getString("delivery_address"),
                toLocal(rs.getTimestamp("paid_at")),
                toLocal(rs.getTimestamp("shipped_at")),
                rs.getString("cancelled_by"),
                rs.getTimestamp("created_at").toLocalDateTime());
    };

    private static LocalDateTime toLocal(java.sql.Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    public Optional<OrderRow> findById(long id) {
        List<OrderRow> list = jdbc.query(BASE_SELECT + "WHERE o.id = ?", ROW_MAPPER, id);
        return list.stream().findFirst();
    }

    public List<OrderRow> findByCustomer(long customerId) {
        return jdbc.query(BASE_SELECT + "WHERE o.customer_id = ? ORDER BY o.id DESC",
                ROW_MAPPER, customerId);
    }

    public List<OrderRow> findAll() {
        return jdbc.query(BASE_SELECT + "ORDER BY o.id DESC", ROW_MAPPER);
    }

    public List<OrderItemRow> findItems(List<Long> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return Collections.emptyList();
        }
        String sql = "SELECT order_id, product_id, product_name, unit_price AS price, quantity, image_url, refunded_amount " +
                "FROM customer_order_item WHERE order_id IN (" + placeholders(orderIds.size()) + ") ORDER BY product_id";
        return jdbc.query(sql, (rs, i) -> new OrderItemRow(
                rs.getLong("order_id"),
                rs.getLong("product_id"),
                rs.getString("product_name"),
                rs.getBigDecimal("price"),
                rs.getInt("quantity"),
                rs.getString("image_url"),
                rs.getBigDecimal("refunded_amount")), orderIds.toArray());
    }

    public Optional<OrderItemRow> findItem(long orderId, long productId) {
        List<OrderItemRow> list = jdbc.query(
                "SELECT order_id, product_id, product_name, unit_price AS price, quantity, image_url, refunded_amount " +
                        "FROM customer_order_item WHERE order_id = ? AND product_id = ?",
                (rs, i) -> new OrderItemRow(
                        rs.getLong("order_id"),
                        rs.getLong("product_id"),
                        rs.getString("product_name"),
                        rs.getBigDecimal("price"),
                        rs.getInt("quantity"),
                        rs.getString("image_url"),
                        rs.getBigDecimal("refunded_amount")), orderId, productId);
        return list.stream().findFirst();
    }

    /**
     * 锁定明细行，用于售后退款累计上限校验。
     */
    public Optional<OrderItemRow> lockItem(long orderId, long productId) {
        List<OrderItemRow> list = jdbc.query(
                "SELECT order_id, product_id, product_name, unit_price AS price, quantity, image_url, refunded_amount " +
                        "FROM customer_order_item WHERE order_id = ? AND product_id = ? FOR UPDATE",
                (rs, i) -> new OrderItemRow(
                        rs.getLong("order_id"),
                        rs.getLong("product_id"),
                        rs.getString("product_name"),
                        rs.getBigDecimal("price"),
                        rs.getInt("quantity"),
                        rs.getString("image_url"),
                        rs.getBigDecimal("refunded_amount")), orderId, productId);
        return list.stream().findFirst();
    }

    public void addRefundedAmount(long orderId, long productId, BigDecimal amount) {
        jdbc.update("UPDATE customer_order_item SET refunded_amount = refunded_amount + ? " +
                "WHERE order_id = ? AND product_id = ?", amount, orderId, productId);
    }

    public long insertOrder(String orderNo, long customerId, String status, String paymentStatus,
                            BigDecimal totalAmount, String tradePlace, Long addressId,
                            String receiverName, String receiverPhone, String deliveryAddress) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO customer_order (order_no, customer_id, status, payment_status, total_amount, " +
                            "trade_location, address_id, receiver_name, receiver_phone, delivery_address, buyer_name, buyer_phone) " +
                            "SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, username, phone FROM customer WHERE id = ?",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, orderNo);
            ps.setLong(2, customerId);
            ps.setString(3, status);
            ps.setString(4, paymentStatus);
            ps.setBigDecimal(5, totalAmount);
            ps.setString(6, tradePlace);
            if (addressId == null) {
                ps.setNull(7, Types.BIGINT);
            } else {
                ps.setLong(7, addressId);
            }
            ps.setString(8, receiverName);
            ps.setString(9, receiverPhone);
            ps.setString(10, deliveryAddress);
            ps.setLong(11, customerId);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void insertItem(long orderId, long productId, String productName,
                           BigDecimal price, int quantity, String imageUrl) {
        jdbc.update("INSERT INTO customer_order_item (order_id, product_id, product_name, unit_price, quantity, image_url) " +
                        "VALUES (?, ?, ?, ?, ?, ?)",
                orderId, productId, productName, price, quantity, imageUrl);
    }

    public Optional<OrderLockRow> lockById(long id) {
        List<OrderLockRow> list = jdbc.query(
                "SELECT id, order_no, customer_id, status, payment_status, total_amount FROM customer_order " +
                        "WHERE id = ? FOR UPDATE",
                (rs, i) -> new OrderLockRow(
                        rs.getLong("id"),
                        rs.getString("order_no"),
                        rs.getLong("customer_id"),
                        rs.getString("status"),
                        rs.getString("payment_status"),
                        rs.getBigDecimal("total_amount")), id);
        return list.stream().findFirst();
    }

    public void updateStatus(long id, String status) {
        jdbc.update("UPDATE customer_order SET status = ? WHERE id = ?", status, id);
    }

    public void markPaid(long id, LocalDateTime paidAt) {
        jdbc.update("UPDATE customer_order SET payment_status = 'PAID', paid_at = ? WHERE id = ?",
                paidAt, id);
    }

    public void markShipped(long id, LocalDateTime shippedAt) {
        jdbc.update("UPDATE customer_order SET shipped_at = ? WHERE id = ?", shippedAt, id);
    }

    public void cancel(long id, String cancelledBy, String reason) {
        jdbc.update("UPDATE customer_order SET status = 'CANCELLED', cancelled_at = NOW(6), cancel_actor = ?, cancel_reason = ? " +
                "WHERE id = ?", cancelledBy, reason, id);
    }

    /**
     * 订单状态流转日志，operatorRole 取值 CUSTOMER / SELLER / SYSTEM。
     */
    public void logStatus(long orderId, String fromStatus, String toStatus,
                          String operatorRole, Long operatorId, String remark) {
        jdbc.update("INSERT INTO order_status_log (order_id, from_status, to_status, actor, " +
                        "operator_id, remark) VALUES (?, ?, ?, ?, ?, ?)",
                orderId, fromStatus, toStatus, operatorRole, operatorId, remark);
    }

    private static String placeholders(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }
}
