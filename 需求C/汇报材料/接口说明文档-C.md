# 挑战需求 C · 后端接口契约与交付说明

《软件工程实践》第 10 组 · 第四迭代
后端开发（杨）：地址、支付模拟、发货与物流查询、商品级售后及模拟退款

> 本文档先给出接口契约（请求 / 响应 / 错误示例），再说明可运行服务的启动方式。
> 支付、退款、物流均为课程演示用的本地模拟，不接真实收单与承运商，不发生真实扣款。

---

## 1. 交付范围

| 能力 | 本轮实现 |
| --- | --- |
| C.1 在线支付 | 银行卡、信用卡、支付宝、微信四种渠道；待支付 / 已支付；失败重试；成功支付至多一笔；已支付订单取消触发整单模拟退款 |
| C.2 配送与物流 | 多地址簿与默认地址；下单地址快照；商家录入承运商与运单号发货；买家查询模拟轨迹 |
| C.3 商品级售后 | 按商品明细提交标题、描述、多张图片；商家登记协商与结案结果；按明细实付校验累计退款上限 |
| 兼容 | 迁移前 B 订单与兼容入口创建的 B 订单保持原流程，`paymentStatus` 为 `null` |

**交付物**

| 文件 | 说明 |
| --- | --- |
| `src/main/java` | C 迭代后端源码（标准 Maven 结构） |
| `database/c_test_schema.sql` | C 测试库增量脚本，供联调拉起环境；正式库结构由数据库负责人维护 |
| `接口说明文档-C.md` | 本文档 |

**启动方式**

```powershell
mvn -B -DskipTests package
# 联调 C 测试库（默认 8080，可用环境变量覆盖）
$env:DB_NAME="online_shop_c"; $env:SERVER_PORT="8081"
java -jar target/online-shopping-backend-b-1.0.0.jar
```

---

## 2. 数据约定

正式库以 `需求B/database/` 为基线增量升级；下表是本后端代码实际读写的字段，联调时请确认列名一致。

### 2.1 订单与明细

| 表 | 关键字段 |
| --- | --- |
| `customer_order` | `id`、`order_no`、`customer_id`、`status`、`payment_status`、`total_amount`、`trade_place`、`address_id`、`receiver_name`、`receiver_phone`、`delivery_address`、`paid_at`、`shipped_at`、`cancelled_by`、`cancel_reason`、`created_at` |
| `customer_order_item` | `id`、`order_id`、`product_id`、`product_name`、`price`、`quantity`、`image_url`、`refunded_amount`；唯一键 `(order_id, product_id)` |
| `order_status_log` | `order_id`、`from_status`、`to_status`、`operator_role`、`operator_id`、`remark`、`created_at` |

- `payment_status`：`NULL`（B 订单）/ `PENDING_PAYMENT` / `PAID`。
- 迁移前的 B 订单无需补数据，`payment_status` 与地址快照保持 `NULL`。

### 2.2 新增表

| 表 | 用途 | 关键约束 |
| --- | --- | --- |
| `customer_address` | 收货地址簿 | `customer_id` 索引；默认标记由事务保证唯一 |
| `payment_attempt` | 支付尝试（含失败） | 唯一键 `(order_id, request_id)` |
| `payment_record` | 成功支付流水 | 唯一键 `order_id`，保证至多一笔成功支付 |
| `refund_record` | 模拟退款 | 唯一键 `biz_key`；整单取消为 `ORDER_CANCEL:{orderId}`，售后为 `AFTER_SALE:{afterSaleId}` |
| `shipment` | 运单 | 唯一键 `order_id` |
| `shipment_tracking` | 物流轨迹节点 | 按 `shipment_id, sort_no` 排序 |
| `after_sale` | 商品级售后单 | `(order_id, product_id)` 索引 |
| `after_sale_image` | 售后问题图片（LONGBLOB） | 依附售后单，随单删除 |

完整 DDL 见 `database/c_test_schema.sql`。

### 2.3 枚举

