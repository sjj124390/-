-- =============================================================================
-- 需求 C 正向验收脚本（可重复执行）：地址 → C 下单 → 支付 → 确认/备货 →
-- 发货+轨迹 → 确认完成 → 商品级售后；并验证 B 回归（兼容单沿原流程）。
-- 依赖：schema-c.sql 已执行。运行：mysql -u root -p --default-character-set=utf8mb4 -t < verify-c.sql
-- 说明：本脚本会清空 C 库业务数据并重置演示数据；B 库不受影响。
-- =============================================================================
USE shop_req_c;
SET FOREIGN_KEY_CHECKS = 0;
DELETE FROM after_sales_image;
DELETE FROM refund;
DELETE FROM after_sales_request;
DELETE FROM shipment_trace;
DELETE FROM shipment;
DELETE FROM payment;
DELETE FROM payment_attempt;
DELETE FROM customer_address;
DELETE FROM order_status_log;
DELETE FROM customer_order_item;
DELETE FROM customer_order;
DELETE FROM cart_item;
DELETE FROM favorite;
DELETE FROM product_image;
DELETE FROM product;
DELETE FROM category;
DELETE FROM customer;
DELETE FROM seller;
SET FOREIGN_KEY_CHECKS = 1;
ALTER TABLE customer AUTO_INCREMENT = 1;
ALTER TABLE customer_address AUTO_INCREMENT = 1;
ALTER TABLE product AUTO_INCREMENT = 1;
ALTER TABLE category AUTO_INCREMENT = 1;
ALTER TABLE customer_order AUTO_INCREMENT = 1;
ALTER TABLE order_status_log AUTO_INCREMENT = 1;
ALTER TABLE payment AUTO_INCREMENT = 1;
ALTER TABLE payment_attempt AUTO_INCREMENT = 1;
ALTER TABLE refund AUTO_INCREMENT = 1;
ALTER TABLE shipment AUTO_INCREMENT = 1;
ALTER TABLE shipment_trace AUTO_INCREMENT = 1;
ALTER TABLE after_sales_request AUTO_INCREMENT = 1;
ALTER TABLE after_sales_image AUTO_INCREMENT = 1;

SELECT '========== 0. 演示数据（沿用 B 的基础数据口径） ==========' AS step;
INSERT INTO seller(id, username, password_hash) VALUES(1, 'admin', 'demo-hash');
INSERT INTO category(id, parent_id, name) VALUES(1, NULL, '电子产品');
INSERT INTO customer(username, password_hash, phone, default_location)
VALUES('buyer01', 'demo-hash', '13800000001', '图书馆门口'),
      ('buyer02', 'demo-hash', '13800000002', '南门取件点');
INSERT INTO product(id, seller_id, category_id, name, description, image_url, price, stock, status)
VALUES(1, 1, 1, '智能手机 Pro', '演示商品', 'img/phone.jpg', 4999.00, 5, 'ON_SALE'),
      (2, 1, 1, '长篇小说·示例', '演示商品', 'img/book.jpg', 39.90, 5, 'ON_SALE'),
      (3, 1, 1, '蓝牙耳机', '演示商品', 'img/earphone.jpg', 299.00, 3, 'ON_SALE');

SELECT '========== 1. 地址簿（默认唯一） ==========' AS step;
CALL add_address(1, '张三', '13900001111', '校园东区 1 栋');
CALL add_address(1, '张三', '13900002222', '校园西区 2 栋');
CALL set_default_address(1, 2);
SELECT id, receiver_name, receiver_phone, detail_address, is_default FROM customer_address WHERE customer_id = 1;
SELECT '用非默认地址(1)下单' AS info;

SELECT '========== 2. C 配送单下单（地址快照 + 待支付） ==========' AS step;
CALL merge_cart_item(1, 1, 2);
CALL merge_cart_item(1, 2, 1);
CALL place_c_order(1, '[1,2]', 1);
SELECT id, order_kind, payment_status, status, total_amount, pay_amount,
       receiver_name, receiver_address FROM customer_order WHERE id = 1;
SELECT order_id, product_id, product_name, unit_price, quantity, paid_amount
FROM customer_order_item WHERE order_id = 1;

SELECT '========== 3. 支付（失败重试 → 成功） ==========' AS step;
CALL pay_order(1, 'ALIPAY', 'req-fail-1', 0, 10037.90);
SELECT order_id, channel, request_key, result, amount FROM payment_attempt WHERE order_id = 1;
CALL pay_order(1, 'WECHAT_PAY', 'req-ok-1', 1, 10037.90);
SELECT '支付后再查订单' AS info;
SELECT id, payment_status, paid_at, status FROM customer_order WHERE id = 1;
SELECT order_id, channel, request_key, amount, transaction_no FROM payment WHERE order_id = 1;

