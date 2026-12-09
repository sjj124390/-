-- =============================================================================
-- 在线购物系统 · 需求 C 数据库（在线支付 / 快递配送 / 商品级售后）
-- 负责人：朱江（第 10 组 · 数据库）
-- 适用：MySQL 8.0.16+（在 8.0.46 验证）
--
-- 基线：需求 B 的 shop_req_b（schema-b.sql）。本脚本创建独立库 shop_req_c，
--       从 B 库克隆 10 张基础表结构与数据，再做 C 增量升级，B 库不受影响。
--       新环境初始化顺序：schema-b.sql →（可选 verify-b.sql 演示数据）→ schema-c.sql
--
-- C 增量内容：
--   1. 订单表加订单类型、支付状态、实付金额、地址快照字段；明细表加实付分摊；
--   2. 新增 8 张表：地址簿、支付尝试、成功支付、模拟退款、运单、物流轨迹、
--      售后申请、售后图片；
--   3. 默认地址唯一、支付幂等、整单退款去重、未结案售后唯一均由数据库约束保证；
--   4. 新增/升级过程：地址管理、C 配送单下单、支付、发货+轨迹、售后申请与结案；
--      C 单必须已支付才能从 PLACED 进入 CONFIRMED；取消按 B 规则并补记模拟退款。
-- =============================================================================
CREATE DATABASE IF NOT EXISTS shop_req_c CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE shop_req_c;

-- -----------------------------------------------------------------------------
-- 0. 从需求 B 库克隆基础表（CREATE TABLE LIKE 保留列、索引与外键；触发器/视图需重建）
--    按外键依赖顺序删除与创建。本脚本可重复执行（整个 C 库基础表重建）。
-- -----------------------------------------------------------------------------
SET FOREIGN_KEY_CHECKS = 0;
DROP TABLE IF EXISTS order_status_log;
DROP TABLE IF EXISTS customer_order_item;
DROP TABLE IF EXISTS customer_order;
DROP TABLE IF EXISTS cart_item;
DROP TABLE IF EXISTS favorite;
DROP TABLE IF EXISTS product_image;
DROP TABLE IF EXISTS product;
DROP TABLE IF EXISTS category;
DROP TABLE IF EXISTS customer;
DROP TABLE IF EXISTS seller;
DROP TABLE IF EXISTS after_sales_image;
DROP TABLE IF EXISTS after_sales_request;
DROP TABLE IF EXISTS shipment_trace;
DROP TABLE IF EXISTS shipment;
DROP TABLE IF EXISTS refund;
DROP TABLE IF EXISTS payment;
DROP TABLE IF EXISTS payment_attempt;
DROP TABLE IF EXISTS customer_address;

CREATE TABLE seller            LIKE shop_req_b.seller;
CREATE TABLE category          LIKE shop_req_b.category;
CREATE TABLE product           LIKE shop_req_b.product;
CREATE TABLE product_image     LIKE shop_req_b.product_image;
CREATE TABLE customer          LIKE shop_req_b.customer;
CREATE TABLE favorite          LIKE shop_req_b.favorite;
CREATE TABLE cart_item         LIKE shop_req_b.cart_item;
CREATE TABLE customer_order    LIKE shop_req_b.customer_order;
CREATE TABLE customer_order_item LIKE shop_req_b.customer_order_item;
CREATE TABLE order_status_log  LIKE shop_req_b.order_status_log;
SET FOREIGN_KEY_CHECKS = 1;

INSERT INTO seller (id, username, password_hash, created_at, updated_at)
  SELECT id, username, password_hash, created_at, updated_at FROM shop_req_b.seller;
INSERT INTO category (id, parent_id, name, sort_order, created_at)
  SELECT id, parent_id, name, sort_order, created_at FROM shop_req_b.category;
INSERT INTO product (id, seller_id, category_id, name, description, image_url, price, stock, status, created_at, updated_at)
  SELECT id, seller_id, category_id, name, description, image_url, price, stock, status, created_at, updated_at FROM shop_req_b.product;
INSERT INTO product_image (id, product_id, url, sort_order, created_at)
  SELECT id, product_id, url, sort_order, created_at FROM shop_req_b.product_image;
INSERT INTO customer (id, username, password_hash, phone, default_location, created_at, updated_at)
  SELECT id, username, password_hash, phone, default_location, created_at, updated_at FROM shop_req_b.customer;
INSERT INTO favorite (customer_id, product_id, created_at)
  SELECT customer_id, product_id, created_at FROM shop_req_b.favorite;
INSERT INTO cart_item (customer_id, product_id, quantity, created_at, updated_at)
  SELECT customer_id, product_id, quantity, created_at, updated_at FROM shop_req_b.cart_item;
INSERT INTO customer_order (id, customer_id, status, total_amount, buyer_name, buyer_phone, trade_location,
                            cancel_actor, cancel_reason, created_at, updated_at, cancelled_at)
  SELECT id, customer_id, status, total_amount, buyer_name, buyer_phone, trade_location,
         cancel_actor, cancel_reason, created_at, updated_at, cancelled_at FROM shop_req_b.customer_order;
INSERT INTO customer_order_item (order_id, product_id, product_name, unit_price, quantity)
  SELECT order_id, product_id, product_name, unit_price, quantity FROM shop_req_b.customer_order_item;
INSERT INTO order_status_log (id, order_id, from_status, to_status, actor, created_at)
  SELECT id, order_id, from_status, to_status, actor, created_at FROM shop_req_b.order_status_log;

