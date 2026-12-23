# Agent10 数据库汇报

第 10 组 · 朱江（数据库与数据工程）

## 一、汇报对象与定位

本汇报面向小组最终交付包 `小组完整成果/第10组-逐风骑行-Agent完整项目.zip` 中的 `Agent10/database/` 目录。该目录包含 3 个手写 MySQL 脚本，是项目启动器为全新隔离库自动初始化的唯一数据库来源：

```
base.sql  →  integration-c.sql  →  agent.sql
（需求 B 底座）   （需求 C 履约售后）   （Agent+ 接入增量）
```

依据 `Agent10/docs/后端交接.md`，启动器**只对全新的隔离库按上述顺序依次执行三个脚本**，最后一个脚本增加手机号唯一约束、`agent_session`、`agent_replay`，并允许待支付订单暂缺地址；不得在已有同学的数据库上直接运行全套脚本，迁移旧库须先备份并检查重复手机号。

分工上，本套脚本遵循「**Java 负责事务与状态机，数据库负责结构底线**」：应用侧（AgentApi / Buyer / Guide / TimeoutJob / ShipmentService）控制业务流程与并发事务，数据库侧用规范化表、复合主键、外键、CHECK 约束、生成列唯一索引和触发器把数据一致性规则固化下来。

## 二、执行顺序与脚本归属

**全新隔离库一键初始化**（`start.py` 实际执行链路，全部为本目录 3 脚本）：

```
 ┌────────────────┐    ┌─────────────────────┐    ┌─────────────────┐
 │   base.sql     │ →  │ integration-c.sql   │ →  │   agent.sql     │
 │ 本目录 3 脚本①  │    │ 本目录 3 脚本②       │    │ 本目录 3 脚本③   │
 │ 10 表 + 2 触发器 │    │ 改 5 表 + 增 8 表    │    │ 改 2 处 + 增 2 表 │
 └────────────────┘    └─────────────────────┘    └─────────────────┘
```

**从 B 阶段库演进的完整链路**（`integration-b.sql` 为前置，不在本目录）：

```
 base.sql → [ integration-b.sql ] → integration-c.sql → agent.sql
             └─ 前置脚本：需求 B 联调脚本，不在 database/ 目录，
                也不由启动器执行；integration-c.sql 要求在已装入
                B 基础表与 integration-b.sql 的独立副本上运行
```

| 文件 | 大小 | 归属 | 对应阶段 | 作用 |
|---|---|---|---|---|
| `base.sql` | 11,429 B | **本目录 3 脚本** | 需求 B 基础底座 | 建 10 张基础表 + 2 个触发器，并追加联调字段与历史数据回填 |
| `integration-b.sql` | — | 前置（不在本目录） | 需求 B 联调 | 由 B 阶段副本预先装入，是 `integration-c.sql` 的运行前提 |
| `integration-c.sql` | 4,933 B | **本目录 3 脚本** | 需求 C 增量 | 改 5 张表、增 8 张表，补齐支付、物流、地址与售后链路 |
| `agent.sql` | 644 B | **本目录 3 脚本** | Agent+ 接入增量 | 手机号唯一约束、放开待支付地址校验、增 2 张接入支撑表 |

演进结果：最终库共 **20 张表、2 个触发器**（10 + 8 + 2），无视图、无存储过程，全部约束由 InnoDB 与触发器保证。

## 三、base.sql：需求 B 基础底座

以 10 张表覆盖「卖家—分类—商品—买家—收藏—购物车—订单—明细—状态流水」完整交易底座：

