-- 仅对已装入 B 基础表和 integration-b.sql 的独立副本执行一次。
-- Java 负责事务与状态机。此处保留 B 快照、复合主键和外键，不重置数据。
SET NAMES utf8mb4;
ALTER TABLE product MODIFY description MEDIUMTEXT NULL, MODIFY image_url VARCHAR(2048) NULL;
ALTER TABLE customer_order
  ADD order_no VARCHAR(48) NULL UNIQUE,
  ADD payment_status ENUM('PENDING_PAYMENT','PAID') NULL,
  ADD address_id BIGINT UNSIGNED NULL,
  ADD receiver_name VARCHAR(50), ADD receiver_phone VARCHAR(20), ADD delivery_address VARCHAR(320),
  ADD paid_at DATETIME(6), ADD shipped_at DATETIME(6),
  MODIFY trade_location VARCHAR(200) NULL,
  ADD CONSTRAINT ck_c_address CHECK ((payment_status IS NULL) = (address_id IS NULL));
UPDATE customer_order SET order_no=CONCAT('B-',id);
ALTER TABLE customer_order MODIFY order_no VARCHAR(48) NOT NULL;
ALTER TABLE customer_order_item ADD refunded_amount DECIMAL(12,2) NOT NULL DEFAULT 0,
  ADD CONSTRAINT ck_item_refund CHECK (refunded_amount BETWEEN 0 AND unit_price*quantity);
ALTER TABLE order_status_log ADD operator_id BIGINT UNSIGNED NULL, ADD remark VARCHAR(500);

CREATE TABLE customer_address (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, customer_id BIGINT UNSIGNED NOT NULL,
 receiver_name VARCHAR(50) NOT NULL, receiver_phone VARCHAR(20) NOT NULL,
 region VARCHAR(100), detail_address VARCHAR(200) NOT NULL, is_default BOOLEAN NOT NULL DEFAULT 0,
 default_key TINYINT GENERATED ALWAYS AS (IF(is_default,1,NULL)) STORED,
 created_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6),
 updated_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 UNIQUE (customer_id, default_key), FOREIGN KEY (customer_id) REFERENCES customer(id)
);
CREATE TABLE payment_attempt (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, order_id BIGINT UNSIGNED NOT NULL,
 request_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL, channel ENUM('BANK_CARD','CREDIT_CARD','ALIPAY','WECHAT') NOT NULL,
 amount DECIMAL(12,2) NOT NULL, result ENUM('SUCCESS','FAILED') NOT NULL, failure_reason VARCHAR(200),
 created_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE (order_id,request_id), FOREIGN KEY (order_id) REFERENCES customer_order(id)
);
CREATE TABLE payment_record (
 order_id BIGINT UNSIGNED PRIMARY KEY, request_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
 channel VARCHAR(20) NOT NULL, amount DECIMAL(12,2) NOT NULL, paid_at DATETIME(6) NOT NULL,
 FOREIGN KEY (order_id,request_id) REFERENCES payment_attempt(order_id,request_id)
);
CREATE TABLE shipment (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, order_id BIGINT UNSIGNED NOT NULL UNIQUE,
 carrier_code VARCHAR(20) NOT NULL, carrier_name VARCHAR(60) NOT NULL, tracking_no VARCHAR(64) NOT NULL,
 shipped_at DATETIME(6) NOT NULL, updated_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 FOREIGN KEY (order_id) REFERENCES customer_order(id)
);
CREATE TABLE shipment_tracking (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, shipment_id BIGINT UNSIGNED NOT NULL,
 node_code VARCHAR(40) NOT NULL, node_desc VARCHAR(300) NOT NULL, occurred_at DATETIME(6) NOT NULL,
 sort_no INT NOT NULL, UNIQUE (shipment_id,sort_no), FOREIGN KEY (shipment_id) REFERENCES shipment(id)
);
CREATE TABLE after_sale (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, after_sale_no VARCHAR(48) NOT NULL UNIQUE,
 order_id BIGINT UNSIGNED NOT NULL, product_id BIGINT UNSIGNED NOT NULL, customer_id BIGINT UNSIGNED NOT NULL,
 title VARCHAR(200) NOT NULL, description TEXT NOT NULL, status ENUM('SUBMITTED','NEGOTIATING','CLOSED') NOT NULL DEFAULT 'SUBMITTED',
 open_key TINYINT GENERATED ALWAYS AS (IF(status='CLOSED',NULL,1)) STORED,
 result_type ENUM('RETURN','REFUND','RETURN_AND_REFUND','CLOSE_ONLY'), refund_amount DECIMAL(12,2) DEFAULT 0,
 merchant_remark VARCHAR(500), closed_at DATETIME(6),
 created_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6),
 updated_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 UNIQUE (order_id,product_id,open_key), FOREIGN KEY (order_id,product_id) REFERENCES customer_order_item(order_id,product_id),
 FOREIGN KEY (customer_id) REFERENCES customer(id)
);
CREATE TABLE after_sale_image (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, after_sale_id BIGINT UNSIGNED NOT NULL,
 file_name VARCHAR(255) NOT NULL, content_type VARCHAR(100) NOT NULL, file_size BIGINT NOT NULL, data MEDIUMBLOB NOT NULL,
 FOREIGN KEY (after_sale_id) REFERENCES after_sale(id)
);
CREATE TABLE refund_record (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, order_id BIGINT UNSIGNED NOT NULL, after_sale_id BIGINT UNSIGNED,
 refund_type ENUM('ORDER_CANCEL','AFTER_SALE') NOT NULL, biz_key VARCHAR(100) NOT NULL UNIQUE,
 amount DECIMAL(12,2) NOT NULL, status VARCHAR(40) NOT NULL, remark VARCHAR(500),
 created_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6),
 FOREIGN KEY (order_id) REFERENCES customer_order(id), FOREIGN KEY (after_sale_id) REFERENCES after_sale(id)
);