-- -----------------------------------------------------------------------------
-- 1. 订单主表增量：订单类型 / 支付状态 / 实付金额 / 地址快照
--    B 兼容单 order_kind='B'，payment_status 必须为 NULL（显示原交易信息）；
--    C 配送单 order_kind='C'，payment_status 非空（PENDING_PAYMENT / PAID）。
-- -----------------------------------------------------------------------------
ALTER TABLE customer_order
  ADD COLUMN order_kind ENUM('B','C') NOT NULL DEFAULT 'B' COMMENT 'B兼容单/C配送单' AFTER id,
  ADD COLUMN payment_status ENUM('PENDING_PAYMENT','PAID') NULL COMMENT 'C 单支付状态，B 单为 NULL' AFTER status,
  ADD COLUMN pay_amount DECIMAL(12,2) NULL COMMENT 'C 单实付金额快照' AFTER total_amount,
  ADD COLUMN delivery_address_id BIGINT UNSIGNED NULL COMMENT '下单选中的地址 id' AFTER trade_location,
  ADD COLUMN receiver_name VARCHAR(50) NULL COMMENT '收件人快照',
  ADD COLUMN receiver_phone VARCHAR(20) NULL COMMENT '收件电话快照',
  ADD COLUMN receiver_address VARCHAR(300) NULL COMMENT '详细地址快照',
  ADD COLUMN paid_at DATETIME(6) NULL COMMENT '支付成功时间',
  ADD KEY idx_order_kind (order_kind, payment_status, created_at),
  ADD CONSTRAINT ck_order_kind_payment CHECK (
    (order_kind = 'B' AND payment_status IS NULL)
    OR (order_kind = 'C' AND payment_status IS NOT NULL));

-- 明细实付分摊：售后退款的上限基准（B 单迁移时填 unit_price * quantity）
ALTER TABLE customer_order_item
  ADD COLUMN paid_amount DECIMAL(10,2) NULL COMMENT '该明细实付金额，售后累计退款上限基准' AFTER quantity;

-- 迁移 B 历史订单：明细实付按快照金额回填（订单保持 B 类型、支付状态 NULL）
UPDATE customer_order_item i
JOIN customer_order o ON o.id = i.order_id AND o.order_kind = 'B'
SET i.paid_amount = i.unit_price * i.quantity;

-- -----------------------------------------------------------------------------
-- 2. 地址簿：一个客户多个地址，默认地址在数据库层唯一
--    default_key 生成列：默认行存 1、非默认行存 NULL；MySQL 唯一索引不约束 NULL，
--    因此同一客户最多一个默认地址，并发设置默认也不会产生两个。
-- -----------------------------------------------------------------------------
CREATE TABLE customer_address (
  id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  customer_id BIGINT UNSIGNED NOT NULL,
  receiver_name VARCHAR(50) NOT NULL,
  receiver_phone VARCHAR(20) NOT NULL,
  detail_address VARCHAR(300) NOT NULL,
  is_default TINYINT(1) NOT NULL DEFAULT 0,
  default_key TINYINT UNSIGNED GENERATED ALWAYS AS (CASE WHEN is_default = 1 THEN 1 ELSE NULL END) STORED,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_address_default (customer_id, default_key),
  KEY idx_address_customer (customer_id, created_at),
  CONSTRAINT fk_address_customer FOREIGN KEY (customer_id) REFERENCES customer(id),
  CONSTRAINT ck_address_default CHECK (is_default IN (0,1))
) ENGINE=InnoDB COMMENT='买家收货地址簿（默认地址唯一）';

-- -----------------------------------------------------------------------------
-- 3. 支付：尝试记录（含失败与幂等键） + 成功记录（同一订单至多一笔）
-- -----------------------------------------------------------------------------
CREATE TABLE payment_attempt (
  id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  order_id BIGINT UNSIGNED NOT NULL,
  channel ENUM('DEBIT_CARD','CREDIT_CARD','ALIPAY','WECHAT_PAY') NOT NULL COMMENT '四种演示渠道',
  request_key VARCHAR(100) NOT NULL COMMENT '请求标识（幂等键），相同标识重复提交只落一行',
  result ENUM('SUCCESS','FAILED','LATE_REJECTED') NOT NULL COMMENT 'LATE_REJECTED=订单已取消，迟到成功结果被拒',
  amount DECIMAL(12,2) NOT NULL,
  fail_reason VARCHAR(200) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_pay_request (order_id, request_key),
  KEY idx_attempt_order (order_id, created_at),
  CONSTRAINT fk_attempt_order FOREIGN KEY (order_id) REFERENCES customer_order(id)
) ENGINE=InnoDB COMMENT='模拟支付尝试（失败单独记录，支持失败重试与幂等）';

CREATE TABLE payment (
  id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  order_id BIGINT UNSIGNED NOT NULL UNIQUE COMMENT '同一订单至多一笔成功支付',
  channel ENUM('DEBIT_CARD','CREDIT_CARD','ALIPAY','WECHAT_PAY') NOT NULL,
  request_key VARCHAR(100) NOT NULL,
  amount DECIMAL(12,2) NOT NULL,
  transaction_no VARCHAR(100) NOT NULL COMMENT '模拟流水号',
  paid_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_payment_order FOREIGN KEY (order_id) REFERENCES customer_order(id),
  CONSTRAINT ck_payment_amount CHECK (amount > 0)
) ENGINE=InnoDB COMMENT='成功支付记录（订单唯一，模拟支付）';

-- -----------------------------------------------------------------------------
-- 4. 模拟退款：整单取消退款 + 售后明细退款，各自去重
--    dedup_key：ORDER_CANCEL 用订单号，AFTER_SALES 用售后单号；
--    唯一索引保证「取消只退一次」「同一售后单退款记录不重复」。
-- -----------------------------------------------------------------------------
CREATE TABLE refund (
  id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  order_id BIGINT UNSIGNED NOT NULL,
  scope ENUM('ORDER_CANCEL','AFTER_SALES') NOT NULL,
  ref_id BIGINT UNSIGNED NULL COMMENT '售后单 id（售后退款时非空）',
  amount DECIMAL(12,2) NOT NULL,
  reason VARCHAR(500) NOT NULL,
  dedup_key VARCHAR(40) GENERATED ALWAYS AS (
    CASE WHEN scope = 'ORDER_CANCEL' THEN CONCAT('C:', order_id)
         ELSE CONCAT('A:', COALESCE(ref_id, 0)) END) STORED,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_refund_dedup (dedup_key),
  KEY idx_refund_order (order_id),
  CONSTRAINT fk_refund_order FOREIGN KEY (order_id) REFERENCES customer_order(id),
  CONSTRAINT ck_refund_amount CHECK (amount > 0)
) ENGINE=InnoDB COMMENT='模拟退款记录（整单取消 / 售后明细，去重）';

