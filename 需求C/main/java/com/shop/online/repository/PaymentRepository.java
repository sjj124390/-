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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 支付尝试、支付成功记录与模拟退款记录。
 */
@Repository
public class PaymentRepository {

    private final JdbcTemplate jdbc;

    public PaymentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record AttemptRow(long id,
                             long orderId,
                             String requestId,
                             String channel,
                             BigDecimal amount,
                             String result,
                             String failureReason,
                             LocalDateTime createdAt) {
    }

    public record SuccessRow(long orderId,
                             String requestId,
                             String channel,
                             BigDecimal amount,
                             LocalDateTime paidAt) {
    }

    public record RefundRow(long orderId,
                            String refundType,
                            BigDecimal amount,
                            String status,
                            String remark,
                            LocalDateTime createdAt) {
    }

    private static final RowMapper<AttemptRow> ATTEMPT_MAPPER = (rs, i) -> new AttemptRow(
            rs.getLong("id"),
            rs.getLong("order_id"),
            rs.getString("request_id"),
            rs.getString("channel"),
            rs.getBigDecimal("amount"),
            rs.getString("result"),
            rs.getString("failure_reason"),
            rs.getTimestamp("created_at").toLocalDateTime());

    public Optional<AttemptRow> findAttempt(long orderId, String requestId) {
        List<AttemptRow> list = jdbc.query(
                "SELECT id, order_id, request_id, channel, amount, result, failure_reason, created_at " +
                        "FROM payment_attempt WHERE order_id = ? AND request_id = ?",
                ATTEMPT_MAPPER, orderId, requestId);
        return list.stream().findFirst();
    }

    public long insertAttempt(long orderId, String requestId, String channel,
                              BigDecimal amount, String result, String failureReason) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO payment_attempt (order_id, request_id, channel, amount, result, failure_reason) " +
                            "VALUES (?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, orderId);
            ps.setString(2, requestId);
            ps.setString(3, channel);
            ps.setBigDecimal(4, amount);
            ps.setString(5, result);
            if (failureReason == null) {
                ps.setNull(6, Types.VARCHAR);
            } else {
                ps.setString(6, failureReason);
            }
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public Optional<SuccessRow> findSuccess(long orderId) {
        List<SuccessRow> list = jdbc.query(
                "SELECT order_id, request_id, channel, amount, paid_at FROM payment_record WHERE order_id = ?",
                (rs, i) -> new SuccessRow(
                        rs.getLong("order_id"),
                        rs.getString("request_id"),
                        rs.getString("channel"),
                        rs.getBigDecimal("amount"),
                        rs.getTimestamp("paid_at").toLocalDateTime()), orderId);
        return list.stream().findFirst();
    }

    /**
     * 写入成功支付记录；同一订单重复写入由唯一约束忽略，保证至多一笔成功支付。
     */
    public void insertSuccess(long orderId, String requestId, String channel,
                              BigDecimal amount, LocalDateTime paidAt) {
        jdbc.update("INSERT IGNORE INTO payment_record (order_id, request_id, channel, amount, paid_at) " +
                "VALUES (?, ?, ?, ?, ?)", orderId, requestId, channel, amount, paidAt);
    }

    /**
     * 写入模拟退款；bizKey 唯一，重复写入直接忽略。
     */
    public void insertRefund(long orderId, Long afterSaleId, String refundType,
                             String bizKey, BigDecimal amount, String remark) {
        jdbc.update("INSERT IGNORE INTO refund_record (order_id, after_sale_id, refund_type, biz_key, " +
                        "amount, status, remark) VALUES (?, ?, ?, ?, ?, 'SIMULATED_SUCCESS', ?)",
                orderId, afterSaleId, refundType, bizKey, amount, remark);
    }

    /**
     * 批量查询订单的整单取消退款（订单详情使用）。
     */
    public Map<Long, RefundRow> findCancelRefunds(List<Long> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return Collections.emptyMap();
        }
        String sql = "SELECT order_id, refund_type, amount, status, remark, created_at FROM refund_record " +
                "WHERE refund_type = 'ORDER_CANCEL' AND order_id IN (" +
                String.join(",", Collections.nCopies(orderIds.size(), "?")) + ")";
        Map<Long, RefundRow> result = new LinkedHashMap<>();
        jdbc.query(sql, rs -> {
            result.put(rs.getLong("order_id"), new RefundRow(
                    rs.getLong("order_id"),
                    rs.getString("refund_type"),
                    rs.getBigDecimal("amount"),
                    rs.getString("status"),
                    rs.getString("remark"),
                    rs.getTimestamp("created_at").toLocalDateTime()));
        }, orderIds.toArray());
        return result;
    }
}
