# Agent+ 智能体架构升级 · 后端开发汇报

负责模块：后端应用层（ACP 兼容接口、智能体购物链路、商家智能体、事务与并发控制、公网网关）

---

## 一、分工与交付边界

本次我负责的是**后端应用层**，在原有 Web 商城（挑战需求 C 版本）基础上增量叠加 ACP 智能体电商接口，不重构原有系统。具体包括：

- ACP 通用基础设施：Bearer 鉴权、API-Version 校验、幂等键、整数分金额、统一错误体
- 阶段 1 商品发现：`GET /.well-known/acp.json` 发现文档与 `GET /api/agent/feed` 商品列表
- 阶段 2 购物车：`/carts` 4 个端点，价格估算、不扣库存
- 阶段 3 结算下单：`/checkout_sessions` 5 个端点，complete 生成商城订单并扣减库存
- 阶段 4 商家智能体：`POST /api/agent/chat`，接入 DeepSeek 国产大模型做深度答疑
- 数据库增量脚本：`agent_session`、`agent_replay` 表，手机号唯一约束，地址约束放宽
- 公网网关与启动器：`gateway.py` 白名单转发，`start.py` 一键起 MySQL / Spring / 隧道
- 接口自动化验证脚本：`tests/verify.py`、`tests/compatibility.py`

交付物：

| 交付物 | 说明 |
| --- | --- |
| `main/java/com/shop/online/agent/` | 4 个 Java 文件（AgentApi、Buyer、Guide、TimeoutJob），约 400 行 |
| `database/agent.sql` | 增量迁移脚本，2 张新表 + 2 处约束变更 |
| `gateway.py` | 公网网关，白名单只放 ACP 路由与商品图 |
| `start.py` / `start-windows.bat` | 一键启动脚本，注入环境变量 |
| `tests/verify.py`、`tests/compatibility.py` | 自动化验证脚本，覆盖鉴权、幂等、库存、并发 |
| `DeepSeek.env.example` | 模型密钥环境变量示例 |

技术栈：Java 17（运行 JDK 21）、Spring Boot 2.7、Spring MVC、JdbcTemplate、MySQL 8.0、DeepSeek deepseek-flash、cloudflared 隧道。

---

## 二、完成内容总览

| 模块 | 完成内容 | 接口数 |
| --- | --- | --- |
| ACP 通用约定 | Bearer 鉴权、API-Version、幂等键、整数分、统一错误体 | 横切 |
| 商品发现 | 发现文档 + 商品 feed（分页、分、图片、属性） | 2 |
| 购物车 Cart | 创建、检索、全量更新、取消；不扣库存只估价 | 4 |
| 结算 Checkout | 创建、更新、检索、complete 下单、cancel；行锁扣库存 | 5 |
| 商家智能体 | DeepSeek 答疑，只导购不下单，限频 45 次 | 1 |
| 买家衔接 | 手机号查/建买家、课堂验证码登录、订单补地址 | 3 |
| 超时取消 | 待支付超 24h 自动取消并回补库存 | 定时任务 |
| 合计 | — | **15 个端点 + 1 个定时任务** |

---

## 三、各模块实现说明

### 3.1 ACP 通用约定

所有 ACP 请求集中在 `AgentApi.handle()` 入口统一处理：

- **鉴权**：请求头 `Authorization: Bearer ${AGENT_TOKEN}`，令牌由商家生成并注册给平台，不是普通买家 JWT。用 `MessageDigest.isEqual` 常量时间比对，防时序攻击。
- **版本**：请求头 `API-Version` 必须等于 `2026-11-19`，否则返回 400 `INVALID_PARAMS`。
- **幂等**：所有 POST 必须带 `Idempotency-Key`（UUID v4）。`agent_replay` 表以 `(route, request_key)` 为主键，存请求体 SHA-256 哈希与响应体。POST 进来先 `INSERT ... ON DUPLICATE KEY`，再 `SELECT ... FOR UPDATE` 取缓存：哈希不同返回 400，已有响应体直接重放并加 `Idempotent-Replayed: true` 头。
- **金额**：商品价 `price.movePointRight(2).longValueExact()` 转整数分，全链路无浮点。
- **错误体**：内部 `Fault` 异常 + `@ExceptionHandler`，统一返回 `{ "type", "code", "message", "param" }`，`type` 按状态码分 `invalid_request` / `processing_error`。
- **公网可达**：Spring Boot 只绑 `127.0.0.1`，公网通过 `gateway.py`（端口 18092）正则白名单转发，只放行 ACP 路由和 `/img/*.svg`，屏蔽管理后台与验证码测试路由，再由 cloudflared 隧道暴露。

### 3.2 商品发现（阶段 1）