-- -----------------------------------------------------------------------------
-- 5. 配送：运单（订单唯一） + 轨迹节点（同节点不重复）
-- -----------------------------------------------------------------------------
CREATE TABLE shipment (
  id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  order_id BIGINT UNSIGNED NOT NULL UNIQUE COMMENT '一单一运单',
  carrier_code VARCHAR(20) NOT NULL COMMENT 'SF / JD 等承运商编码',
  carrier_name VARCHAR(50) NOT NULL COMMENT '承运商名称（顺丰/京东物流）',
  tracking_no VARCHAR(50) NOT NULL,
  shipped_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_shipment_order FOREIGN KEY (order_id) REFERENCES customer_order(id)
) ENGINE=InnoDB COMMENT='发货运单（与订单状态 SHIPPED 同事务写入）';

CREATE TABLE shipment_trace (
  id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  shipment_id BIGINT UNSIGNED NOT NULL,
  node_code ENUM('ACCEPTED','IN_TRANSIT','DELIVERED') NOT NULL COMMENT '已揽收/运输中/已签收',
  node_desc VARCHAR(200) NOT NULL,
  trace_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_trace_node (shipment_id, node_code),
  KEY idx_trace_shipment (shipment_id, trace_time),
  CONSTRAINT fk_trace_shipment FOREIGN KEY (shipment_id) REFERENCES shipment(id)
) ENGINE=InnoDB COMMENT='模拟物流轨迹节点（签收与订单完成分别展示）';

-- -----------------------------------------------------------------------------
-- 6. 售后：申请（同一明细同一时间仅一个未结案） + 多张问题图片
--    active_key：未结案时存「订单:商品」，结案后为 NULL，唯一索引只约束未结案申请。
-- -----------------------------------------------------------------------------
CREATE TABLE after_sales_request (
  id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  order_id BIGINT UNSIGNED NOT NULL,
  product_id BIGINT UNSIGNED NOT NULL,
  customer_id BIGINT UNSIGNED NOT NULL,
  title VARCHAR(100) NOT NULL,
  description TEXT NOT NULL,
  status ENUM('SUBMITTED','NEGOTIATING','CLOSED') NOT NULL DEFAULT 'SUBMITTED',
  result_type ENUM('RETURN','REFUND','RETURN_AND_REFUND','NO_ACTION') NULL COMMENT '退货/退款/退货并退款/无退换退款',
  close_note VARCHAR(500) NULL COMMENT '无退换退款结案时备注原因',
  active_key VARCHAR(40) GENERATED ALWAYS AS (
    CASE WHEN status IN ('SUBMITTED','NEGOTIATING')
         THEN CONCAT(order_id, ':', product_id) ELSE NULL END) STORED,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  closed_at DATETIME(6) NULL,
  UNIQUE KEY uq_after_sales_active (active_key),
  KEY idx_after_sales_order (order_id, product_id),
  KEY idx_after_sales_customer (customer_id, status),
  CONSTRAINT fk_as_item FOREIGN KEY (order_id, product_id) REFERENCES customer_order_item(order_id, product_id),
  CONSTRAINT fk_as_customer FOREIGN KEY (customer_id) REFERENCES customer(id),
  CONSTRAINT ck_as_close CHECK (
    (status <> 'CLOSED' OR (result_type IS NOT NULL AND closed_at IS NOT NULL)))
) ENGINE=InnoDB COMMENT='商品级售后申请（按订单明细定位，未结案唯一）';

CREATE TABLE after_sales_image (
  id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  request_id BIGINT UNSIGNED NOT NULL,
  image_url VARCHAR(2048) NOT NULL COMMENT '图片引用（演示路径/URL，不存二进制）',
  sort_order TINYINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_as_image_order (request_id, sort_order),
  KEY idx_as_image_request (request_id),
  CONSTRAINT fk_as_image_request FOREIGN KEY (request_id) REFERENCES after_sales_request(id)
) ENGINE=InnoDB COMMENT='售后问题图片（一条申请多张）';

-- -----------------------------------------------------------------------------
-- 7. 触发器（CREATE TABLE LIKE 不复制触发器，按 B 的定义重建）
-- -----------------------------------------------------------------------------
DELIMITER $$
CREATE TRIGGER trg_product_zero_stock_offline
BEFORE UPDATE ON product
FOR EACH ROW
BEGIN
  IF NEW.stock = 0 AND NEW.status = 'ON_SALE' THEN
    SET NEW.status = 'OFF_SHELF';
  END IF;
END$$

CREATE TRIGGER trg_category_not_self
BEFORE UPDATE ON category
FOR EACH ROW
BEGIN
  IF NEW.parent_id IS NOT NULL AND NEW.parent_id = NEW.id THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Category cannot be its own parent';
  END IF;
END$$
DELIMITER ;

-- -----------------------------------------------------------------------------
-- 8. 视图：B 原视图重建 + C 业务联表
-- -----------------------------------------------------------------------------
CREATE VIEW v_cart_detail AS
SELECT c.customer_id, c.product_id, p.name, p.price, p.stock, c.quantity,
       p.image_url, p.status AS product_status
FROM cart_item c JOIN product p ON p.id = c.product_id;

CREATE VIEW v_order_detail AS
SELECT o.id AS order_id, o.customer_id, o.status, o.order_kind, o.payment_status,
       o.total_amount, o.pay_amount, o.created_at, o.buyer_name, o.buyer_phone,
       o.trade_location, o.receiver_name, o.receiver_phone, o.receiver_address,
       i.product_id, i.product_name, i.unit_price, i.quantity, i.paid_amount
FROM customer_order o JOIN customer_order_item i ON i.order_id = o.id;