SELECT '========== 4. 履约：确认 → 备货 → 发货+轨迹 → 完成 ==========' AS step;
CALL advance_order(1, 'CONFIRMED');
CALL advance_order(1, 'PREPARED');
CALL ship_order(1, 'SF', 'SF1234567890');
SET @ship = (SELECT id FROM shipment WHERE order_id = 1);
CALL add_shipment_trace(@ship, 'IN_TRANSIT', '快件已到达转运中心');
CALL add_shipment_trace(@ship, 'DELIVERED', '快件已签收');
CALL advance_order(1, 'COMPLETED');
SELECT id, status, payment_status FROM customer_order WHERE id = 1;
SELECT order_id, carrier_name, tracking_no, node_code, node_desc, trace_time
FROM v_shipment_tracking WHERE order_id = 1 ORDER BY trace_time;
SELECT from_status, to_status, actor FROM order_status_log WHERE order_id = 1 ORDER BY id;

SELECT '========== 5. 商品级售后（多商品订单只申请一条明细） ==========' AS step;
CALL apply_after_sales(1, 2, 1, '小说有破损', '收到时封面破损，申请退货退款');
SET @rid = LAST_INSERT_ID();
INSERT INTO after_sales_image(request_id, image_url, sort_order)
VALUES(@rid, 'img/aftersale/book-1.jpg', 0), (@rid, 'img/aftersale/book-2.jpg', 1);
CALL resolve_after_sales(@rid, 'NEGOTIATING', NULL, NULL, NULL);
CALL resolve_after_sales(@rid, 'CLOSED', 'RETURN_AND_REFUND', 39.90, '协商完成，退货并退款');
SELECT request_id, product_name, title, status, result_type, image_urls
FROM v_after_sales_detail WHERE request_id = @rid;
SELECT order_id, scope, ref_id, amount, reason FROM refund WHERE order_id = 1;
SELECT '售后后订单仍为交易完成' AS info;
SELECT id, status FROM customer_order WHERE id = 1;

SELECT '========== 6. 已支付订单取消：整单模拟退款一次 ==========' AS step;
CALL add_address(2, '李四', '13900003333', '校园南区 3 栋');
CALL merge_cart_item(2, 3, 1);
CALL place_c_order(2, '[3]', 3);
CALL pay_order(2, 'DEBIT_CARD', 'req-ok-2', 1, 299.00);
CALL cancel_order(2, 'CUSTOMER', '不需要了');
SELECT id, order_kind, payment_status, status, cancel_actor, cancel_reason FROM customer_order WHERE id = 2;
SELECT order_id, scope, ref_id, amount, reason FROM refund WHERE order_id = 2;
SELECT id, stock, status FROM product WHERE id = 3;
SELECT from_status, to_status, actor FROM order_status_log WHERE order_id = 2 ORDER BY id;

SELECT '========== 7. B 回归：兼容单沿原流程 + 取消回补 ==========' AS step;
CALL merge_cart_item(1, 3, 2);
CALL place_order(1, '[3]');
SELECT id, order_kind, payment_status, status, total_amount FROM customer_order WHERE id = 3;
CALL advance_order(3, 'CONFIRMED');
CALL cancel_order(3, 'SELLER', 'B 兼容单取消');
SELECT id, status, payment_status FROM customer_order WHERE id = 3;
SELECT 'B 单取消不应产生退款记录' AS info;
SELECT COUNT(*) AS refund_rows FROM refund WHERE order_id = 3;
SELECT id, stock FROM product WHERE id = 3;
CALL merge_cart_item(1, 3, 1);
CALL cart_to_favorite(1, '[3]');
SELECT '收藏与购物车剩余' AS info;
SELECT customer_id, product_id FROM favorite WHERE customer_id = 1;
SELECT COUNT(*) AS cart_rows FROM cart_item WHERE customer_id = 1;

SELECT '========== 8. 汇总校验 ==========' AS step;
SELECT '订单数' AS item, COUNT(*) AS result FROM customer_order
UNION ALL SELECT 'C配送单数', COUNT(*) FROM customer_order WHERE order_kind = 'C'
UNION ALL SELECT 'B兼容单数', COUNT(*) FROM customer_order WHERE order_kind = 'B'
UNION ALL SELECT '成功支付数', COUNT(*) FROM payment
UNION ALL SELECT '模拟退款数', COUNT(*) FROM refund
UNION ALL SELECT '售后申请数', COUNT(*) FROM after_sales_request
UNION ALL SELECT '运单数', COUNT(*) FROM shipment
UNION ALL SELECT '状态流水数', COUNT(*) FROM order_status_log
UNION ALL SELECT '负库存数', COUNT(*) FROM product WHERE stock < 0;
