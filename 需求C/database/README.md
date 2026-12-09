# 需求 C · 数据库设计说明

**第 10 组 · 朱江（数据库与测试数据）**
**日期：2026-12-09**

## 1. 范围

需求 C 以需求 B 的实现为基线，加入在线支付、快递配送和商品级售后。本方案负责其中的数据层：

| 需求 | 内容 | 对应实现 |
|---|---|---|
| C.1 在线支付 | 四渠道模拟支付、待支付/已支付、失败重试、同一订单至多一次成功、取消退款 | `payment`、`payment_attempt`、`refund`、`pay_order`、`cancel_order` |
| C.2 配送与物流 | 地址簿与默认地址、地址快照、发货与运单、物流轨迹 | `customer_address`、`shipment`、`shipment_trace`、`ship_order` |
| C.3 商品级售后 | 按明细申请、多图、协商/结案、退款上限 | `after_sales_request`、`after_sales_image`、`resolve_after_sales` |
| B 回归 | 旧 B 订单原流程、购物车/收藏/取消回补 | 兼容单 `order_kind='B'`，B 过程原样保留 |

## 2. 文件与执行顺序

| 文件 | 说明 |
|---|---|
| `schema-c.sql` | 建库与增量升级：克隆 B 库 10 张基础表 → ALTER 订单/明细 → 新建 8 张 C 表 → 视图/触发器/16 个存储过程 |
| `verify-c.sql` | 正向验收：地址 → C 下单 → 支付失败重试 → 支付成功 → 确认/备货/发货+轨迹 → 完成 → 售后申请/结案退款 → 已支付取消退款 → B 回归 |
| `verify-c-negative.sql` | 负向用例：13 条拦截规则（待支付确认、幂等重复、重复支付、迟到支付、重复取消、缺运单、未备货发货、未完成售后、重复未结案、超额退款、非法跳转、他人地址、他人订单） |

执行顺序（可重复初始化）：

```bash
# 1. 准备 B 基线（若尚未建库）
mysql -u root -p < 需求B/database/schema-b.sql
mysql -u root -p --default-character-set=utf8mb4 < 需求B/database/verify-b.sql

# 2. 克隆并升级到 C（独立库 shop_req_c，不修改 B 库）
mysql -u root -p --default-character-set=utf8mb4 < 需求C/database/schema-c.sql

# 3. 验收
mysql -u root -p --default-character-set=utf8mb4 -t < 需求C/database/verify-c.sql
mysql -u root -p --default-character-set=utf8mb4 --force < 需求C/database/verify-c-negative.sql
```

`schema-c.sql` 每次执行会重建 C 库的 18 张表并从 B 库重新克隆基础数据，因此可反复执行；B 库 `shop_req_b` 只读不写，B 的验收结果不受影响。若在已有 B 库副本上做原地升级，只需执行 `schema-c.sql` 中「ALTER 订单/明细 + 新建 8 表 + 过程」三段，跳过克隆段。

## 3. 表结构

### 3.1 新增表（8 张）

| 表 | 用途 | 关键约束 |
|---|---|---|
| `customer_address` | 买家地址簿 | `default_key` 生成列 + 唯一索引，同一客户默认地址唯一 |
| `payment_attempt` | 支付尝试（成功/失败/迟到被拒） | `(order_id, request_key)` 唯一，同请求标识重复提交只落一行 |
| `payment` | 成功支付记录 | `order_id` 唯一，同一订单至多一笔成功支付 |
| `refund` | 模拟退款（整单取消 / 售后明细） | `dedup_key` 生成列唯一，取消只退一次、售后单退款不重复 |
| `shipment` | 运单 | `order_id` 唯一，一单一运单；与订单 `SHIPPED` 同事务写入 |
| `shipment_trace` | 物流轨迹（已揽收/运输中/已签收） | `(shipment_id, node_code)` 唯一 |
| `after_sales_request` | 商品级售后申请 | `active_key` 生成列唯一，同一明细未结案申请唯一 |
| `after_sales_image` | 售后问题图片 | `(request_id, sort_order)` 唯一 |

### 3.2 既有表增量

| 表 | 新增字段 | 说明 |
|---|---|---|
| `customer_order` | `order_kind`、`payment_status`、`pay_amount`、`delivery_address_id`、`receiver_name`、`receiver_phone`、`receiver_address`、`paid_at` | B 兼容单支付状态为 NULL；C 单必须非空（CHECK `ck_order_kind_payment`） |
| `customer_order_item` | `paid_amount` | 明细实付，售后退款累计上限基准；B 历史单迁移时按 `unit_price * quantity` 回填 |