CREATE VIEW v_shipment_tracking AS
SELECT o.id AS order_id, o.customer_id, s.carrier_code, s.carrier_name, s.tracking_no,
       s.shipped_at, t.node_code, t.node_desc, t.trace_time
FROM customer_order o
JOIN shipment s ON s.order_id = o.id
JOIN shipment_trace t ON t.shipment_id = s.id;

CREATE VIEW v_after_sales_detail AS
SELECT r.id AS request_id, r.order_id, r.product_id, r.customer_id, r.title,
       r.description, r.status, r.result_type, r.close_note, r.created_at, r.closed_at,
       i.product_name, i.unit_price, i.quantity, i.paid_amount,
       (SELECT GROUP_CONCAT(a.image_url ORDER BY a.sort_order SEPARATOR '|')
        FROM after_sales_image a WHERE a.request_id = r.id) AS image_urls
FROM after_sales_request r
JOIN customer_order_item i ON i.order_id = r.order_id AND i.product_id = r.product_id;

-- =============================================================================
-- 9. 存储过程
--    约定：过程自行管理事务，失败 SIGNAL SQLSTATE '45000'；不得在调用方事务中调用。
-- =============================================================================
DELIMITER $$

-- 9.1 沿用 B：商品上架 / 下架 / 加购 / 转收藏
CREATE PROCEDURE publish_product(IN p_product BIGINT UNSIGNED)
BEGIN
  DECLARE v_seller TINYINT UNSIGNED DEFAULT NULL;
  DECLARE v_status VARCHAR(20) DEFAULT NULL;
  DECLARE v_stock INT UNSIGNED DEFAULT 0;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  START TRANSACTION;
  SELECT id INTO v_seller FROM seller WHERE id = 1 FOR SHARE;
  IF v_seller IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Initialize seller first'; END IF;
  SELECT status, stock INTO v_status, v_stock FROM product WHERE id = p_product FOR UPDATE;
  IF v_status IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Product not exists'; END IF;
  IF v_status NOT IN ('DRAFT','OFF_SHELF') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Product cannot be published'; END IF;
  IF v_stock = 0 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Product stock is empty'; END IF;
  UPDATE product SET status = 'ON_SALE' WHERE id = p_product;
  COMMIT;
END$$

CREATE PROCEDURE withdraw_product(IN p_product BIGINT UNSIGNED)
BEGIN
  DECLARE v_status VARCHAR(20) DEFAULT NULL;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  START TRANSACTION;
  SELECT status INTO v_status FROM product WHERE id = p_product FOR UPDATE;
  IF v_status IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Product not exists'; END IF;
  IF v_status <> 'ON_SALE' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Only on-sale product can be withdrawn'; END IF;
  UPDATE product SET status = 'OFF_SHELF' WHERE id = p_product;
  COMMIT;
END$$

CREATE PROCEDURE merge_cart_item(
  IN p_customer BIGINT UNSIGNED, IN p_product BIGINT UNSIGNED, IN p_quantity INT UNSIGNED)
BEGIN
  DECLARE v_status VARCHAR(20) DEFAULT NULL;
  DECLARE v_stock INT UNSIGNED DEFAULT 0;
  DECLARE v_have INT UNSIGNED DEFAULT 0;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  IF p_quantity IS NULL OR p_quantity = 0 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Invalid quantity'; END IF;
  START TRANSACTION;
  SELECT status, stock INTO v_status, v_stock FROM product WHERE id = p_product FOR SHARE;
  IF v_status IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Product not exists'; END IF;
  IF v_status <> 'ON_SALE' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Product is not available'; END IF;
  SELECT quantity INTO v_have FROM cart_item WHERE customer_id = p_customer AND product_id = p_product FOR UPDATE;
  IF v_have IS NULL THEN SET v_have = 0; END IF;
  IF v_have + p_quantity > v_stock THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Insufficient stock'; END IF;
  IF v_have = 0 THEN
    INSERT INTO cart_item(customer_id, product_id, quantity) VALUES(p_customer, p_product, p_quantity);
  ELSE
    UPDATE cart_item SET quantity = quantity + p_quantity WHERE customer_id = p_customer AND product_id = p_product;
  END IF;
  COMMIT;
END$$

CREATE PROCEDURE cart_to_favorite(IN p_customer BIGINT UNSIGNED, IN p_product_ids JSON)
BEGIN
  DECLARE v_count INT DEFAULT 0;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  IF p_product_ids IS NULL OR JSON_LENGTH(p_product_ids) = 0 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'No product selected'; END IF;
  START TRANSACTION;
  INSERT IGNORE INTO favorite(customer_id, product_id)
  SELECT p_customer, jt.pid FROM JSON_TABLE(p_product_ids, '$[*]' COLUMNS(pid BIGINT PATH '$')) jt
  JOIN cart_item c ON c.product_id = jt.pid AND c.customer_id = p_customer;
  SET v_count = ROW_COUNT();
  DELETE c FROM cart_item c
  JOIN JSON_TABLE(p_product_ids, '$[*]' COLUMNS(pid BIGINT PATH '$')) jt ON jt.pid = c.product_id
  WHERE c.customer_id = p_customer;
  COMMIT;
  SELECT v_count AS favorite_added;
END$$

-- 9.2 地址簿：首条自动默认；设置默认时先把同客户其他地址清零；删默认后自动补选
CREATE PROCEDURE add_address(
  IN p_customer BIGINT UNSIGNED, IN p_name VARCHAR(50), IN p_phone VARCHAR(20), IN p_address VARCHAR(300))
BEGIN
  DECLARE v_count INT DEFAULT 0;
  DECLARE v_addr BIGINT UNSIGNED;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  IF p_name IS NULL OR p_phone IS NULL OR p_address IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Invalid address';
  END IF;
  START TRANSACTION;
  SELECT COUNT(*) INTO v_count FROM customer_address WHERE customer_id = p_customer;
  INSERT INTO customer_address(customer_id, receiver_name, receiver_phone, detail_address, is_default)
  VALUES(p_customer, p_name, p_phone, p_address, IF(v_count = 0, 1, 0));
  SET v_addr = LAST_INSERT_ID();
  COMMIT;
  SELECT v_addr AS address_id;