| # | 表 | 主键 / 关键约束 | 说明 |
|---|---|---|---|
| 1 | `seller` | `ck_single_seller (id = 1)` | 唯一卖家账号，密码只存 BCrypt/Argon2 哈希 |
| 2 | `category` | 生成列 `parent_key` + `uq_category_sibling (parent_key, name)`，自引用外键 | 最多二级分类，「同层级内同名唯一」 |
| 3 | `product` | `ck_product_price (price > 0)`，`FULLTEXT ... WITH PARSER ngram` | 多件在售，中文全文检索，库存 0 自动下架 |
| 4 | `product_image` | `uq_image_order (product_id, sort_order)` | 商品多图，按序展示 |
| 5 | `customer` | `uq_customer_username`，`idx_customer_phone` | 注册客户（挑战需求 A.2 自由注册） |
| 6 | `favorite` | 复合主键 `(customer_id, product_id)` | 商品收藏 |
| 7 | `cart_item` | 复合主键 `(customer_id, product_id)`，`quantity ∈ (0, 999]` | 购物车，同客户同商品仅一行、数量累计 |
| 8 | `customer_order` | `ck_order_total`、`ck_order_cancel` | 五状态 + 取消，保存买家与交易地点快照 |
| 9 | `customer_order_item` | 复合主键 `(order_id, product_id)` | 下单时商品名称与单价快照 |
| 10 | `order_status_log` | `actor ENUM('CUSTOMER','SELLER','SYSTEM')` | 订单状态变更流水，用于审计追溯 |

关键设计点：

- **快照防腐**：`customer_order` 保存 `buyer_name`、`buyer_phone`、`trade_location`，`customer_order_item` 保存 `product_name`、`unit_price`，后续资料或价格变动不影响历史订单。
- **取消一致性**：`ck_order_cancel` 强制「CANCELLED 必须同时有 `cancelled_at` 与 `cancel_actor`，非取消必须同时为空」；业务层的取消权限（客户 SHIPPED 前、商家 COMPLETED 前）由状态机与约束共同落地。
- **2 个触发器**：`trg_product_zero_stock_offline` 在 `stock=0 AND status='ON_SALE'` 时自动转 `OFF_SHELF`；`trg_category_not_self` 拦截分类把自身设为上级（`CHECK` 无法引用自增列，故用触发器 + `SIGNAL SQLSTATE '45000'`）。
- **联调字段增量**（脚本末尾 3 条 `ALTER`/`UPDATE`）：为 `product` 追加 `sales`、`off_shelf_reason`，为 `customer_order_item` 追加封面快照 `image_url`；并按仍有效的历史订单（排除 `CANCELLED`）回填销量、为存量下架商品标注 `MANUAL` 下架原因。

## 四、integration-c.sql：需求 C 履约与售后增量

对已装入 B 基础表与 `integration-b.sql` 的独立副本执行一次，保留 B 快照、复合主键与外键，不重置数据；Java 负责事务与状态机。

**表结构扩展**：

- `customer_order`：新增 `order_no`（回填 `B-<id>` 后转 `NOT NULL UNIQUE`）、`payment_status`、`address_id`、`receiver_name`、`receiver_phone`、`delivery_address`、`paid_at`、`shipped_at`，`trade_location` 允许 NULL，并加 `ck_c_address` 约束支付与地址成对出现；
- `customer_order_item`：新增 `refunded_amount` + `ck_item_refund (0 ≤ refunded_amount ≤ unit_price × quantity)`；
- `order_status_log`：新增 `operator_id`、`remark`；
- `product`：`description`、`image_url` 放宽为可空。

**新增 8 张表**：

| 表 | 关键约束 | 说明 |
|---|---|---|
| `customer_address` | 生成列 `default_key` + `UNIQUE (customer_id, default_key)` | 每客户最多一个默认地址 |
| `payment_attempt` | `UNIQUE (order_id, request_id)` | 支付请求幂等、`request_id` 区分大小写 |
| `payment_record` | `order_id` 主键 + 复合外键 `(order_id, request_id) → payment_attempt` | 只有成功支付尝试才有支付记录 |
| `shipment` | `order_id UNIQUE` | 一单一运单 |
| `shipment_tracking` | `UNIQUE (shipment_id, sort_no)` | 物流节点按序 |
| `after_sale` | 生成列 `open_key` + `UNIQUE (order_id, product_id, open_key)`，复合外键指向订单明细 | 同一商品明细最多一个未结案售后，结案后可再申请 |
| `after_sale_image` | `data MEDIUMBLOB` | 售后凭证图片入库 |
| `refund_record` | `biz_key UNIQUE` | 取消/售后退款业务幂等 |