- `GET /.well-known/acp.json`：返回协议名称、支持版本、传输方式、能力列表（product_feed / carts / checkout / chat）及各端点地址。
- `GET /api/agent/feed?page=&size=`：返回 `{page, size, total, products[]}`，每件商品含 `id`、`sku`（`G10-{id}`）、`name`、`price`（分）、`stock`、`category`、`description`、`images[]`、`attributes{}`。
- 分页参数校验：page ≥ 1，size 1–100，超限返回 400。
- 图片地址：相对路径 `/img/...` 拼 `PUBLIC_URL` 转绝对地址，`https://` 开头直接返回。

### 3.3 购物车 Cart（阶段 2）

购物车会话存在 `agent_session` 表（`kind='cart'`），购物车 ID 为 `cart_` + UUID 前 8 位十六进制（缩短避免平台截断）：

- `POST /carts`：创建，返回 201 + line_items、totals、continue_url。
- `GET /carts/{id}`：读取会话快照。
- `PUT /carts/{id}`：全量替换 line_items。
- `POST /carts/{id}/cancel`：标记取消，之后 GET 返回 404。
- 不扣库存、不触发支付，只做价格估算（`unit_amount × quantity`）。
- line_items 校验：数量 1–999 整数，同款商品需合并，最多 50 项。

### 3.4 结算 Checkout（阶段 3）

结算会话存在 `agent_session` 表（`kind='checkout'`），ID 为 `cs_` + 完整 UUID：

- `POST /checkout_sessions`：创建。
- `POST /checkout_sessions/{id}`：修改 line_items / buyer / shipping_address。
- `GET /checkout_sessions/{id}`：读取权威状态。
- `POST /checkout_sessions/{id}/complete`：**下单核心**。
- `POST /checkout_sessions/{id}/cancel`：取消。

`complete` 流程（整个 `dispatch` 包在 `TransactionTemplate` 事务中）：

1. `ProductRepository.lockByIds()` 按商品主键升序 `SELECT ... FOR UPDATE` 加行锁，固定顺序防死锁。
2. 校验每件商品库存与状态（`ON_SALE`），不足抛 409 `STOCK_NOT_ENOUGH`，整单回滚不部分扣减。
3. 校验买家手机号（11 位），`Buyer.resolve(phone)` 按手机号查或自动创建 `customer` 记录。
4. 兼容两种地址结构：顶层 `shipping_address` 对象或 `buyer.shipping_address` 字符串。地址非空时调用 `AddressRepository.insert()` 写入 `customer_address`。
5. 调用 `OrderRepository.insertOrder()` 写 `customer_order`（`status='PLACED'`, `payment_status='PENDING_PAYMENT'`），订单号 `AG10-{8位HEX}`。
6. 循环 `OrderRepository.insertItem()` 写 `customer_order_item`。
7. `ProductRepository.updateStockAndSales()` 扣库存、加销量，库存归零自动 `OFF_SHELF`。
8. `OrderRepository.logStatus()` 写状态日志，备注"平台智能体下单"。
9. 响应返回 `order.id`、`checkout_session_id`、`permalink_url`。

订单落入商城原系统，买家可用同手机号在 Web 端验证码登录看到订单，支付、物流、售后全走原 Web 流程。

**幂等**：同 `Idempotency-Key` 重复 complete 返回原响应；不同 key 对已完成会话再次 complete 返回 409 `ORDER_ALREADY_EXISTS` 并带原订单。

### 3.5 商家智能体（阶段 4）

`POST /api/agent/chat` → `Guide.answer()`：

- 请求体：`session_id`、`question`、`context{product_id, history[]}`。
- 从商品库取资料（指定 product_id 或前 12 件在售），拼装 system prompt（店铺规则：不支持刻字定制、售后流程、回复不超 100 字）。
- 调用 **DeepSeek `deepseek-flash`**（国产模型，满足硬性要求），`thinking: disabled`，`max_tokens: 200`。
- **只做答疑/导购，不直接下单**：system prompt 明确禁止执行交易，代码中无任何订单写操作。
- 限频：单次启动最多 45 次模型请求，超过返回 429 `RATE_LIMIT`。
- 安全：手机号在 prompt 中脱敏为 `[手机号]`；未配置 `DEEPSEEK_API_KEY` 返回 503。

### 3.6 买家衔接与超时取消

- `Buyer.resolve(phone)`：按手机号查 `customer`，不存在则自动创建（用户名=手机号，随机密码）。
- `POST /api/customers/phone/code` + `/api/customers/phone/login`：课堂模拟验证码登录，买家凭下单手机号登录 Web 端查看智能体创建的订单。
- `POST /api/customers/me/orders/{id}/address`：智能体下单时地址为空的订单，买家可在 Web 端补填地址。
- `TimeoutJob.expire()`：每分钟扫描 `PLACED + PENDING_PAYMENT` 超 24 小时的订单，在事务中锁行确认状态后调用原 `OrderService.cancel()` 回补库存。