| 枚举 | 取值 |
| --- | --- |
| 支付渠道 | `BANK_CARD`（银行卡）、`CREDIT_CARD`（信用卡）、`ALIPAY`（支付宝）、`WECHAT`（微信支付） |
| 支付状态 | `PENDING_PAYMENT`、`PAID`、`NULL` |
| 支付尝试结果 | `SUCCESS`、`FAILED` |
| 承运商 | `SF`（顺丰速运）、`JD`（京东物流） |
| 售后状态 | `SUBMITTED`（已提交）、`NEGOTIATING`（协商中）、`CLOSED`（已结案） |
| 售后结果 | `RETURN`（退货）、`REFUND`（退款）、`RETURN_AND_REFUND`（退货并退款）、`CLOSE_ONLY`（无退换退款结案，备注原因） |

---

## 3. 通用约定

- 鉴权沿用 B：请求头 `Authorization: Bearer <token>`，JWT 载荷区分 `CUSTOMER` / `SELLER`。
- 响应统一为 `{ "code": 200, "message": "ok", "data": ... }`；失败时 HTTP 状态码与 `code` 一致，`data` 为 `null`。
- 买家接口前缀 `/api/customers/me`，商家接口前缀 `/api/admin`。
- 所有涉及资源归属的接口都做服务端校验：买家只能操作本人订单、地址、售后单与售后图片；商家操作只走管理端接口。
- 金额均为两位小数 `BigDecimal`，支付金额由服务端按订单快照 `total_amount` 计算，前端传入无效。

---

## 4. 接口清单

### 4.1 买家（`/api/customers/me`）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/addresses` | 地址列表，默认地址排最前 |
| POST | `/addresses` | 新增地址，首条自动设为默认 |
| PUT | `/addresses/{addressId}` | 编辑地址 |
| DELETE | `/addresses/{addressId}` | 删除地址 |
| PUT | `/addresses/{addressId}/default` | 设为默认地址 |
| POST | `/orders` | 下单；带 `deliveryAddressId` 创建 C 配送单 |
| POST | `/orders/{orderId}/payments` | 模拟支付 |
| GET | `/orders/{orderId}/tracking` | 查询物流轨迹 |
| POST | `/orders/{orderId}/items/{productId}/after-sales` | 提交商品级售后（multipart） |
| GET | `/after-sales` | 我的售后申请列表 |
| GET | `/after-sales/{id}` | 售后详情 |
| GET | `/after-sales/{id}/images/{imageId}` | 售后图片（鉴权） |

### 4.2 商家（`/api/admin`）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| PUT | `/orders/{orderId}/status` | 推进订单状态；C 单发货需带承运商与运单号 |
| GET | `/after-sales` | 售后申请列表（可按状态筛选） |
| GET | `/after-sales/{id}` | 售后详情 |
| PUT | `/after-sales/{id}/status` | 登记协商中 / 结案结果 |
| GET | `/after-sales/{id}/images/{imageId}` | 售后图片（鉴权） |

---

## 5. 接口详细示例

### 5.1 地址簿

#### 5.1.1 新增地址

`POST /api/customers/me/addresses`

```json
{
  "receiverName": "张三",
  "receiverPhone": "13800001111",
  "region": "北京市海淀区",
  "detailAddress": "学院路 1 号 101 室",
  "isDefault": false
}
```

响应：

```json
{
  "code": 200,
  "message": "ok",
  "data": {
    "id": 1,
    "receiverName": "张三",
    "receiverPhone": "13800001111",
    "region": "北京市海淀区",
    "detailAddress": "学院路 1 号 101 室",
    "isDefault": true,
    "createdAt": "2026-12-09T14:01:59",
    "updatedAt": "2026-12-09T14:01:59"
  }
}
```

规则：

- 首条地址自动 `isDefault = true`。
- 传入 `isDefault: true` 时自动清除其他默认标记。
- 默认地址唯一性由「锁定客户行 + 清空后置位」保证，并发设置不会出现两个默认地址。

#### 5.1.2 编辑 / 删除 / 设为默认

- `PUT /addresses/{addressId}`：请求体同上；修改地址簿不影响已下单快照。
- `DELETE /addresses/{addressId}`：删除后不回填默认地址；结算时由买家重新选择。
- `PUT /addresses/{addressId}/default`：返回该地址，标记为默认。

