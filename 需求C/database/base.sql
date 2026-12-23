-- 从需求 B 的 10 张基础表、触发器和联调字段初始化独立的 C 库。
SET NAMES utf8mb4;
CREATE TABLE seller (
  id TINYINT UNSIGNED PRIMARY KEY,
  username VARCHAR(50) NOT NULL UNIQUE,
  password_hash VARCHAR(255) NOT NULL COMMENT '应用生成 BCrypt/Argon2 哈希，不存明文',
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  CONSTRAINT ck_single_seller CHECK (id = 1)
) ENGINE=InnoDB COMMENT='唯一卖家账号';

-- -----------------------------------------------------------------------------
-- 2. 商品分类（二级）
--    parent_id 为 NULL 表示一级分类；二级分类指向一级。
--    parent_key 生成列把 NULL 转为 0，使同名分类在「同层级」内唯一。
-- -----------------------------------------------------------------------------
CREATE TABLE category (
  id INT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  parent_id INT UNSIGNED NULL COMMENT 'NULL=一级分类，否则为一级分类 id',
  name VARCHAR(50) NOT NULL,
  sort_order SMALLINT NOT NULL DEFAULT 0,
  parent_key INT UNSIGNED GENERATED ALWAYS AS (COALESCE(parent_id, 0)) STORED,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_category_sibling (parent_key, name),
  KEY idx_category_parent (parent_id, sort_order),
  CONSTRAINT fk_category_parent FOREIGN KEY (parent_id) REFERENCES category(id)
) ENGINE=InnoDB COMMENT='商品分类，最多两级（自引用由 trg_category_not_self 触发器拦截）';

-- -----------------------------------------------------------------------------
-- 3. 商品
--    多商品在售；库存为 0 时由触发器自动转为 OFF_SHELF。
--    description 使用 MEDIUMTEXT 以容纳富媒体（HTML）描述。
-- -----------------------------------------------------------------------------
CREATE TABLE product (
  id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  seller_id TINYINT UNSIGNED NOT NULL DEFAULT 1,
  category_id INT UNSIGNED NULL,
  name VARCHAR(100) NOT NULL,
  description MEDIUMTEXT NOT NULL COMMENT '支持富媒体描述（HTML 片段）',
  image_url VARCHAR(2048) NOT NULL COMMENT '主图地址，多图见 product_image',
  price DECIMAL(10,2) NOT NULL,
  stock INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '库存数量，0 自动下架',
  status ENUM('DRAFT','ON_SALE','OFF_SHELF','SOLD') NOT NULL DEFAULT 'DRAFT',
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  KEY idx_product_status (status, created_at),
  KEY idx_product_category (category_id, status),
  KEY idx_product_name (name),
  FULLTEXT KEY ft_product_search (name, description) WITH PARSER ngram COMMENT '中文全文检索',
  CONSTRAINT fk_product_seller FOREIGN KEY (seller_id) REFERENCES seller(id),
  CONSTRAINT fk_product_category FOREIGN KEY (category_id) REFERENCES category(id),
  CONSTRAINT ck_product_price CHECK (price > 0)
) ENGINE=InnoDB COMMENT='商品（多件在售、带库存与分类）';

-- -----------------------------------------------------------------------------
-- 4. 商品图片（多图，按顺序展示）
-- -----------------------------------------------------------------------------
CREATE TABLE product_image (
  id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  product_id BIGINT UNSIGNED NOT NULL,
  url VARCHAR(2048) NOT NULL,
  sort_order TINYINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_image_order (product_id, sort_order),
  KEY idx_image_product (product_id),
  CONSTRAINT fk_image_product FOREIGN KEY (product_id) REFERENCES product(id)
) ENGINE=InnoDB COMMENT='商品多图';

-- -----------------------------------------------------------------------------
-- 5. 客户（挑战需求 A.2：自由注册）
-- -----------------------------------------------------------------------------
CREATE TABLE customer (
  id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  username VARCHAR(50) NOT NULL,
  password_hash VARCHAR(255) NOT NULL COMMENT 'BCrypt/Argon2 哈希',
  phone VARCHAR(20) NOT NULL,
  default_location VARCHAR(200) NOT NULL COMMENT '默认交易地点',
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_customer_username (username),
  KEY idx_customer_phone (phone)
) ENGINE=InnoDB COMMENT='注册客户';

-- -----------------------------------------------------------------------------
-- 6. 商品收藏（需求 B.2.1）
-- -----------------------------------------------------------------------------
CREATE TABLE favorite (
  customer_id BIGINT UNSIGNED NOT NULL,
  product_id BIGINT UNSIGNED NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (customer_id, product_id),
  KEY idx_favorite_product (product_id),
  CONSTRAINT fk_favorite_customer FOREIGN KEY (customer_id) REFERENCES customer(id),
  CONSTRAINT fk_favorite_product FOREIGN KEY (product_id) REFERENCES product(id)
) ENGINE=InnoDB COMMENT='客户收藏商品';

-- -----------------------------------------------------------------------------
-- 7. 购物车（需求 B.2.2）
--    同一客户同一商品只保留一行，数量为累计值。
-- -----------------------------------------------------------------------------
CREATE TABLE cart_item (
  customer_id BIGINT UNSIGNED NOT NULL,
  product_id BIGINT UNSIGNED NOT NULL,
  quantity INT UNSIGNED NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (customer_id, product_id),
  KEY idx_cart_product (product_id),
  CONSTRAINT fk_cart_customer FOREIGN KEY (customer_id) REFERENCES customer(id),
  CONSTRAINT fk_cart_product FOREIGN KEY (product_id) REFERENCES product(id),
  CONSTRAINT ck_cart_quantity CHECK (quantity > 0 AND quantity <= 999)
) ENGINE=InnoDB COMMENT='购物车条目';

