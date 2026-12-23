package com.shop.online.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 运单与物流轨迹。
 */
@Repository
public class ShipmentRepository {

    private final JdbcTemplate jdbc;

    public ShipmentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record ShipmentRow(long id,
                              long orderId,
                              String carrierCode,
                              String carrierName,
                              String trackingNo,
                              LocalDateTime shippedAt,
                              LocalDateTime updatedAt, boolean signed) {
    }

    public record TrackingRow(String nodeCode, String nodeDesc, LocalDateTime occurredAt) {
    }

    private static final String BASE_SELECT =
            "SELECT id, order_id, carrier_code, carrier_name, tracking_no, shipped_at, updated_at, " +
            "EXISTS(SELECT 1 FROM shipment_tracking t WHERE t.shipment_id = shipment.id AND t.node_code = 'SIGNED') AS is_signed FROM shipment ";

    private static final org.springframework.jdbc.core.RowMapper<ShipmentRow> ROW_MAPPER = (rs, i) ->
            new ShipmentRow(
                    rs.getLong("id"),
                    rs.getLong("order_id"),
                    rs.getString("carrier_code"),
                    rs.getString("carrier_name"),
                    rs.getString("tracking_no"),
                    rs.getTimestamp("shipped_at").toLocalDateTime(),
                    rs.getTimestamp("updated_at").toLocalDateTime(), rs.getBoolean("is_signed"));

    public Optional<ShipmentRow> findByOrderId(long orderId) {
        List<ShipmentRow> list = jdbc.query(BASE_SELECT + "WHERE order_id = ?", ROW_MAPPER, orderId);
        return list.stream().findFirst();
    }

    public Map<Long, ShipmentRow> findByOrderIds(List<Long> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return Collections.emptyMap();
        }
        String sql = BASE_SELECT + "WHERE order_id IN (" +
                String.join(",", Collections.nCopies(orderIds.size(), "?")) + ")";
        Map<Long, ShipmentRow> result = new LinkedHashMap<>();
        jdbc.query(sql, rs -> {
            result.put(rs.getLong("order_id"), new ShipmentRow(
                    rs.getLong("id"),
                    rs.getLong("order_id"),
                    rs.getString("carrier_code"),
                    rs.getString("carrier_name"),
                    rs.getString("tracking_no"),
                    rs.getTimestamp("shipped_at").toLocalDateTime(),
                    rs.getTimestamp("updated_at").toLocalDateTime(), rs.getBoolean("is_signed")));
        }, orderIds.toArray());
        return result;
    }

    public long insert(long orderId, String carrierCode, String carrierName,
                       String trackingNo, LocalDateTime shippedAt) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO shipment (order_id, carrier_code, carrier_name, tracking_no, shipped_at) " +
                            "VALUES (?, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, orderId);
            ps.setString(2, carrierCode);
            ps.setString(3, carrierName);
            ps.setString(4, trackingNo);
            ps.setObject(5, shippedAt);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    public void insertTrackings(long shipmentId, List<TrackingRow> nodes) {
        if (nodes == null || nodes.isEmpty()) {
            return;
        }
        List<Object[]> batch = new java.util.ArrayList<>();
        for (int i = 0; i < nodes.size(); i++) {
            TrackingRow node = nodes.get(i);
            batch.add(new Object[]{shipmentId, node.nodeCode(), node.nodeDesc(), node.occurredAt(), i + 1});
        }
        jdbc.batchUpdate("INSERT INTO shipment_tracking (shipment_id, node_code, node_desc, occurred_at, sort_no) " +
                "VALUES (?, ?, ?, ?, ?)", batch);
    }

    public void sign(long shipmentId, LocalDateTime now) {
        jdbc.update("INSERT INTO shipment_tracking (shipment_id,node_code,node_desc,occurred_at,sort_no) VALUES (?, 'SIGNED', '快件已签收', ?, 3)", shipmentId, now);
        jdbc.update("UPDATE shipment SET updated_at=? WHERE id=?", now, shipmentId);
    }

    public List<TrackingRow> findTrackings(long shipmentId) {
        return jdbc.query(
                "SELECT node_code, node_desc, occurred_at FROM shipment_tracking " +
                        "WHERE shipment_id = ? ORDER BY sort_no, id",
                (rs, i) -> new TrackingRow(
                        rs.getString("node_code"),
                        rs.getString("node_desc"),
                        rs.getTimestamp("occurred_at").toLocalDateTime()), shipmentId);
    }
}