错误示例：

```json
{ "code": 404, "message": "收货地址不存在", "data": null }
```

```json
{ "code": 400, "message": "详细地址不能为空", "data": null }
```

### 5.2 下单（C 配送单）

`POST /api/customers/me/orders`

```json
{
  "productIds": [2, 3],
  "deliveryAddressId": 1
}
```

响应（节选）：

```json
{
  "code": 200,
  "message": "ok",
  "data": {
    "id": 4,
    "orderNo": "20261209140200881742",
    "status": "PLACED",
    "paymentStatus": "PENDING_PAYMENT",
    "totalAmount": 118.80,
    "tradePlace": null,
    "deliveryAddress": {
      "addressId": 1,
      "receiverName": "张三",
      "receiverPhone": "13800001111",
      "detailAddress": "北京市海淀区 学院路 1 号 101 室"
    },
    "shipment": null,
    "refundSummary": null,
    "paidAt": null,
    "items": [
      { "productId": 2, "name": "便携车灯", "price": 59.00, "quantity": 1, "imageUrl": null, "refundedAmount": 0.00 },
      { "productId": 3, "name": "骑行水壶", "price": 29.90, "quantity": 2, "imageUrl": null, "refundedAmount": 0.00 }
    ],
    "allowedActions": ["PAY", "CANCELLED"],
    "cancelledBy": null
  }
}
```

兼容：不传 `deliveryAddressId` 时创建 B 线下交易订单，`paymentStatus`、`deliveryAddress` 为 `null`，`tradePlace` 仍按原逻辑取请求值或客户默认交易地点。

错误示例：

```json
{ "code": 404, "message": "收货地址不存在", "data": null }
```

```json
{ "code": 400, "message": "商品库存不足", "data": null }
```

### 5.3 模拟支付

`POST /api/customers/me/orders/{orderId}/payments`

```json
{
  "channel": "ALIPAY",
  "requestId": "pay-20261209-0001",
  "simulateResult": "SUCCESS"
}
```

- `requestId` 由前端生成，作为幂等标识；同一订单 + 同一 `requestId` 重复提交返回首次结果。
- `simulateResult` 可选 `SUCCESS`（默认）或 `FAIL`，仅用于课程演示。

成功响应：

```json
{
  "code": 200,
  "message": "ok",
  "data": {
    "orderId": 4,
    "orderNo": "20261209140200881742",
    "orderStatus": "PLACED",
    "paymentStatus": "PAID",
    "attempt": {
      "id": 2,
      "requestId": "pay-20261209-0001",
      "channel": "ALIPAY",
      "amount": 118.80,
      "result": "SUCCESS",
      "failureReason": null,
      "createdAt": "2026-12-09T14:02:00"
    }
  }
}
```

失败响应（订单保持待支付，可换 `requestId` 或渠道重试）：

```json
{
  "code": 200,
  "message": "ok",
  "data": {
    "orderId": 4,
    "orderNo": "20261209140200881742",
    "orderStatus": "PLACED",
    "paymentStatus": "PENDING_PAYMENT",
    "attempt": {
      "id": 1,
      "requestId": "pay-20261209-0000",
      "channel": "ALIPAY",
      "amount": 118.80,
      "result": "FAILED",
      "failureReason": "模拟支付失败",
      "createdAt": "2026-12-09T14:02:00"
    }
  }
}
```

错误示例：

```json
{ "code": 409, "message": "订单已取消，无法支付", "data": null }
```

```json
{ "code": 409, "message": "该订单为线下交易订单，不支持线上支付", "data": null }
```

```json
{ "code": 400, "message": "支付渠道仅支持 BANK_CARD、CREDIT_CARD、ALIPAY、WECHAT", "data": null }
```

```json
{ "code": 404, "message": "订单不存在", "data": null }
```

### 5.4 发货与物流

`PUT /api/admin/orders/{orderId}/status`

```json
{
  "status": "SHIPPED",
  "carrierCode": "SF",
  "trackingNo": "SF1234567890"
}
```

