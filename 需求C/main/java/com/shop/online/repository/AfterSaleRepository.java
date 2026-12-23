package com.shop.online.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 商品级售后申请与问题图片。
 */
@Repository
public class AfterSaleRepository {

    private final JdbcTemplate jdbc;

    public AfterSaleRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record AfterSaleRow(long id,
                               String afterSaleNo,
                               long orderId,
                               String orderNo,
                               long productId,
                               String productName,
                               long customerId,
                               BigDecimal itemPrice,
                               int itemQuantity,
                               BigDecimal itemRefundedAmount,
                               String title,
                               String description,
                               String status,
                               String resultType,
                               BigDecimal refundAmount,
                               String merchantRemark,
                               LocalDateTime createdAt,
                               LocalDateTime updatedAt,
                               LocalDateTime closedAt) {
    }

    public record ImageRow(long id,
                           long afterSaleId,
                           String fileName,
                           String contentType,
                           long fileSize) {
    }

    public record ImageContent(String fileName, String contentType, byte[] data) {
    }

    private static final String BASE_SELECT =
            "SELECT a.id, a.after_sale_no, a.order_id, o.order_no, a.product_id, i.product_name, " +
                    "a.customer_id, i.unit_price AS item_price, i.quantity AS item_quantity, " +
                    "i.refunded_amount AS item_refunded_amount, a.title, a.description, a.status, " +
                    "a.result_type, a.refund_amount, a.merchant_remark, a.created_at, a.updated_at, a.closed_at " +
                    "FROM after_sale a " +
                    "JOIN customer_order o ON o.id = a.order_id " +
                    "JOIN customer_order_item i ON i.order_id = a.order_id AND i.product_id = a.product_id ";

    private static final org.springframework.jdbc.core.RowMapper<AfterSaleRow> ROW_MAPPER = (rs, i) -> new AfterSaleRow(
            rs.getLong("id"),
            rs.getString("after_sale_no"),
            rs.getLong("order_id"),
            rs.getString("order_no"),
            rs.getLong("product_id"),
            rs.getString("product_name"),
            rs.getLong("customer_id"),
            rs.getBigDecimal("item_price"),
            rs.getInt("item_quantity"),
            rs.getBigDecimal("item_refunded_amount"),
            rs.getString("title"),
            rs.getString("description"),
            rs.getString("status"),
            rs.getString("result_type"),
            rs.getBigDecimal("refund_amount"),
            rs.getString("merchant_remark"),
            rs.getTimestamp("created_at").toLocalDateTime(),
            rs.getTimestamp("updated_at").toLocalDateTime(),
            rs.getTimestamp("closed_at") == null ? null : rs.getTimestamp("closed_at").toLocalDateTime());

    public Optional<AfterSaleRow> findById(long id) {
        List<AfterSaleRow> list = jdbc.query(BASE_SELECT + "WHERE a.id = ?", ROW_MAPPER, id);
        return list.stream().findFirst();
    }

    public Optional<AfterSaleRow> lockById(long id) {
        List<AfterSaleRow> list = jdbc.query(BASE_SELECT + "WHERE a.id = ? FOR UPDATE", ROW_MAPPER, id);
        return list.stream().findFirst();
    }

    public List<AfterSaleRow> findByCustomer(long customerId, String status) {
        if (status == null || status.isBlank()) {
            return jdbc.query(BASE_SELECT + "WHERE a.customer_id = ? ORDER BY a.id DESC",
                    ROW_MAPPER, customerId);
        }
        return jdbc.query(BASE_SELECT + "WHERE a.customer_id = ? AND a.status = ? ORDER BY a.id DESC",
                ROW_MAPPER, customerId, status);
    }

    public List<AfterSaleRow> findAll(String status) {
        if (status == null || status.isBlank()) {
            return jdbc.query(BASE_SELECT + "ORDER BY a.id DESC", ROW_MAPPER);
        }
        return jdbc.query(BASE_SELECT + "WHERE a.status = ? ORDER BY a.id DESC", ROW_MAPPER, status);
    }

    public boolean hasOpen(long orderId, long productId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM after_sale WHERE order_id = ? AND product_id = ? " +
                        "AND status IN ('SUBMITTED', 'NEGOTIATING')", Integer.class, orderId, productId);
        return count != null && count > 0;
    }

    public BigDecimal sumClosedRefund(long orderId, long productId) {
        BigDecimal sum = jdbc.queryForObject(
                "SELECT COALESCE(SUM(refund_amount), 0) FROM after_sale " +
                        "WHERE order_id = ? AND product_id = ? AND status = 'CLOSED'",
                BigDecimal.class, orderId, productId);
        return sum == null ? BigDecimal.ZERO : sum;
    }

    public long insert(String afterSaleNo, long orderId, long productId, long customerId,
                       String title, String description, String status) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO after_sale (after_sale_no, order_id, product_id, customer_id, title, " +
                            "description, status) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, afterSaleNo);
            ps.setLong(2, orderId);
            ps.setLong(3, productId);
            ps.setLong(4, customerId);
            ps.setString(5, title);
            ps.setString(6, description);
            ps.setString(7, status);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void updateStatus(long id, String status, String resultType, BigDecimal refundAmount,
                             String merchantRemark, LocalDateTime closedAt) {
        jdbc.update("UPDATE after_sale SET status = ?, result_type = ?, refund_amount = ?, " +
                        "merchant_remark = ?, closed_at = ? WHERE id = ?",
                status, resultType, refundAmount, merchantRemark, closedAt, id);
    }

    public void insertImage(long afterSaleId, String fileName, String contentType,
                            long fileSize, byte[] data) {
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO after_sale_image (after_sale_id, file_name, content_type, file_size, data) " +
                            "VALUES (?, ?, ?, ?, ?)");
            ps.setLong(1, afterSaleId);
            ps.setString(2, fileName);
            ps.setString(3, contentType);
            ps.setLong(4, fileSize);
            ps.setBytes(5, data);
            return ps;
        });
    }

    public List<ImageRow> findImages(long afterSaleId) {
        return jdbc.query(
                "SELECT id, after_sale_id, file_name, content_type, file_size FROM after_sale_image " +
                        "WHERE after_sale_id = ? ORDER BY id",
                (rs, i) -> new ImageRow(
                        rs.getLong("id"),
                        rs.getLong("after_sale_id"),
                        rs.getString("file_name"),
                        rs.getString("content_type"),
                        rs.getLong("file_size")), afterSaleId);
    }

    public Optional<ImageContent> findImage(long imageId) {
        List<ImageContent> list = jdbc.query(
                "SELECT file_name, content_type, data FROM after_sale_image WHERE id = ?",
                (rs, i) -> new ImageContent(
                        rs.getString("file_name"),
                        rs.getString("content_type"),
                        rs.getBytes("data")), imageId);
        return list.stream().findFirst();
    }

    public Optional<ImageRow> findImageMeta(long imageId) {
        List<ImageRow> list = jdbc.query(
                "SELECT id, after_sale_id, file_name, content_type, file_size FROM after_sale_image WHERE id = ?",
                (rs, i) -> new ImageRow(
                        rs.getLong("id"),
                        rs.getLong("after_sale_id"),
                        rs.getString("file_name"),
                        rs.getString("content_type"),
                        rs.getLong("file_size")), imageId);
        return list.stream().findFirst();
    }
}