END$$

CREATE PROCEDURE set_default_address(IN p_customer BIGINT UNSIGNED, IN p_address BIGINT UNSIGNED)
BEGIN
  DECLARE v_owner BIGINT UNSIGNED DEFAULT NULL;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  START TRANSACTION;
  SELECT customer_id INTO v_owner FROM customer_address WHERE id = p_address FOR UPDATE;
  IF v_owner IS NULL OR v_owner <> p_customer THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Address not belongs to customer';
  END IF;
  UPDATE customer_address SET is_default = 0 WHERE customer_id = p_customer AND is_default = 1;
  UPDATE customer_address SET is_default = 1 WHERE id = p_address;
  COMMIT;
END$$

CREATE PROCEDURE delete_address(IN p_customer BIGINT UNSIGNED, IN p_address BIGINT UNSIGNED)
BEGIN
  DECLARE v_owner BIGINT UNSIGNED DEFAULT NULL;
  DECLARE v_was_default TINYINT DEFAULT 0;
  DECLARE v_left BIGINT UNSIGNED DEFAULT NULL;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  START TRANSACTION;
  SELECT customer_id, is_default INTO v_owner, v_was_default
  FROM customer_address WHERE id = p_address FOR UPDATE;
  IF v_owner IS NULL OR v_owner <> p_customer THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Address not belongs to customer';
  END IF;
  DELETE FROM customer_address WHERE id = p_address;
  IF v_was_default = 1 THEN
    SELECT id INTO v_left FROM customer_address WHERE customer_id = p_customer ORDER BY id LIMIT 1;
    IF v_left IS NOT NULL THEN
      UPDATE customer_address SET is_default = 1 WHERE id = v_left;
    END IF;
  END IF;
  COMMIT;
END$$

-- 9.3 需求 B 兼容下单（沿原流程，支付状态 NULL）
CREATE PROCEDURE place_order(IN p_customer BIGINT UNSIGNED, IN p_product_ids JSON)
BEGIN
  DECLARE v_name VARCHAR(50) DEFAULT NULL;
  DECLARE v_phone VARCHAR(20) DEFAULT NULL;
  DECLARE v_loc VARCHAR(200) DEFAULT NULL;
  DECLARE v_selected INT DEFAULT 0;
  DECLARE v_in_cart INT DEFAULT 0;
  DECLARE v_updated INT DEFAULT 0;
  DECLARE v_total DECIMAL(12,2) DEFAULT NULL;
  DECLARE v_order BIGINT UNSIGNED;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  IF p_product_ids IS NULL OR JSON_LENGTH(p_product_ids) = 0 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'No product selected'; END IF;
  START TRANSACTION;
  SELECT username, phone, default_location INTO v_name, v_phone, v_loc FROM customer WHERE id = p_customer FOR SHARE;
  IF v_name IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Customer not exists'; END IF;
  SET v_selected = JSON_LENGTH(p_product_ids);
  SELECT COUNT(*) INTO v_in_cart FROM JSON_TABLE(p_product_ids, '$[*]' COLUMNS(pid BIGINT PATH '$')) jt
  JOIN cart_item c ON c.product_id = jt.pid AND c.customer_id = p_customer;
  IF v_in_cart <> v_selected THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Selected products not in cart'; END IF;
  UPDATE product p JOIN cart_item c ON c.product_id = p.id AND c.customer_id = p_customer
  JOIN JSON_TABLE(p_product_ids, '$[*]' COLUMNS(pid BIGINT PATH '$')) jt ON jt.pid = p.id
  SET p.stock = p.stock - c.quantity WHERE p.status = 'ON_SALE' AND p.stock >= c.quantity;
  SET v_updated = ROW_COUNT();
  IF v_updated <> v_selected THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Insufficient stock or product off-sale'; END IF;
  SELECT SUM(p.price * c.quantity) INTO v_total FROM cart_item c JOIN product p ON p.id = c.product_id
  JOIN JSON_TABLE(p_product_ids, '$[*]' COLUMNS(pid BIGINT PATH '$')) jt ON jt.pid = c.product_id
  WHERE c.customer_id = p_customer;
  INSERT INTO customer_order(customer_id, order_kind, payment_status, status, total_amount, buyer_name, buyer_phone, trade_location)
  VALUES(p_customer, 'B', NULL, 'PLACED', v_total, v_name, v_phone, v_loc);
  SET v_order = LAST_INSERT_ID();
  INSERT INTO customer_order_item(order_id, product_id, product_name, unit_price, quantity, paid_amount)
  SELECT v_order, p.id, p.name, p.price, c.quantity, p.price * c.quantity
  FROM cart_item c JOIN product p ON p.id = c.product_id
  JOIN JSON_TABLE(p_product_ids, '$[*]' COLUMNS(pid BIGINT PATH '$')) jt ON jt.pid = c.product_id
  WHERE c.customer_id = p_customer;
  DELETE c FROM cart_item c
  JOIN JSON_TABLE(p_product_ids, '$[*]' COLUMNS(pid BIGINT PATH '$')) jt ON jt.pid = c.product_id
  WHERE c.customer_id = p_customer;
  INSERT INTO order_status_log(order_id, from_status, to_status, actor) VALUES(v_order, NULL, 'PLACED', 'CUSTOMER');
  COMMIT;
  SELECT v_order AS order_id;
END$$

-- 9.4 C 配送单下单：地址必须属于本人；保存地址快照；支付状态 PENDING_PAYMENT
CREATE PROCEDURE place_c_order(
  IN p_customer BIGINT UNSIGNED, IN p_product_ids JSON, IN p_address BIGINT UNSIGNED)