-- -----------------------------------------------------------------------------
-- 8. 订单主表（需求 B.1）
--    状态：PLACED 客户下单 → CONFIRMED 商家确认 → PREPARED 备货完成
--          → SHIPPED 开始发货 → COMPLETED 交易完成；CANCELLED 已取消。
--    取消规则（数据库层强制）：
--      客户：SHIPPED 之前可取消（PLACED/CONFIRMED/PREPARED）
--      商家：COMPLETED 之前可取消（PLACED/CONFIRMED/PREPARED/SHIPPED）
--    下单时保存客户与交易地点快照，避免后续资料变更影响历史订单。
-- -----------------------------------------------------------------------------
CREATE TABLE customer_order (
  id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  customer_id BIGINT UNSIGNED NOT NULL,
  status ENUM('PLACED','CONFIRMED','PREPARED','SHIPPED','COMPLETED','CANCELLED') NOT NULL DEFAULT 'PLACED',
  total_amount DECIMAL(12,2) NOT NULL COMMENT '下单时明细金额合计',
  buyer_name VARCHAR(50) NOT NULL COMMENT '下单人快照',
  buyer_phone VARCHAR(20) NOT NULL COMMENT '联系电话快照',
  trade_location VARCHAR(200) NOT NULL COMMENT '交易地点快照',
  cancel_actor ENUM('CUSTOMER','SELLER') NULL COMMENT '取消方',
  cancel_reason VARCHAR(500) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  cancelled_at DATETIME(6) NULL,
  KEY idx_order_customer (customer_id, status, created_at),
  KEY idx_order_status (status, created_at),
  CONSTRAINT fk_order_customer FOREIGN KEY (customer_id) REFERENCES customer(id),
  CONSTRAINT ck_order_total CHECK (total_amount > 0),
  CONSTRAINT ck_order_cancel CHECK (
    (status = 'CANCELLED' AND cancelled_at IS NOT NULL AND cancel_actor IS NOT NULL)
    OR (status <> 'CANCELLED' AND cancelled_at IS NULL AND cancel_actor IS NULL))
) ENGINE=InnoDB COMMENT='订单（五状态 + 取消）';

-- -----------------------------------------------------------------------------
-- 9. 订单明细（下单时的名称与单价快照）
-- -----------------------------------------------------------------------------
CREATE TABLE customer_order_item (
  order_id BIGINT UNSIGNED NOT NULL,
  product_id BIGINT UNSIGNED NOT NULL,
  product_name VARCHAR(100) NOT NULL COMMENT '下单时商品名称快照',
  unit_price DECIMAL(10,2) NOT NULL COMMENT '下单时单价快照',
  quantity INT UNSIGNED NOT NULL,
  PRIMARY KEY (order_id, product_id),
  KEY idx_item_product (product_id),
  CONSTRAINT fk_item_order FOREIGN KEY (order_id) REFERENCES customer_order(id),
  CONSTRAINT fk_item_product FOREIGN KEY (product_id) REFERENCES product(id),
  CONSTRAINT ck_item_price CHECK (unit_price > 0),
  CONSTRAINT ck_item_quantity CHECK (quantity > 0)
) ENGINE=InnoDB COMMENT='订单明细';

-- -----------------------------------------------------------------------------
-- 10. 订单状态流水（审计与追溯）
-- -----------------------------------------------------------------------------
CREATE TABLE order_status_log (
  id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
  order_id BIGINT UNSIGNED NOT NULL,
  from_status ENUM('PLACED','CONFIRMED','PREPARED','SHIPPED','COMPLETED','CANCELLED') NULL COMMENT '首条为 NULL',
  to_status ENUM('PLACED','CONFIRMED','PREPARED','SHIPPED','COMPLETED','CANCELLED') NOT NULL,
  actor ENUM('CUSTOMER','SELLER','SYSTEM') NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  KEY idx_log_order (order_id, created_at),
  CONSTRAINT fk_log_order FOREIGN KEY (order_id) REFERENCES customer_order(id)
) ENGINE=InnoDB COMMENT='订单状态变更流水';

-- -----------------------------------------------------------------------------
-- 11. 触发器
--     11.1 库存为 0 自动下架（挑战需求 A.1.3）
--     11.2 分类不允许把自己设为上级（CHECK 约束不能引用自增列，改用触发器）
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


ALTER TABLE product
  ADD COLUMN sales INT UNSIGNED NOT NULL DEFAULT 0,
  ADD COLUMN off_shelf_reason ENUM('SOLD_OUT', 'MANUAL') NULL;

ALTER TABLE customer_order_item
  ADD COLUMN image_url VARCHAR(2048) NULL COMMENT '下单时的封面快照';

-- 原库没有记录下架原因。已有下架商品继续保持下架，后续可由商家手动上架。
UPDATE product SET off_shelf_reason = 'MANUAL' WHERE status = 'OFF_SHELF';

-- 根据仍有效的历史订单恢复销量。取消订单不计入销量。
UPDATE product p
JOIN (
  SELECT i.product_id, SUM(i.quantity) AS quantity
  FROM customer_order_item i JOIN customer_order o ON o.id = i.order_id
  WHERE o.status <> 'CANCELLED'
  GROUP BY i.product_id
) history ON history.product_id = p.id
SET p.sales = history.quantity;