## 4. E-R 关系

```mermaid
erDiagram
    customer ||--o{ customer_address : owns
    customer_order ||--o| payment : "至多一笔成功"
    customer_order ||--o{ payment_attempt : attempts
    customer_order ||--o{ refund : refunds
    customer_order ||--o| shipment : ships
    shipment ||--o{ shipment_trace : traces
    customer_order_item ||--o{ after_sales_request : "售后按明细"
    after_sales_request ||--o{ after_sales_image : images
```

## 5. 状态与业务规则

### 5.1 支付

```
PENDING_PAYMENT --支付成功--> PAID
PENDING_PAYMENT --取消订单--> 订单 CANCELLED（无退款）
PAID --取消订单--> 订单 CANCELLED + refund(ORDER_CANCEL, 整单一次)
```

- 支付金额必须等于订单 `total_amount`，否则 `Payment amount mismatch`；
- 相同 `request_key` 重复提交：唯一键拦截（`Duplicate entry`），不产生第二行；
- 换渠道独立重放成功结果：`Order already paid`，只保留一笔成功支付；
- 待支付订单取消后迟到的成功结果：写 `payment_attempt(result='LATE_REJECTED')` 并报 `Order cancelled, late payment result ignored`，订单终态不变；
- C 单在 `PLACED → CONFIRMED` 前必须 `payment_status='PAID'`（`C order must be paid before confirmation`）；B 兼容单不受影响。

### 5.2 配送

- 下单保存收件人、电话、详细地址快照（`receiver_*`），后续改地址簿不影响历史订单；
- 发货条件：C 单 + 已支付 + `PREPARED`，承运商与运单号必填；运单、首条轨迹（已揽收）与订单进入 `SHIPPED` 在同一事务完成；
- 轨迹节点枚举 `ACCEPTED / IN_TRANSIT / DELIVERED`，同节点不重复；签收轨迹与订单 `COMPLETED` 分别维护。

### 5.3 售后

```
SUBMITTED --商家标记协商--> NEGOTIATING --结案--> CLOSED
SUBMITTED ------------------结案--------------> CLOSED
```

- 仅 `order_kind='C'` 且 `COMPLETED` 的订单可申请，按明细 `(order_id, product_id)` 定位，多商品订单可分别申请；
- 同一明细同一时间只允许一个未结案申请（生成列唯一索引）；
- 结果类型：`RETURN`（退货）、`REFUND`（退款）、`RETURN_AND_REFUND`（退货并退款）、`NO_ACTION`（无退换退款结案，备注原因）；
- 涉及退款时写 `refund(scope='AFTER_SALES', ref_id=售后单)`，累计退款不得超过该明细 `paid_amount`；售后结案不改变订单 `COMPLETED` 状态。

## 6. 存储过程（16 个）

| 分组 | 过程 | 说明 |
|---|---|---|
| B 沿用 | `publish_product`、`withdraw_product`、`merge_cart_item`、`cart_to_favorite` | 与 B 一致 |
| B 兼容 | `place_order` | B 单：`order_kind='B'`、支付状态 NULL |
| 地址 | `add_address`、`set_default_address`、`delete_address` | 首条自动默认；设置默认先清零；删默认后自动补选 |
| C 下单 | `place_c_order` | 地址归属校验 + 快照 + 待支付状态 |
| 支付 | `pay_order` | 幂等、金额校验、迟到结果拒绝 |
| 履约 | `advance_order`（升级）、`cancel_order`（升级）、`ship_order`、`add_shipment_trace` | 付款校验、整单退款、发货同事务 |
| 售后 | `apply_after_sales`、`resolve_after_sales` | 未结案唯一、退款上限、状态机 |

约定：过程自行管理事务，失败统一 `SIGNAL SQLSTATE '45000'`（幂等重复为 1062），应用层映射中文提示；不得在调用方已开启的事务中调用。

## 7. 与接口契约的字段对应