BEGIN
  DECLARE v_name VARCHAR(50) DEFAULT NULL;
  DECLARE v_phone VARCHAR(20) DEFAULT NULL;
  DECLARE v_loc VARCHAR(200) DEFAULT NULL;
  DECLARE v_rname VARCHAR(50) DEFAULT NULL;
  DECLARE v_rphone VARCHAR(20) DEFAULT NULL;
  DECLARE v_raddr VARCHAR(300) DEFAULT NULL;
  DECLARE v_selected INT DEFAULT 0;
  DECLARE v_in_cart INT DEFAULT 0;
  DECLARE v_updated INT DEFAULT 0;
  DECLARE v_total DECIMAL(12,2) DEFAULT NULL;
  DECLARE v_order BIGINT UNSIGNED;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  IF p_product_ids IS NULL OR JSON_LENGTH(p_product_ids) = 0 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'No product selected'; END IF;
  START TRANSACTION;
  SELECT username, phone, default_location INTO v_name, v_phone, v_loc FROM customer WHERE id = p_customer FOR SHARE;
  IF v_name IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Customer not exists'; END IF;
  SELECT receiver_name, receiver_phone, detail_address INTO v_rname, v_rphone, v_raddr
  FROM customer_address WHERE id = p_address AND customer_id = p_customer FOR SHARE;
  IF v_rname IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Address not belongs to customer'; END IF;
  SET v_selected = JSON_LENGTH(p_product_ids);
  SELECT COUNT(*) INTO v_in_cart FROM JSON_TABLE(p_product_ids, '$[*]' COLUMNS(pid BIGINT PATH '$')) jt
  JOIN cart_item c ON c.product_id = jt.pid AND c.customer_id = p_customer;
  IF v_in_cart <> v_selected THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Selected products not in cart'; END IF;
  UPDATE product p JOIN cart_item c ON c.product_id = p.id AND c.customer_id = p_customer
  JOIN JSON_TABLE(p_product_ids, '$[*]' COLUMNS(pid BIGINT PATH '$')) jt ON jt.pid = p.id
  SET p.stock = p.stock - c.quantity WHERE p.status = 'ON_SALE' AND p.stock >= c.quantity;
  SET v_updated = ROW_COUNT();
  IF v_updated <> v_selected THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Insufficient stock or product off-sale'; END IF;
  SELECT SUM(p.price * c.quantity) INTO v_total FROM cart_item c JOIN product p ON p.id = c.product_id
  JOIN JSON_TABLE(p_product_ids, '$[*]' COLUMNS(pid BIGINT PATH '$')) jt ON jt.pid = c.product_id
  WHERE c.customer_id = p_customer;
  INSERT INTO customer_order(customer_id, order_kind, payment_status, status, total_amount, pay_amount,
                             buyer_name, buyer_phone, trade_location, delivery_address_id,
                             receiver_name, receiver_phone, receiver_address)
  VALUES(p_customer, 'C', 'PENDING_PAYMENT', 'PLACED', v_total, v_total,
         v_name, v_phone, v_loc, p_address, v_rname, v_rphone, v_raddr);
  SET v_order = LAST_INSERT_ID();
  INSERT INTO customer_order_item(order_id, product_id, product_name, unit_price, quantity, paid_amount)
  SELECT v_order, p.id, p.name, p.price, c.quantity, p.price * c.quantity
  FROM cart_item c JOIN product p ON p.id = c.product_id
  JOIN JSON_TABLE(p_product_ids, '$[*]' COLUMNS(pid BIGINT PATH '$')) jt ON jt.pid = c.product_id
  WHERE c.customer_id = p_customer;
  DELETE c FROM cart_item c
  JOIN JSON_TABLE(p_product_ids, '$[*]' COLUMNS(pid BIGINT PATH '$')) jt ON jt.pid = c.product_id
  WHERE c.customer_id = p_customer;
  INSERT INTO order_status_log(order_id, from_status, to_status, actor) VALUES(v_order, NULL, 'PLACED', 'CUSTOMER');
  COMMIT;
  SELECT v_order AS order_id;
END$$

-- 9.5 模拟支付：同请求标识重复提交只落一次；同一订单至多一笔成功支付；
--     订单已取消时迟到的成功结果记录为 LATE_REJECTED，绝不改变订单终态。
CREATE PROCEDURE pay_order(
  IN p_order BIGINT UNSIGNED, IN p_channel ENUM('DEBIT_CARD','CREDIT_CARD','ALIPAY','WECHAT_PAY'),
  IN p_request_key VARCHAR(100), IN p_success TINYINT, IN p_amount DECIMAL(12,2))
BEGIN
  DECLARE v_kind VARCHAR(2) DEFAULT NULL;
  DECLARE v_status VARCHAR(20) DEFAULT NULL;
  DECLARE v_pay_status VARCHAR(20) DEFAULT NULL;
  DECLARE v_total DECIMAL(12,2) DEFAULT NULL;
  DECLARE v_attempt BIGINT UNSIGNED;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  IF p_request_key IS NULL OR p_success IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Invalid payment request';
  END IF;
  START TRANSACTION;
  SELECT order_kind, status, payment_status, total_amount INTO v_kind, v_status, v_pay_status, v_total
  FROM customer_order WHERE id = p_order FOR UPDATE;
  IF v_kind IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Order not exists'; END IF;
  IF v_kind <> 'C' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Payment only for C orders'; END IF;
  IF p_amount IS NULL OR p_amount <> v_total THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Payment amount mismatch'; END IF;
  IF v_status = 'CANCELLED' THEN
    INSERT INTO payment_attempt(order_id, channel, request_key, result, amount, fail_reason)
    VALUES(p_order, p_channel, p_request_key, 'LATE_REJECTED', p_amount, 'Order already cancelled');
    COMMIT;
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Order cancelled, late payment result ignored';
  END IF;
  IF p_success = 0 THEN
    INSERT INTO payment_attempt(order_id, channel, request_key, result, amount, fail_reason)
    VALUES(p_order, p_channel, p_request_key, 'FAILED', p_amount, 'Simulated failure');
    COMMIT;
    SELECT 0 AS paid, 'FAILED' AS payment_status;
  ELSE
    IF v_pay_status = 'PAID' THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Order already paid';
    END IF;
    INSERT INTO payment_attempt(order_id, channel, request_key, result, amount)
    VALUES(p_order, p_channel, p_request_key, 'SUCCESS', p_amount);
    SET v_attempt = LAST_INSERT_ID();
    INSERT INTO payment(order_id, channel, request_key, amount, transaction_no)
    VALUES(p_order, p_channel, p_request_key, p_amount, CONCAT('SIM', LPAD(v_attempt, 12, '0')));
    UPDATE customer_order SET payment_status = 'PAID', paid_at = CURRENT_TIMESTAMP(6) WHERE id = p_order;
    COMMIT;
    SELECT 1 AS paid, 'PAID' AS payment_status;
  END IF;
