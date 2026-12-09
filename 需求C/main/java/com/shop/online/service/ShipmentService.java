package com.shop.online.service;

import com.shop.online.dto.Views;
import com.shop.online.exception.BusinessException;
import com.shop.online.repository.OrderRepository;
import com.shop.online.repository.ShipmentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 商家发货与买家物流查询。承运商与轨迹均为课程演示用的模拟数据。
 */
@Service
public class ShipmentService {

    private static final Map<String, String> CARRIERS = Map.of(
            "SF", "顺丰速运",
            "JD", "京东物流");

    private final ShipmentRepository shipmentRepository;
    private final OrderRepository orderRepository;

    public ShipmentService(ShipmentRepository shipmentRepository, OrderRepository orderRepository) {
        this.shipmentRepository = shipmentRepository;
        this.orderRepository = orderRepository;
    }

    /**
     * 解析并校验承运商编码。
     */
    public static String requireCarrierName(String carrierCode) {
        if (carrierCode == null || carrierCode.isBlank()) {
            throw BusinessException.badRequest("C 配送订单发货必须选择承运商（SF / JD）");
        }
        String code = carrierCode.trim().toUpperCase(Locale.ROOT);
        String name = CARRIERS.get(code);
        if (name == null) {
            throw BusinessException.badRequest("不支持的承运商，仅支持 SF（顺丰速运）或 JD（京东物流）");
        }
        return name;
    }

    /**
     * 写入运单并生成模拟轨迹，必须与订单进入 SHIPPED 处于同一事务。
     */
    @Transactional
    public void ship(long orderId, String carrierCode, String trackingNo) {
        if (trackingNo == null || trackingNo.isBlank()) {
            throw BusinessException.badRequest("发货必须填写运单号");
        }
        String carrierName = requireCarrierName(carrierCode);
        String code = carrierCode.trim().toUpperCase(Locale.ROOT);
        String no = trackingNo.trim();
        if (no.length() > 64) {
            throw BusinessException.badRequest("运单号不能超过 64 个字符");
        }

        LocalDateTime now = LocalDateTime.now().withNano(0);
        long shipmentId = shipmentRepository.insert(orderId, code, carrierName, no, now);
        // 课程演示用模拟轨迹：发货即生成一条完整时间线，全部节点立即可见
        LocalDateTime base = now.minusMinutes(3);
        shipmentRepository.insertTrackings(shipmentId, List.of(
                new ShipmentRepository.TrackingRow("PICKED_UP", "快件已揽收", base),
                new ShipmentRepository.TrackingRow("IN_TRANSIT", "快件运输中", base.plusMinutes(1)),
                new ShipmentRepository.TrackingRow("OUT_FOR_DELIVERY", "快件派送中", base.plusMinutes(2)),
                new ShipmentRepository.TrackingRow("SIGNED", "快件已签收", base.plusMinutes(3))));
    }

    public Views.TrackingView tracking(long customerId, long orderId) {
        OrderRepository.OrderRow order = orderRepository.findById(orderId)
                .orElseThrow(() -> BusinessException.notFound("订单不存在"));
        if (order.customerId() != customerId) {
            throw BusinessException.notFound("订单不存在");
        }
        ShipmentRepository.ShipmentRow shipment = shipmentRepository.findByOrderId(orderId)
                .orElseThrow(() -> BusinessException.notFound("该订单尚未发货"));

        LocalDateTime now = LocalDateTime.now();
        List<ShipmentRepository.TrackingRow> rows = shipmentRepository.findTrackings(shipment.id());
        List<Views.TrackingNodeView> nodes = rows.stream()
                .filter(node -> !node.occurredAt().isAfter(now))
                .map(node -> new Views.TrackingNodeView(node.nodeCode(), node.nodeDesc(), node.occurredAt()))
                .toList();
        LocalDateTime updatedAt = rows.stream()
                .filter(node -> !node.occurredAt().isAfter(now))
                .map(ShipmentRepository.TrackingRow::occurredAt)
                .reduce((first, second) -> second)
                .orElse(shipment.shippedAt());

        return new Views.TrackingView(
                order.id(),
                order.orderNo(),
                order.status(),
                shipment.carrierCode(),
                shipment.carrierName(),
                shipment.trackingNo(),
                shipment.shippedAt(),
                updatedAt,
                nodes);
    }
}