这一层的技术核心是**用生成列把「条件唯一」转成普通唯一索引**：`default_key = IF(is_default,1,NULL)`、`open_key = IF(status='CLOSED',NULL,1)`，借助 MySQL 唯一索引对 NULL 不去重的特性，无需额外触发器即可实现「单默认地址」「单未结案售后」。

## 五、agent.sql：Agent+ 接入增量

仅 12 行，却精准支撑课程平台接入闭环：

1. `ALTER TABLE customer ADD UNIQUE KEY uq_customer_phone(phone)`：手机号唯一，作为「手机号查找/自动建号」与课堂验证码登录的身份锚点；
2. `ALTER TABLE customer_order DROP CHECK ck_c_address`：允许待支付订单暂缺地址——平台下单时买家尚未填写收货地址，回商城补填后再发货；
3. `agent_session (id, kind, status, payload JSON, snapshot JSON, created_at)`：承载购物车/结算会话的权威状态与快照；
4. `agent_replay (route, request_key, request_hash, http_status, body JSON)`，主键 `(route, request_key)`：同幂等键重试直接取回原响应；不同键重复完成同一会话由 Java 返回 409 与原订单。

会话、幂等、回放三张机制与 `后端交接.md` 中的协议一致：各 POST 使用 UUID v4 幂等键，金额以整数分返回，`complete` 按商品主键排序加锁、全量校验后直扣库存，一件不足整个事务回滚。

## 六、约束—业务规则—验收用例映射

下表把数据库层约束与业务规则、验收用例一一对应，便于答辩时按用例反查落点：

| 数据库约束 / 机制 | 落点 | 业务规则 | 验收用例 |
|---|---|---|---|
| 生成列 `default_key` + `UNIQUE (customer_id, default_key)` | `customer_address` | 每客户最多一个默认地址 | TC-P2 / 地址 |
| `UNIQUE (order_id, request_id)` + 复合外键至 `payment_attempt` | `payment_attempt`、`payment_record` | 同一支付请求只记一次，成功尝试才有支付记录 | TC-P3 / 支付 |
| 生成列 `open_key` + `UNIQUE (order_id, product_id, open_key)` | `after_sale` | 同一订单商品明细最多一个未结案售后，结案后可再申请 | TC-P3-售后 |
| `UNIQUE KEY uq_customer_phone(phone)` | `customer` | 手机号唯一，作隐形注册与验证码登录的身份锚点 | TC-W-09 / 10 |
| 主键 `(route, request_key)` + `request_hash` | `agent_replay` | 同幂等键重试取回原响应；不同键重复完成同一会话由 Java 返回 409 | TC-G-07 / TC-P3-09 |
| 排序加锁全量校验 + `product.stock` 直扣（应用事务，库层约束兜底） | `customer_order`、`customer_order_item`、`product` | 多商品一件缺货则整单回滚，会话保持 `in_progress` 可改数量重试 | TC-P3-13 |
| 库存直扣 + 定时取消回补库存（应用事务，库层状态/外键约束兜底） | `product`、`customer_order`、`order_status_log` | 待支付超时自动取消并回补库存，不超卖 | TC-P3-14 / TC-N-05 |

> 说明：最后两条的主控制逻辑在 Java 事务（`TimeoutJob` 与 `complete`），数据库提供主键、外键、CHECK 与库存列等一致性兜底，两者配合保证并发下不超卖、不重复下单。

## 七、枚举与协议字段映射

| 字段 | 所在表 | 库层定义 | 含义 |
|---|---|---|---|
| `channel` | `payment_attempt.channel` / `payment_record.channel` | ENUM(`BANK_CARD`,`CREDIT_CARD`,`ALIPAY`,`WECHAT`) / VARCHAR(20) | 支付渠道，课堂演示以模拟 `ALIPAY` 为主 |
| `result_type` | `after_sale.result_type` | ENUM(`RETURN`,`REFUND`,`RETURN_AND_REFUND`,`CLOSE_ONLY`) | 售后结案方式（退货 / 退款 / 退货退款 / 仅关闭） |
| `kind` / `status` | `agent_session` | VARCHAR(12) / VARCHAR(16)，**无枚举/CHECK** | ACP 会话类型与权威状态（如 `in_progress`、`completed`、`canceled`），由应用层约定 |
| `status` | `customer_order.status`（及 `order_status_log.from_status/to_status`） | ENUM(`PLACED`,`CONFIRMED`,`PREPARED`,`SHIPPED`,`COMPLETED`,`CANCELLED`) | 订单五状态 + 取消；`actor` 为 `CUSTOMER`/`SELLER`/`SYSTEM` |
| `payment_status` | `customer_order.payment_status` | ENUM(`PENDING_PAYMENT`,`PAID`)，可空 | 结算完成仅为待支付，商城付款后转 `PAID` |