| 接口/字段（杨接乔契约） | 数据库来源 |
|---|---|
| 地址：`addressId`、收件信息、`isDefault` | `customer_address` |
| 地址：设置默认 | `set_default_address`（并发下仍唯一） |
| 下单：`deliveryAddressId` | `place_c_order` 入参；快照写入 `receiver_*` |
| 订单：`paymentStatus`、地址快照 | `customer_order.payment_status`、`receiver_*` |
| 支付：`channel`、`requestKey` | `payment_attempt` / `payment` |
| 支付结果 | `payment_attempt.result`（SUCCESS/FAILED/LATE_REJECTED） |
| 取消：模拟退款摘要 | `refund`（scope=ORDER_CANCEL，一单一条） |
| 发货：`carrierCode`、`trackingNo` | `shipment`；轨迹见 `v_shipment_tracking` |
| 售后：`title`、`description`、图片 | `after_sales_request`、`after_sales_image`（存路径不存二进制） |
| 售后：状态与结果 | `status`、`result_type`、`close_note`、`refund` |

状态枚举与 B 一致：`PLACED / CONFIRMED / PREPARED / SHIPPED / COMPLETED / CANCELLED`；支付状态 `PENDING_PAYMENT / PAID`。

## 8. 验收记录

环境：MySQL 8.0.46 / InnoDB / utf8mb4。

### 8.1 正向流程（`verify-c.sql`，0 报错）

| 步骤 | 结果 |
|---|---|
| 建库与对象 | 18 表、4 视图、2 触发器、16 存储过程全部创建成功 |
| 地址簿 | 新增两条地址，首条默认；切换默认正确；用非默认地址下单成功 |
| C 下单 | 订单 `10037.90`（手机 ×2 + 小说 ×1），`PENDING_PAYMENT`，地址快照与明细实付正确 |
| 支付 | 支付宝失败一次（记录 FAILED），微信支付成功（`PAID` + 流水号） |
| 履约 | 确认 → 备货 → 顺丰发货（运单 + 已揽收）→ 运输中 → 已签收 → 完成 |
| 售后 | 仅对小说申请，两张图片落库；协商中 → 退货并退款 39.90；订单仍 `COMPLETED` |
| 已支付取消 | 退款 299.00 一条，库存回补，订单 `CANCELLED` |
| B 回归 | B 兼容单下单、确认、商家取消、库存回补、转收藏均正常，无退款记录 |
| 汇总 | 3 单（2 C + 1 B）、2 笔支付、2 笔退款、1 售后、1 运单、10 条流水、0 负库存 |

### 8.2 负向用例（13/13 被拦截）

| 编号 | 场景 | 数据库返回 |
|---|---|---|
| N1 | 待支付 C 单确认 | `C order must be paid before confirmation` |
| N2 | 相同请求标识重复提交 | `Duplicate entry ... uq_pay_request`（1062） |
| N3 | 同一订单换渠道重复支付成功 | `Order already paid` |
| N4 | 待支付取消后迟到的成功结果 | `Order cancelled, late payment result ignored` |
| N5 | 重复取消 | `Order already cancelled` |
| N6 | 缺运单号发货 | `Carrier and tracking number required` |
| N7 | 未备货完成发货 | `Order not prepared` |
| N8 | 未完成订单申请售后 | `After-sales only for completed C orders` |
| N9 | 同一明细重复未结案申请 | `Open after-sales request exists` |
| N10 | 退款超过明细实付 | `Refund exceeds item paid amount` |
| N11 | 他人地址下单 | `Address not belongs to customer` |
| N12 | 他人订单申请售后 | `Order not belongs to customer` |
| N13 | 售后终态再次推进 | `Illegal after-sales status transition` |

### 8.3 并发验证

| 场景 | 结果 |
|---|---|
| 同一客户两个地址并发设默认 | 两次调用均返回成功，最终默认地址数 = 1（唯一索引兜底） |
| 同一订单两笔并发支付（不同请求标识） | 恰好 1 笔成功，另 1 笔 `Order already paid`，支付记录数 = 1 |

## 9. 已知限制与后续计划

1. 售后图片只存路径/URL，不存二进制；图片类型、大小与访问授权由后端（杨接乔）校验；
2. 买家/商家资源归属在过程内做了地址与订单属主校验，接口层仍需 JWT 与角色校验（孙俊杰统一 `allowedActions`）；
3. 物流轨迹为模拟数据，正式接入需承运商授权与回调验签；
4. 支付为本地模拟，真实接入需按渠道走托管收银与异步通知核验；
5. 退货运费、部分退款、售后撤销等扩展需求未纳入本轮范围。
