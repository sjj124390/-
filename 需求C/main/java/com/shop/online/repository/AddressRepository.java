package com.shop.online.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 客户收货地址。
 */
@Repository
public class AddressRepository {

    private final JdbcTemplate jdbc;

    public AddressRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record AddressRow(long id,
                             long customerId,
                             String receiverName,
                             String receiverPhone,
                             String region,
                             String detailAddress,
                             boolean isDefault,
                             LocalDateTime createdAt,
                             LocalDateTime updatedAt) {
    }

    private static final RowMapper<AddressRow> ROW_MAPPER = (rs, i) -> new AddressRow(
            rs.getLong("id"),
            rs.getLong("customer_id"),
            rs.getString("receiver_name"),
            rs.getString("receiver_phone"),
            rs.getString("region"),
            rs.getString("detail_address"),
            rs.getBoolean("is_default"),
            rs.getTimestamp("created_at").toLocalDateTime(),
            rs.getTimestamp("updated_at").toLocalDateTime());

    private static final String BASE_SELECT =
            "SELECT id, customer_id, receiver_name, receiver_phone, region, detail_address, " +
                    "is_default, created_at, updated_at FROM customer_address ";

    public List<AddressRow> findByCustomer(long customerId) {
        return jdbc.query(BASE_SELECT + "WHERE customer_id = ? ORDER BY is_default DESC, updated_at DESC, id DESC",
                ROW_MAPPER, customerId);
    }

    public Optional<AddressRow> findById(long id) {
        List<AddressRow> list = jdbc.query(BASE_SELECT + "WHERE id = ?", ROW_MAPPER, id);
        return list.stream().findFirst();
    }

    public int countByCustomer(long customerId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM customer_address WHERE customer_id = ?", Integer.class, customerId);
        return count == null ? 0 : count;
    }

    /**
     * 锁定客户行，串行化同一客户的地址默认标记变更。
     */
    public void lockCustomer(long customerId) {
        jdbc.query("SELECT id FROM customer WHERE id = ? FOR UPDATE",
                rs -> {
                }, customerId);
    }

    public long insert(long customerId, String receiverName, String receiverPhone,
                       String region, String detailAddress, boolean isDefault) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO customer_address (customer_id, receiver_name, receiver_phone, region, " +
                            "detail_address, is_default) VALUES (?, ?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, customerId);
            ps.setString(2, receiverName);
            ps.setString(3, receiverPhone);
            ps.setString(4, region);
            ps.setString(5, detailAddress);
            ps.setBoolean(6, isDefault);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void update(long id, long customerId, String receiverName, String receiverPhone,
                       String region, String detailAddress) {
        jdbc.update("UPDATE customer_address SET receiver_name = ?, receiver_phone = ?, region = ?, " +
                        "detail_address = ? WHERE id = ? AND customer_id = ?",
                receiverName, receiverPhone, region, detailAddress, id, customerId);
    }

    public void delete(long id, long customerId) {
        jdbc.update("DELETE FROM customer_address WHERE id = ? AND customer_id = ?", id, customerId);
    }

    public void clearDefault(long customerId) {
        jdbc.update("UPDATE customer_address SET is_default = 0 WHERE customer_id = ?", customerId);
    }

    public void markDefault(long id, long customerId) {
        jdbc.update("UPDATE customer_address SET is_default = 1 WHERE id = ? AND customer_id = ?",
                id, customerId);
    }
}