> 协议层另有 `API-Version: 2026-11-19`、Bearer 令牌、UUID v4 幂等键与整数分金额约定；库层金额列均为 `DECIMAL`，会话层状态与类型未在库内枚举，详见第八节。

## 八、已知限制与后续

以下为当前数据库设计的边界与后续可改进项，供答辩时主动说明：

1. **`agent_session` 无 CHECK / 过期字段**：`kind`、`status` 仅为 VARCHAR，库层不校验取值，也无过期时间字段；会话生命周期与清理完全依赖应用层。后续可加枚举约束与 `expires_at`。
2. **`agent_replay` 无状态 / 清理**：仅记录 `(route, request_key, request_hash, http_status, body)`，无过期或清理机制，长期运行会持续累积。后续可按 `created_at` 定期归档。
3. **零库存 reason 未同步**：`trg_product_zero_stock_offline` 在 `stock=0` 时只把 `status` 置为 `OFF_SHELF`，未同步写 `off_shelf_reason='SOLD_OUT'`（`off_shelf_reason` 为 base.sql 末尾追加的联调字段，存量下架商品统一标 `MANUAL`）。后续可在触发器内补写售罄原因。
4. **自动建号首次密码落点**：手机号隐形注册（用户名=手机号、随机初始密码）由应用层生成，`customer.password_hash` 只存哈希，首次密码的生成与首次改密引导在应用侧，库层不保存明文。
5. **旧库手机号清理 SQL**：迁移已有库前须先备份并查重，清理重复手机号后才能执行 `agent.sql` 的唯一约束：
   ```sql
   SELECT phone, COUNT(*) FROM customer GROUP BY phone HAVING COUNT(*) > 1;
   ```
6. **验收脚本位置**：`Agent10/tests/verify.py`（鉴权、版本、分页、购物车读写取消、部分缺货回滚、会话更新、幂等重放、重复完成）、`Agent10/tests/compatibility.py`（嵌套/顶层地址兼容、三并发同键只扣一份库存、取消回补），由 `python3 start.py --check` 串联执行；实测证据见 `Agent10/docs/联调测试报告.md` 与 `Agent10/docs/实测画面/`。

## 九、复现与验证要点

- 仅对**全新隔离库**按 `base.sql → integration-c.sql → agent.sql` 顺序执行；不要在已有库上重复运行全套脚本。
- 旧库迁移前须备份并先检查 `customer.phone` 是否存在重复，否则 `agent.sql` 的唯一约束会失败（查重 SQL 见第八节）。
- 项目启动器会自动建隔离库并执行三脚本；`python3 start.py --check` 可在单独解压的副本上做自动验证，本地接口回归不消费模型额度。
- 课堂验证码、支付、物流、退款均为模拟；本实现定位为课堂演示，不承担生产短信、真实资金与真实物流。

## 十、总结

Agent10 的 database 目录以 3 个脚本、约 17 KB 的体量完成了从需求 B 交易底座到需求 C 履约售后、再到 Agent+ 接入闭环的三次增量演进，最终形成 20 表、2 触发器的精简库结构。其设计价值集中在三点：**用复合主键/外键与快照保证订单数据不失真**，**用生成列 + 唯一索引以零触发器代价实现「单默认地址」「单未结案售后」等条件唯一**，**用 `agent_session` 与 `agent_replay` 支撑会话权威状态与幂等回放**。规则边界清晰——库守底线、应用管流程——既满足课程平台接入的并发与幂等要求，也让本地演示库能够一键初始化、可重复复现。
