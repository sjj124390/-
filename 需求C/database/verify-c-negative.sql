-- =============================================================================
-- 需求 C 负向验收脚本：验证 C.1-2 / C.2-2 / C.3-2 的拦截规则
-- 依赖：schema-c.sql + verify-c.sql 已执行（正向演示数据就绪）。
-- 说明：每个用例独立准备数据；预期错误会中断普通 mysql 会话，请用 --force：
--       mysql -u root -p --default-character-set=utf8mb4 --force < verify-c-negative.sql
-- =============================================================================
USE shop_req_c;

SELECT 'N1 待支付的 C 单不可确认（必须先支付）' AS case_name;
CALL merge_cart_item(1, 3, 1);
CALL place_c_order(1, '[3]', 1);
SET @oid = LAST_INSERT_ID();
CALL advance_order(@oid, 'CONFIRMED');

SELECT 'N2 相同请求标识重复提交被唯一键拦截' AS case_name;
CALL pay_order(@oid, 'ALIPAY', 'neg-req-1', 0, 299.00);
CALL pay_order(@oid, 'ALIPAY', 'neg-req-1', 1, 299.00);

SELECT 'N3 同一订单至多一笔成功支付（独立重放）' AS case_name;
CALL pay_order(@oid, 'WECHAT_PAY', 'neg-req-2', 1, 299.00);
CALL pay_order(@oid, 'ALIPAY', 'neg-req-3', 1, 299.00);

SELECT 'N4 待支付取消后迟到的成功结果不得改变终态' AS case_name;
CALL merge_cart_item(2, 3, 1);
CALL place_c_order(2, '[3]', 3);
SET @oid4 = LAST_INSERT_ID();
CALL cancel_order(@oid4, 'CUSTOMER', '不再需要');
CALL pay_order(@oid4, 'WECHAT_PAY', 'neg-req-late', 1, 299.00);
SELECT id, status, payment_status FROM customer_order WHERE id = @oid4;

SELECT 'N5 已取消订单重复取消被拒（库存只回补一次）' AS case_name;
CALL cancel_order(@oid4, 'SELLER', '重复取消');

SELECT 'N6 缺运单号发货被拦截' AS case_name;
CALL merge_cart_item(1, 2, 1);
CALL place_c_order(1, '[2]', 1);
SET @oid6 = LAST_INSERT_ID();
CALL pay_order(@oid6, 'ALIPAY', 'neg-req-6', 1, 39.90);
CALL advance_order(@oid6, 'CONFIRMED');
CALL advance_order(@oid6, 'PREPARED');
CALL ship_order(@oid6, 'SF', '');

SELECT 'N7 未备货完成不可发货' AS case_name;
CALL merge_cart_item(2, 2, 1);
CALL place_c_order(2, '[2]', 3);
SET @oid7 = LAST_INSERT_ID();
CALL pay_order(@oid7, 'ALIPAY', 'neg-req-7', 1, 39.90);
CALL advance_order(@oid7, 'CONFIRMED');
CALL ship_order(@oid7, 'JD', 'JD0000000001');

SELECT 'N8 未完成订单不可申请售后' AS case_name;
CALL apply_after_sales(@oid6, 2, 1, '未完成订单', '应被拒绝');

SELECT 'N9 同一明细重复的未结案申请被拦截' AS case_name;
CALL apply_after_sales(1, 2, 1, '封面破损复申请', '同一明细只允许一个未结案申请');
SET @rid = LAST_INSERT_ID();
CALL apply_after_sales(1, 2, 1, '重复申请', '应被拒绝');

SELECT 'N10 退款金额超过明细实付被拦截' AS case_name;
CALL resolve_after_sales(@rid, 'CLOSED', 'REFUND', 999.00, '超额退款');

SELECT 'N11 他人地址的订单不可提交（地址归属校验）' AS case_name;
CALL merge_cart_item(2, 1, 1);
CALL place_c_order(2, '[1]', 1);

SELECT 'N12 他人订单不可申请售后（归属校验）' AS case_name;
CALL apply_after_sales(1, 1, 2, '他人订单', '应被拒绝');

SELECT 'N13 售后非法状态跳转被拦截' AS case_name;
CALL resolve_after_sales(@rid, 'NEGOTIATING', NULL, NULL, '重复推进');

SELECT '========== 负向用例执行后的关键状态 ==========' AS step;
SELECT '待支付订单仍为待支付' AS item, payment_status FROM customer_order WHERE id = @oid
UNION ALL SELECT '迟到支付被拒的订单状态', status FROM customer_order WHERE id = @oid4
UNION ALL SELECT '迟到支付 attempts', result FROM payment_attempt WHERE order_id = @oid4
UNION ALL SELECT '超额退款未落库', COUNT(*) FROM refund WHERE ref_id = @rid;