---

## 四、技术实现要点

1. **增量式架构，不重构原系统**：在 `com.shop.online.agent` 包下新增 4 个类，原有 controller / service / repository 不动。ACP 层只复用 `ProductRepository`、`OrderRepository`、`AddressRepository` 的已有读写方法下单落库，订单、库存、买家统一进入商城原库。

2. **单控制器统一入口**：所有 ACP 路由由一个 `@RequestMapping` 多路径的 `AgentApi` 控制器接管，鉴权、版本、幂等在 `handle()` 入口集中校验，业务在 `dispatch()` 分发。协议横切逻辑只写一遍，不散落到多个控制器。

3. **行锁保证库存扣减原子性**：`complete` 下单时按商品主键升序 `SELECT ... FOR UPDATE` 加行锁，校验整单库存后再写订单、扣库存。任意一件商品库存不足，整个事务回滚，不会出现"扣了一半"。

4. **幂等用"请求哈希 + 响应缓存"**：`agent_replay` 表存请求体哈希与响应体，同键同体重放、同键不同体拒绝，不同键对已完成会话返回 409。

5. **鉴权隔离**：原 JWT 拦截器只覆盖 `/api/admin/**` 和 `/api/customers/me/**`，ACP 路由走自己的 Bearer 鉴权，两套互不干扰。原有 Web 路由（商品、购物车 `cart_item` 表、收藏、订单、支付、物流、售后）全部未改。

6. **公网安全**：Spring Boot 只绑回环地址，公网通过网关白名单中转，管理后台、验证码、数据库端口一律不暴露。

7. **数据库交付**：以 base.sql + integration-c.sql 为基线，`agent.sql` 增量执行：建 `agent_session`、`agent_replay` 表，加 `customer.phone` 唯一约束，删 `customer_order.ck_c_address` 检查约束（允许待支付订单暂缺地址）。

---

## 五、过程中遇到的问题与解决方式

**问题一：平台探测问答时不传幂等键，返回 400。**

平台接入页测试连接时，对 `/api/agent/chat` 的探测请求不带 `Idempotency-Key`，后端按"所有 POST 必带 UUID v4"校验直接返回 400，接入测试不通过。

解决：在 `handle()` 里加 `legacyChat` 判断——仅对 `/api/agent/chat` 且未传幂等键的请求，按请求体 SHA-256 前 48 位生成内部去重键 `chat-{hash}`。既满足平台探测，又不影响其他写接口的幂等要求（下单等仍强制 UUID v4）。

**问题二：购物车 ID 过长被平台截断，GET 返回 404。**

购物车 ID 最初用完整 UUID（36 字符），平台回传时只保留了前 8 位，导致 `GET /carts/{id}` 找不到会话。

解决：把购物车 ID 改成 `cart_` + UUID 前 8 位十六进制（共 13 字符），结算会话仍用完整 `cs_` + UUID。本地用短 ID 验证了创建、读取、取消全流程通过。

**问题三：地址结构不统一，早期订单缺地址。**

平台把收件地址字符串放进了 `buyer.shipping_address`，而早期版本只读取顶层 `shipping_address` 对象，导致下单时地址为空，买家只能事后在 Web 端补填。

解决：在 `quote()` 里兼容两种结构——先读顶层 `shipping_address`，若缺失则回退到 `buyer.shipping_address`；同时支持字符串（直接当详细地址）和对象（取 `recipient`/`phone`/`address` 字段）两种格式。两种格式各用 3 个并发请求在本地复测，分别只生成一单，地址均可查。

**问题四：并发下单可能超卖。**

多个智能体同时下单同一商品时，如果先查库存再扣减，可能出现两个请求都读到库存充足、都扣减成功的超卖情况。

解决：`complete` 时先按商品主键升序 `SELECT ... FOR UPDATE` 加行锁，在锁内校验库存并扣减，整个操作在同一事务内完成。固定加锁顺序避免死锁，行锁保证同一商品的并发下单串行化。`tests/compatibility.py` 用 3 个并发相同请求验证只扣一份库存。

**问题五：待支付订单长期占用库存。**

智能体下单后订单状态为 `PENDING_PAYMENT`，如果买家不回 Web 支付，库存会被一直占用。

解决：新增 `TimeoutJob`，每分钟扫描 `PLACED + PENDING_PAYMENT` 超 24 小时的订单，在事务中锁行确认状态后调用原 `OrderService.cancel()` 回补库存并记录取消原因"超时未付"。