END$$

-- 9.6 推进状态：C 单在 PLACED→CONFIRMED 前必须已支付；其余同 B 逐级流转
CREATE PROCEDURE advance_order(
  IN p_order BIGINT UNSIGNED, IN p_target ENUM('CONFIRMED','PREPARED','SHIPPED','COMPLETED'))
BEGIN
  DECLARE v_status VARCHAR(20) DEFAULT NULL;
  DECLARE v_kind VARCHAR(2) DEFAULT NULL;
  DECLARE v_pay_status VARCHAR(20) DEFAULT NULL;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  START TRANSACTION;
  SELECT status, order_kind, payment_status INTO v_status, v_kind, v_pay_status
  FROM customer_order WHERE id = p_order FOR UPDATE;
  IF v_status IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Order not exists'; END IF;
  IF NOT ((v_status = 'PLACED' AND p_target = 'CONFIRMED')
       OR (v_status = 'CONFIRMED' AND p_target = 'PREPARED')
       OR (v_status = 'PREPARED' AND p_target = 'SHIPPED')
       OR (v_status = 'SHIPPED' AND p_target = 'COMPLETED')) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Illegal order status transition';
  END IF;
  IF v_kind = 'C' AND v_status = 'PLACED' AND p_target = 'CONFIRMED'
     AND v_pay_status <> 'PAID' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'C order must be paid before confirmation';
  END IF;
  UPDATE customer_order SET status = p_target WHERE id = p_order;
  INSERT INTO order_status_log(order_id, from_status, to_status, actor)
  VALUES(p_order, v_status, p_target, 'SELLER');
  COMMIT;
END$$

-- 9.7 取消订单：B 权限规则 + C 已支付单补记一次整单模拟退款；库存只回补一次
CREATE PROCEDURE cancel_order(
  IN p_order BIGINT UNSIGNED, IN p_actor ENUM('CUSTOMER','SELLER'), IN p_reason VARCHAR(500))
BEGIN
  DECLARE v_status VARCHAR(20) DEFAULT NULL;
  DECLARE v_kind VARCHAR(2) DEFAULT NULL;
  DECLARE v_pay_status VARCHAR(20) DEFAULT NULL;
  DECLARE v_total DECIMAL(12,2) DEFAULT NULL;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  START TRANSACTION;
  SELECT status, order_kind, payment_status, total_amount INTO v_status, v_kind, v_pay_status, v_total
  FROM customer_order WHERE id = p_order FOR UPDATE;
  IF v_status IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Order not exists'; END IF;
  IF v_status = 'CANCELLED' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Order already cancelled'; END IF;
  IF v_status = 'COMPLETED' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Completed order cannot be cancelled'; END IF;
  IF p_actor = 'CUSTOMER' AND v_status = 'SHIPPED' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Customer cannot cancel after shipping';
  END IF;
  UPDATE product p JOIN customer_order_item i ON i.product_id = p.id AND i.order_id = p_order
  SET p.stock = p.stock + i.quantity;
  UPDATE product p JOIN customer_order_item i ON i.product_id = p.id AND i.order_id = p_order
  SET p.status = 'ON_SALE' WHERE p.status = 'OFF_SHELF' AND p.stock > 0;
  UPDATE customer_order SET status = 'CANCELLED', cancelled_at = CURRENT_TIMESTAMP(6),
         cancel_actor = p_actor, cancel_reason = p_reason WHERE id = p_order;
  INSERT INTO order_status_log(order_id, from_status, to_status, actor)
  VALUES(p_order, v_status, 'CANCELLED', p_actor);
  IF v_kind = 'C' AND v_pay_status = 'PAID' THEN
    INSERT INTO refund(order_id, scope, ref_id, amount, reason)
    VALUES(p_order, 'ORDER_CANCEL', NULL, v_total, CONCAT('C order cancelled: ', COALESCE(p_reason, '')));
  END IF;
  COMMIT;
END$$

-- 9.8 发货：已支付且备货完成；运单写入、首条轨迹、订单进入 SHIPPED 同一事务
CREATE PROCEDURE ship_order(
  IN p_order BIGINT UNSIGNED, IN p_carrier_code VARCHAR(20), IN p_tracking_no VARCHAR(50))
BEGIN
  DECLARE v_kind VARCHAR(2) DEFAULT NULL;
  DECLARE v_status VARCHAR(20) DEFAULT NULL;
  DECLARE v_pay_status VARCHAR(20) DEFAULT NULL;
  DECLARE v_carrier_name VARCHAR(50) DEFAULT NULL;
  DECLARE v_shipment BIGINT UNSIGNED;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  IF p_carrier_code IS NULL OR p_tracking_no IS NULL OR p_tracking_no = '' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Carrier and tracking number required';
  END IF;
  START TRANSACTION;
  SELECT order_kind, status, payment_status INTO v_kind, v_status, v_pay_status
  FROM customer_order WHERE id = p_order FOR UPDATE;
  IF v_kind IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Order not exists'; END IF;
  IF v_kind <> 'C' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Shipping only for C orders'; END IF;
  IF v_pay_status <> 'PAID' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Order not paid'; END IF;
  IF v_status <> 'PREPARED' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Order not prepared'; END IF;
  SELECT CASE p_carrier_code WHEN 'SF' THEN '顺丰速运' WHEN 'JD' THEN '京东物流' ELSE p_carrier_code END
  INTO v_carrier_name;
  INSERT INTO shipment(order_id, carrier_code, carrier_name, tracking_no)
  VALUES(p_order, p_carrier_code, v_carrier_name, p_tracking_no);
  SET v_shipment = LAST_INSERT_ID();
  INSERT INTO shipment_trace(shipment_id, node_code, node_desc)
  VALUES(v_shipment, 'ACCEPTED', CONCAT(v_carrier_name, ' 已揽收'));
  UPDATE customer_order SET status = 'SHIPPED' WHERE id = p_order;
  INSERT INTO order_status_log(order_id, from_status, to_status, actor)
  VALUES(p_order, 'PREPARED', 'SHIPPED', 'SELLER');
  COMMIT;
  SELECT v_shipment AS shipment_id;
