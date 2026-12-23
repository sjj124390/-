SELECT 'orders',COUNT(*) FROM customer_order;
SELECT 'payments',COUNT(*) FROM payment_record;
SELECT 'refunds',COUNT(*) FROM refund_record;
SELECT 'images',COUNT(*) FROM after_sale_image;
SELECT IF(
  (SELECT COUNT(*) FROM payment_record) >= 4 AND
  (SELECT COUNT(*) FROM shipment) >= 2 AND
  (SELECT COUNT(*) FROM refund_record WHERE refund_type='ORDER_CANCEL') >= 2 AND
  (SELECT COUNT(*) FROM after_sale_image) >= 8 AND
  NOT EXISTS (SELECT 1 FROM customer_order o LEFT JOIN payment_record p ON o.id=p.order_id
    WHERE (o.payment_status='PAID' AND (p.order_id IS NULL OR p.amount<>o.total_amount))
    OR (p.order_id IS NOT NULL AND COALESCE(o.payment_status,'')<>'PAID')) AND
  NOT EXISTS (SELECT order_id FROM payment_attempt WHERE result='SUCCESS' GROUP BY order_id HAVING COUNT(*)>1) AND
  NOT EXISTS (SELECT order_id FROM refund_record WHERE refund_type='ORDER_CANCEL' GROUP BY order_id HAVING COUNT(*)>1) AND
  NOT EXISTS (SELECT 1 FROM customer_order_item i WHERE i.refunded_amount<>(
    SELECT COALESCE(SUM(a.refund_amount),0) FROM after_sale a
    WHERE a.order_id=i.order_id AND a.product_id=i.product_id AND a.status='CLOSED'))
  ,'PASS','FAIL');