响应（节选）：

```json
{
  "code": 200,
  "message": "ok",
  "data": {
    "id": 4,
    "status": "SHIPPED",
    "paymentStatus": "PAID",
    "shipment": {
      "carrierCode": "SF",
      "carrierName": "顺丰速运",
      "trackingNo": "SF1234567890",
      "shippedAt": "2026-12-09T14:02:01",
      "updatedAt": "2026-12-09T14:02:01"
    }
  }
}
```

规则：

- C 配送单的商家确认（`PLACED → CONFIRMED`）要求订单已支付（`paymentStatus = PAID`），未支付返回 409。
- `CONFIRMED → PREPARED` 表示商家标记备货完成；只有处于 `PREPARED` 才能进入 `SHIPPED`，状态必须逐级推进。
- C 单进入 `SHIPPED` 必须提交 `carrierCode` 与 `trackingNo`；运单写入与状态变更在同一事务。
- B 订单进入 `SHIPPED` 不需要承运商与运单号，保持原流程。

错误示例：

```json
{ "code": 409, "message": "订单尚未支付，商家不能确认", "data": null }
```

```json
{ "code": 400, "message": "C 配送订单发货必须选择承运商（SF / JD）", "data": null }
```

```json
{ "code": 400, "message": "发货必须填写运单号", "data": null }
```

`GET /api/customers/me/orders/{orderId}/tracking`

```json
{
  "code": 200,
  "message": "ok",
  "data": {
    "orderId": 4,
    "orderNo": "20261209140200881742",
    "orderStatus": "SHIPPED",
    "carrierCode": "SF",
    "carrierName": "顺丰速运",
    "trackingNo": "SF1234567890",
    "shippedAt": "2026-12-09T14:02:01",
    "updatedAt": "2026-12-09T14:02:01",
    "nodes": [
      { "code": "PICKED_UP", "description": "快件已揽收", "occurredAt": "2026-12-09T13:59:01" },
      { "code": "IN_TRANSIT", "description": "快件运输中", "occurredAt": "2026-12-09T14:00:01" },
      { "code": "OUT_FOR_DELIVERY", "description": "快件派送中", "occurredAt": "2026-12-09T14:01:01" },
      { "code": "SIGNED", "description": "快件已签收", "occurredAt": "2026-12-09T14:02:01" }
    ]
  }
}
```

说明：轨迹为发货时生成的一条完整模拟时间线，签收节点与订单 `COMPLETED` 状态分别展示，互不牵连。

错误示例：

```json
{ "code": 404, "message": "该订单尚未发货", "data": null }
```

```json
{ "code": 404, "message": "订单不存在", "data": null }
```

### 5.5 取消与整单模拟退款

复用 `POST /api/customers/me/orders/{orderId}/cancel`、`POST /api/admin/orders/{orderId}/cancel`。

已支付 C 订单取消后的订单详情（节选）：

```json
{
  "status": "CANCELLED",
  "paymentStatus": "PAID",
  "refundSummary": {
    "type": "ORDER_CANCEL",
    "amount": 199.00,
    "status": "SIMULATED_SUCCESS",
    "refundedAt": "2026-12-09T14:03:20",
    "remark": "订单取消，整单模拟退款"
  }
}
```

规则：

- 买家在开始发货前可取消，商家在交易完成前可取消。
- 已支付订单取消时写入一笔整单模拟退款；原 `payment_record` 保留，`paymentStatus` 仍为 `PAID`。
- 退款通过唯一 `biz_key` 去重；重复取消请求返回 409 且不会二次回补库存、不会产生第二笔退款。
- 待支付订单取消后，迟到的支付成功请求返回 409，终态不被改变。

错误示例：

```json
{ "code": 409, "message": "订单已开始发货，无法取消", "data": null }
```

```json
{ "code": 409, "message": "订单已交易完成或已取消，无法取消", "data": null }
```

### 5.6 商品级售后

#### 5.6.1 提交申请

`POST /api/customers/me/orders/{orderId}/items/{productId}/after-sales`