END$$

CREATE PROCEDURE add_shipment_trace(IN p_shipment BIGINT UNSIGNED, IN p_node ENUM('ACCEPTED','IN_TRANSIT','DELIVERED'), IN p_desc VARCHAR(200))
BEGIN
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  START TRANSACTION;
  INSERT INTO shipment_trace(shipment_id, node_code, node_desc) VALUES(p_shipment, p_node, p_desc);
  COMMIT;
END$$

-- 9.9 售后：仅已完成 C 订单的明细可申请；同一明细未结案唯一由生成列唯一索引保证
CREATE PROCEDURE apply_after_sales(
  IN p_order BIGINT UNSIGNED, IN p_product BIGINT UNSIGNED, IN p_customer BIGINT UNSIGNED,
  IN p_title VARCHAR(100), IN p_description TEXT)
BEGIN
  DECLARE v_status VARCHAR(20) DEFAULT NULL;
  DECLARE v_kind VARCHAR(2) DEFAULT NULL;
  DECLARE v_owner BIGINT UNSIGNED DEFAULT NULL;
  DECLARE v_open INT DEFAULT 0;
  DECLARE v_request BIGINT UNSIGNED;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  IF p_title IS NULL OR p_description IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Title and description required';
  END IF;
  START TRANSACTION;
  SELECT status, order_kind, customer_id INTO v_status, v_kind, v_owner
  FROM customer_order WHERE id = p_order FOR SHARE;
  IF v_status IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Order not exists'; END IF;
  IF v_kind <> 'C' OR v_status <> 'COMPLETED' THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'After-sales only for completed C orders';
  END IF;
  IF v_owner <> p_customer THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Order not belongs to customer'; END IF;
  SELECT COUNT(*) INTO v_open FROM customer_order_item i WHERE i.order_id = p_order AND i.product_id = p_product;
  IF v_open = 0 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Order item not exists'; END IF;
  SELECT COUNT(*) INTO v_open FROM after_sales_request
  WHERE order_id = p_order AND product_id = p_product AND status IN ('SUBMITTED','NEGOTIATING');
  IF v_open > 0 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Open after-sales request exists'; END IF;
  INSERT INTO after_sales_request(order_id, product_id, customer_id, title, description)
  VALUES(p_order, p_product, p_customer, p_title, p_description);
  SET v_request = LAST_INSERT_ID();
  COMMIT;
  SELECT v_request AS request_id;
END$$

-- 9.10 售后结案：状态按 SUBMITTED→NEGOTIATING→CLOSED 推进；
--      涉及退款时校验「该明细累计退款 <= 明细实付」，并写独立模拟退款记录。
CREATE PROCEDURE resolve_after_sales(
  IN p_request BIGINT UNSIGNED, IN p_target ENUM('NEGOTIATING','CLOSED'),
  IN p_result ENUM('RETURN','REFUND','RETURN_AND_REFUND','NO_ACTION'),
  IN p_amount DECIMAL(12,2), IN p_note VARCHAR(500))
BEGIN
  DECLARE v_status VARCHAR(20) DEFAULT NULL;
  DECLARE v_order BIGINT UNSIGNED DEFAULT NULL;
  DECLARE v_product BIGINT UNSIGNED DEFAULT NULL;
  DECLARE v_paid DECIMAL(12,2) DEFAULT NULL;
  DECLARE v_refunded DECIMAL(12,2) DEFAULT 0;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;
  IF p_target = 'CLOSED' AND p_result IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Result type required when closing';
  END IF;
  START TRANSACTION;
  SELECT status, order_id, product_id INTO v_status, v_order, v_product
  FROM after_sales_request WHERE id = p_request FOR UPDATE;
  IF v_status IS NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'After-sales request not exists'; END IF;
  IF NOT ((v_status = 'SUBMITTED' AND p_target = 'NEGOTIATING')
       OR (v_status IN ('SUBMITTED','NEGOTIATING') AND p_target = 'CLOSED')) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Illegal after-sales status transition';
  END IF;
  IF p_target = 'CLOSED' THEN
    SELECT paid_amount INTO v_paid FROM customer_order_item
    WHERE order_id = v_order AND product_id = v_product;
    SELECT COALESCE(SUM(amount), 0) INTO v_refunded FROM refund
    WHERE scope = 'AFTER_SALES' AND ref_id = p_request;
    IF p_result IN ('REFUND','RETURN_AND_REFUND') THEN
      IF p_amount IS NULL OR p_amount <= 0 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Invalid refund amount'; END IF;
      IF v_refunded + p_amount > v_paid THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Refund exceeds item paid amount';
      END IF;
      INSERT INTO refund(order_id, scope, ref_id, amount, reason)
      VALUES(v_order, 'AFTER_SALES', p_request, p_amount, COALESCE(p_note, p_result));
    END IF;
    UPDATE after_sales_request
    SET status = 'CLOSED', result_type = p_result, close_note = p_note, closed_at = CURRENT_TIMESTAMP(6)
    WHERE id = p_request;
  ELSE
    UPDATE after_sales_request SET status = 'NEGOTIATING' WHERE id = p_request;
  END IF;
  COMMIT;
END$$

DELIMITER ;