`Content-Type: multipart/form-data`

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `title` | text | 必填，≤100 字 |
| `description` | text | 必填，≤1000 字 |
| `images` | file[] | 可选，≤5 张；仅 jpg/png/webp，单张 ≤5MB |

响应：

```json
{
  "code": 200,
  "message": "ok",
  "data": {
    "id": 1,
    "afterSaleNo": "AS20261209140200129707",
    "orderId": 4,
    "orderNo": "20261209140200881742",
    "productId": 2,
    "productName": "便携车灯",
    "title": "车灯不亮",
    "description": "收到后第一次使用就无法点亮，疑似接触不良。",
    "status": "SUBMITTED",
    "resultType": null,
    "refundAmount": null,
    "itemPaidAmount": 59.00,
    "refundedAmount": 0.00,
    "merchantRemark": null,
    "images": [
      {
        "id": 1,
        "fileName": "problem.png",
        "contentType": "image/png",
        "fileSize": 70,
        "url": "/api/customers/me/after-sales/1/images/1"
      }
    ],
    "createdAt": "2026-12-09T14:02:00",
    "updatedAt": "2026-12-09T14:02:00",
    "closedAt": null
  }
}
```

规则：

- 仅本人 `COMPLETED` 的线上配送订单可申请。
- 同一 `(orderId, productId)` 同一时间只允许一个 `SUBMITTED` / `NEGOTIATING` 申请。
- 多商品订单的其他商品行不受影响。
- 图片以二进制存放在 `after_sale_image`，读取需鉴权；买家只能看本人，商家可看全部。

错误示例：

```json
{ "code": 409, "message": "仅已完成的订单可以申请售后", "data": null }
```

```json
{ "code": 409, "message": "该商品已有进行中的售后申请，请勿重复提交", "data": null }
```

```json
{ "code": 409, "message": "仅线上配送订单支持商品售后", "data": null }
```

```json
{ "code": 404, "message": "订单中不存在该商品", "data": null }
```

```json
{ "code": 400, "message": "图片格式仅支持 jpg、png、webp", "data": null }
```

#### 5.6.2 商家登记处理结果

`PUT /api/admin/after-sales/{id}/status`

标记协商中：

```json
{ "status": "NEGOTIATING", "merchantRemark": "已电话联系买家" }
```

结案（退款）：

```json
{
  "status": "CLOSED",
  "resultType": "REFUND",
  "refundAmount": 30.00,
  "merchantRemark": "部分退款"
}
```

结案（退货，不退款）：

```json
{
  "status": "CLOSED",
  "resultType": "RETURN",
  "merchantRemark": "同意退货，不退款"
}
```

规则：

- 状态流转：`SUBMITTED → NEGOTIATING → CLOSED`，允许从 `SUBMITTED` 直接结案；重复结案返回 409。
- `REFUND` / `RETURN_AND_REFUND` 必须填写大于 0 的 `refundAmount`；`RETURN` / `CLOSE_ONLY` 不涉及退款。
- 退款上限 = 该明细实付（`price × quantity`）− 该明细已退金额；超出返回 409。
- 退款写入 `refund_record`，`refunded_amount` 累加到订单明细；原订单仍为 `COMPLETED`。

错误示例：

```json
{
  "code": 409,
  "message": "退款金额超过该商品明细的剩余实付金额（可退 29.00 元）",
  "data": null
}
```

```json
{ "code": 409, "message": "售后单已结案", "data": null }
```

```json
{ "code": 400, "message": "退款类处理结果必须填写大于 0 的退款金额", "data": null }
```

```json
{ "code": 400, "message": "处理结果仅支持 RETURN、REFUND、RETURN_AND_REFUND、CLOSE_ONLY", "data": null }
```

#### 5.6.3 查询与图片

- `GET /api/customers/me/after-sales?status=CLOSED`：本人的售后记录，按 ID 倒序。
- `GET /api/admin/after-sales?status=SUBMITTED`：商家查看全部。
- 图片接口返回原始二进制，`Content-Type` 为上传时的类型；非本人 / 非商家返回 404。

---

## 6. 状态机与关键业务规则

### 6.1 订单与支付状态

```
C 配送单（order.status）：
  PLACED（客户下单）
     │ 商家确认（前置条件：paymentStatus = PAID）
     ▼
  CONFIRMED（商家确认）
     │ 商家标记备货完成
     ▼
  PREPARED（备货完成）
     │ 商家开始发货（必须提交承运商 + 运单号）
     ▼
  SHIPPED（开始发货）──▶ COMPLETED（交易完成）

  买家：PLACED / CONFIRMED / PREPARED ──取消──▶ CANCELLED
  商家：PLACED / CONFIRMED / PREPARED / SHIPPED ──取消──▶ CANCELLED

支付状态（paymentStatus，独立于订单状态）：
  PENDING_PAYMENT（待支付）──支付成功──▶ PAID（已支付）
  已支付订单取消：订单进入 CANCELLED，paymentStatus 仍为 PAID，并记录整单模拟退款

B 订单：
PLACED ──▶ CONFIRMED ──▶ PREPARED ──▶ SHIPPED ──▶ COMPLETED（paymentStatus 恒为 null）
```

- `payment_status` 与履约 `status` 是两个独立维度，订单列表和详情同时展示两者；支付成功不会把订单状态从 `PLACED` 改成 `PAID`。
- C 单商家确认（`PLACED → CONFIRMED`）的前置条件是 `paymentStatus = PAID`；未支付时商家 `allowedActions` 只有 `CANCELLED`。
- `CONFIRMED → PREPARED` 是商家标记备货完成；只有 `PREPARED` 才能进入 `SHIPPED`，状态必须逐级推进，不能跳级。
- 买家在待支付时 `allowedActions` 为 `["PAY", "CANCELLED"]`，支付后为 `["CANCELLED"]`。

### 6.2 事务与并发

| 场景 | 保证 |
| --- | --- |
| 下单 | 单事务：校验购物车 → 锁商品 → 扣库存 → 写订单 / 明细 / 状态日志 → 清购物车 |
| 支付成功落账 | 先 `SELECT ... FOR UPDATE` 锁订单行，再写尝试与成功流水；`payment_record(order_id)` 唯一保证至多一笔成功 |
| 支付与取消并发 | 订单行锁串行化：先支付则取消产生退款，先取消则支付返回 409 |
| 取消退款 | 唯一 `biz_key` + 状态校验，重复取消不重复回补库存 / 不重复退款 |
| 发货 | 运单写入、轨迹生成、订单进入 `SHIPPED` 同一事务 |
| 默认地址 | 锁客户行后清空再置位，同一客户至多一个默认地址 |
| 售后申请 | 锁订单行后检查进行中申请，避免并发重复提交 |
| 售后结案退款 | 锁订单明细行后校验累计退款上限，避免并发超额退款 |

---

## 7. 交接与待确认事项

| 对象 | 事项 |
| --- | --- |
| 朱（数据库） | 确认 `customer_order` / `customer_order_item` / `order_status_log` 与 `database/c_test_schema.sql` 的列名一致；确认 `payment_record(order_id)`、`payment_attempt(order_id, request_id)`、`refund_record(biz_key)` 唯一约束已建；确认 `order_item` 唯一键 `(order_id, product_id)` |
| 陆（需求） | 核对售后结果枚举与退款上限规则；确认 `CLOSE_ONLY` 的文案与备注要求 |
| 孙（前端） | 按 `paymentStatus` + `status` 双状态渲染；按 `allowedActions` 渲染按钮；支付失败用新 `requestId` 重试；售后图片用带 token 的 `fetch` 转 Blob 展示 |
| 接口定版 | 本文档为 C 轮拟定契约，字段如需调整由孙组织定版，杨同步代码 |

**演示边界**

- 支付四种渠道均为本地模拟，输入仅包含渠道、请求标识与模拟结果；不收集卡号、验证码等真实支付凭据，不产生真实扣款。
- 退款只写模拟流水，不发生真实资金流转。
- 物流承运商、运单号与轨迹均为测试数据；接入真实承运商需另行取得授权并核验通知与异常处理。
