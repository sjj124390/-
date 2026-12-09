#!/usr/bin/env python3
"""Local HTTP and SQLite service for the Challenge C course demonstration."""
import argparse
import base64
import binascii
import json
import re
import secrets
import sqlite3
from contextlib import closing
from datetime import datetime
from decimal import Decimal, InvalidOperation
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit


APP_DIR = Path(__file__).resolve().parent
CARRIERS = {"SF": "顺丰速运", "JD": "京东物流"}
CHANNELS = {"DEBIT_CARD", "CREDIT_CARD", "ALIPAY", "WECHAT"}
NEXT_STATUS = {
    "PLACED": "CONFIRMED",
    "CONFIRMED": "PREPARED",
    "PREPARED": "SHIPPED",
    "SHIPPED": "COMPLETED",
}
BUYER_CANCEL = {"PLACED", "CONFIRMED", "PREPARED"}
SELLER_CANCEL = BUYER_CANCEL | {"SHIPPED"}
REFUND_RESULTS = {"REFUND", "RETURN_REFUND"}
SALE_RESULTS = REFUND_RESULTS | {"RETURN", "NO_REFUND"}
MAX_ID = 9_007_199_254_740_991


SCHEMA = """
CREATE TABLE IF NOT EXISTS users (
    id INTEGER PRIMARY KEY, username TEXT NOT NULL UNIQUE, role TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS products (
    id INTEGER PRIMARY KEY, name TEXT NOT NULL, description TEXT NOT NULL,
    category TEXT NOT NULL, price INTEGER NOT NULL,
    stock INTEGER NOT NULL CHECK (stock >= 0), image TEXT NOT NULL DEFAULT ''
);
CREATE TABLE IF NOT EXISTS cart (
    user_id INTEGER REFERENCES users(id), product_id INTEGER REFERENCES products(id),
    quantity INTEGER NOT NULL CHECK (quantity > 0), PRIMARY KEY (user_id, product_id)
);
CREATE TABLE IF NOT EXISTS favorites (
    user_id INTEGER REFERENCES users(id), product_id INTEGER REFERENCES products(id),
    PRIMARY KEY (user_id, product_id)
);
CREATE TABLE IF NOT EXISTS addresses (
    id INTEGER PRIMARY KEY AUTOINCREMENT, user_id INTEGER NOT NULL REFERENCES users(id),
    recipient TEXT NOT NULL, phone TEXT NOT NULL, region TEXT NOT NULL,
    detail TEXT NOT NULL, is_default INTEGER NOT NULL DEFAULT 0 CHECK (is_default IN (0, 1))
);
CREATE UNIQUE INDEX IF NOT EXISTS one_default_address
ON addresses(user_id) WHERE is_default = 1;
CREATE TABLE IF NOT EXISTS orders (
    id INTEGER PRIMARY KEY AUTOINCREMENT, user_id INTEGER NOT NULL REFERENCES users(id),
    status TEXT NOT NULL, payment_status TEXT, amount INTEGER NOT NULL,
    address_snapshot TEXT, created_at TEXT NOT NULL,
    CHECK (status IN ('PLACED', 'CONFIRMED', 'PREPARED', 'SHIPPED', 'COMPLETED', 'CANCELLED')),
    CHECK (payment_status IN ('PENDING_PAYMENT', 'PAID'))
);
CREATE TABLE IF NOT EXISTS order_items (
    order_id INTEGER REFERENCES orders(id), product_id INTEGER REFERENCES products(id),
    name TEXT NOT NULL, quantity INTEGER NOT NULL, unit_price INTEGER NOT NULL, image TEXT NOT NULL,
    PRIMARY KEY (order_id, product_id)
);
CREATE TABLE IF NOT EXISTS payments (
    id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER NOT NULL REFERENCES orders(id),
    request_id TEXT NOT NULL, channel TEXT NOT NULL, amount INTEGER NOT NULL,
    result TEXT NOT NULL CHECK (result IN ('SUCCESS', 'FAILURE')), created_at TEXT NOT NULL,
    UNIQUE (order_id, request_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS one_successful_payment
ON payments(order_id) WHERE result = 'SUCCESS';
CREATE TABLE IF NOT EXISTS refunds (
    order_id INTEGER PRIMARY KEY REFERENCES orders(id), amount INTEGER NOT NULL,
    created_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS shipments (
    order_id INTEGER PRIMARY KEY REFERENCES orders(id),
    carrier_code TEXT NOT NULL, tracking_no TEXT NOT NULL,
    UNIQUE (carrier_code, tracking_no)
);
CREATE TABLE IF NOT EXISTS shipping_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER NOT NULL REFERENCES shipments(order_id),
    event_time TEXT NOT NULL, label TEXT NOT NULL, detail TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS after_sales (
    id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER NOT NULL, product_id INTEGER NOT NULL,
    title TEXT NOT NULL, description TEXT NOT NULL, images TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('SUBMITTED', 'NEGOTIATING', 'CLOSED')),
    result TEXT, note TEXT NOT NULL DEFAULT '', refund_amount INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL, updated_at TEXT NOT NULL,
    FOREIGN KEY (order_id, product_id) REFERENCES order_items(order_id, product_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS one_open_after_sale
ON after_sales(order_id, product_id) WHERE status <> 'CLOSED';
CREATE TABLE IF NOT EXISTS order_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT, order_id INTEGER NOT NULL REFERENCES orders(id),
    status TEXT NOT NULL, actor_role TEXT NOT NULL, event_time TEXT NOT NULL
);
"""

PRODUCTS = [
    (1, "便携骑行车灯", "三档亮度，USB 充电，附可拆卸车把支架。", "骑行装备", 5900, 12),
    (2, "骑行保温水壶", "双层保温壶身，适配常用自行车水壶架。", "骑行装备", 2990, 16),
    (3, "城市通勤尾包", "防泼水面料，适合收纳工具和备用内胎。", "收纳配件", 7900, 8),
    (4, "折叠维修工具", "六角扳手和常用批头一体收纳，外出便于携带。", "维修工具", 4200, 9),
    (5, "轻量骑行头盔", "多孔通风，旋钮式头围调节，带有可拆衬垫。", "骑行装备", 12900, 5),
    (6, "迷你便携打气筒", "适配美嘴与法嘴，附随车固定夹。", "维修工具", 4900, 10),
]
USERS = [(1, "buyer", "buyer"), (2, "other", "buyer"), (3, "admin", "seller")]


class ApiError(Exception):
    def __init__(self, status, message):
        super().__init__(message)
        self.status = status


def now():
    return datetime.now().astimezone().isoformat(timespec="seconds")


def open_database(path):
    db = sqlite3.connect(path, timeout=10, isolation_level=None)
    db.row_factory = sqlite3.Row
    db.execute("PRAGMA foreign_keys = ON")
    return db


def initialize(path):
    path.parent.mkdir(parents=True, exist_ok=True)
    with closing(open_database(path)) as db:
        db.execute("PRAGMA journal_mode = WAL")
        db.executescript(SCHEMA)
        db.execute("BEGIN IMMEDIATE")
        with db:
            db.executemany("INSERT OR IGNORE INTO users VALUES (?, ?, ?)", USERS)
            db.executemany(
                "INSERT OR IGNORE INTO products(id,name,description,category,price,stock)"
                " VALUES (?, ?, ?, ?, ?, ?)",
                PRODUCTS,
            )


def string_field(body, key, label, max_length):
    value = body.get(key)
    if not isinstance(value, str) or not value.strip() or len(value.strip()) > max_length:
        raise ApiError(400, f"请填写{label}（最多 {max_length} 字）")
    return value.strip()


def positive_ids(body):
    items = body.get("productIds")
    if (
        not isinstance(items, list) or not items or len(items) > 100
        or any(type(item) is not int or not 1 <= item <= MAX_ID for item in items)
        or len(items) != len(set(items))
    ):
        raise ApiError(400, "请选择商品，每件商品只选一次")
    return items


def checked_images(value):
    if not isinstance(value, list) or len(value) > 3:
        raise ApiError(400, "最多上传 3 张图片")
    for url in value:
        if not isinstance(url, str) or len(url) > 950_000:
            raise ApiError(400, "单张图片大小不能超过 700 KB")
        mime, sep, encoded = url.partition(";base64,")
        if not sep or mime not in {"data:image/png", "data:image/jpeg", "data:image/webp"}:
            raise ApiError(400, "请选择 PNG、JPEG 或 WebP 图片")
        try:
            image = base64.b64decode(encoded, validate=True)
        except (binascii.Error, ValueError):
            raise ApiError(400, "图片无法读取，请重新选择") from None
        valid_type = {
            "data:image/png": image.startswith(b"\x89PNG\r\n\x1a\n"),
            "data:image/jpeg": image.startswith(b"\xff\xd8\xff"),
            "data:image/webp": image.startswith(b"RIFF") and image[8:12] == b"WEBP",
        }[mime]
        if not valid_type or len(image) > 700_000:
            raise ApiError(400, "图片格式错误或大小超过 700 KB")
    return value


def cents_from_amount(value):
    try:
        amount = Decimal(str(value))
    except (InvalidOperation, ValueError):
        raise ApiError(400, "退款金额须为有效金额") from None
    if not amount.is_finite() or not 0 <= amount <= 1_000_000:
        raise ApiError(400, "退款金额须为非负金额，最多两位小数")
    rounded = amount.quantize(Decimal("0.01"))
    if amount != rounded:
        raise ApiError(400, "退款金额须为非负金额，最多两位小数")
    return int(rounded * 100)


class Shop:
    def __init__(self, db, actor=None):
        self.db = db
        self.actor = actor

    @property
    def buyer_id(self):
        return self.actor["id"]

    def products(self, params, body):
        return [
            {
                "id": row["id"], "name": row["name"], "description": row["description"],
                "category": row["category"], "price": row["price"] / 100,
                "stock": row["stock"], "image": row["image"],
            }
            for row in self.db.execute("SELECT * FROM products ORDER BY id")
        ]

    def customer_state(self, params, body):
        return {
            "products": self.products(params, body),
            "favorites": [
                row["product_id"] for row in self.db.execute(
                    "SELECT product_id FROM favorites WHERE user_id = ? ORDER BY product_id",
                    (self.buyer_id,),
                )
            ],
            "cart": [
                {"productId": row["product_id"], "quantity": row["quantity"]}
                for row in self.db.execute(
                    "SELECT product_id, quantity FROM cart WHERE user_id = ? ORDER BY product_id",
                    (self.buyer_id,),
                )
            ],
            "addresses": self.addresses(params, body),
            "orders": self.orders(params, body),
            "afterSales": self.sales(params, body),
        }

    def seller_state(self, params, body):
        return {"orders": self.orders(params, body), "afterSales": self.sales(params, body)}

    def product_row(self, product_id):
        row = self.db.execute("SELECT * FROM products WHERE id = ?", (product_id,)).fetchone()
        if row is None:
            raise ApiError(404, "没有找到该商品")
        return row

    def add_favorite(self, params, body):
        product_id = int(params["product_id"])
        self.product_row(product_id)
        self.db.execute("INSERT OR IGNORE INTO favorites VALUES (?, ?)", (self.buyer_id, product_id))

    def remove_favorite(self, params, body):
        self.db.execute(
            "DELETE FROM favorites WHERE user_id = ? AND product_id = ?",
            (self.buyer_id, params["product_id"]),
        )

    def set_cart(self, params, body):
        product = self.product_row(int(params["product_id"]))
        quantity = body.get("quantity")
        if type(quantity) is not int or not 0 <= quantity <= product["stock"]:
            raise ApiError(400, "请选择库存范围内的购买数量")
        if quantity == 0:
            self.db.execute(
                "DELETE FROM cart WHERE user_id = ? AND product_id = ?", (self.buyer_id, product["id"])
            )
            return
        self.db.execute(
            "INSERT INTO cart VALUES (?, ?, ?) ON CONFLICT(user_id, product_id)"
            " DO UPDATE SET quantity = excluded.quantity",
            (self.buyer_id, product["id"], quantity),
        )

    def cart_products(self, product_ids):
        items = []
        for product_id in product_ids:
            row = self.db.execute(
                "SELECT products.*, cart.quantity FROM cart JOIN products"
                " ON products.id = cart.product_id WHERE cart.user_id = ? AND products.id = ?",
                (self.buyer_id, product_id),
            ).fetchone()
            if row is None:
                raise ApiError(409, "购物车内容已有变化，请刷新后重试")
            items.append(row)
        return items

    def cart_to_favorites(self, params, body):
        items = self.cart_products(positive_ids(body))
        for item in items:
            self.add_favorite({"product_id": item["id"]}, {})
            self.db.execute(
                "DELETE FROM cart WHERE user_id = ? AND product_id = ?", (self.buyer_id, item["id"])
            )

    @staticmethod
    def address_view(row):
        return {
            "id": row["id"], "recipient": row["recipient"], "phone": row["phone"],
            "region": row["region"], "detail": row["detail"], "isDefault": bool(row["is_default"]),
        }

    def addresses(self, params, body):
        return [
            self.address_view(row) for row in self.db.execute(
                "SELECT * FROM addresses WHERE user_id = ? ORDER BY is_default DESC, id",
                (self.buyer_id,),
            )
        ]

    def address_row(self, address_id):
        row = self.db.execute(
            "SELECT * FROM addresses WHERE id = ? AND user_id = ?", (address_id, self.buyer_id)
        ).fetchone()
        if row is None:
            raise ApiError(404, "没有找到该收货地址")
        return row

    @staticmethod
    def address_fields(body):
        recipient = string_field(body, "recipient", "收件人", 30)
        phone = string_field(body, "phone", "收件人电话", 24)
        if not re.fullmatch(r"\+?[0-9][0-9 ()-]{5,22}", phone):
            raise ApiError(400, "请填写有效的收件人电话")
        region = string_field(body, "region", "省市区", 60)
        detail = string_field(body, "detail", "详细地址", 120)
        return recipient, phone, region, detail

    def add_address(self, params, body):
        fields = self.address_fields(body)
        first = not self.db.execute(
            "SELECT 1 FROM addresses WHERE user_id = ? LIMIT 1", (self.buyer_id,)
        ).fetchone()
        default = first or body.get("isDefault") is True
        if default:
            self.db.execute("UPDATE addresses SET is_default = 0 WHERE user_id = ?", (self.buyer_id,))
        address_id = self.db.execute(
            "INSERT INTO addresses(user_id,recipient,phone,region,detail,is_default)"
            " VALUES (?, ?, ?, ?, ?, ?)",
            (self.buyer_id, *fields, default),
        ).lastrowid
        return self.address_view(self.address_row(address_id))

    def edit_address(self, params, body):
        address_id = self.address_row(params["address_id"])["id"]
        self.db.execute(
            "UPDATE addresses SET recipient = ?, phone = ?, region = ?, detail = ? WHERE id = ?",
            (*self.address_fields(body), address_id),
        )
        if body.get("isDefault") is True:
            return self.default_address(params, body)
        if body.get("isDefault") is False:
            self.db.execute("UPDATE addresses SET is_default = 0 WHERE id = ?", (address_id,))
        return self.address_view(self.address_row(address_id))

    def default_address(self, params, body):
        address_id = self.address_row(params["address_id"])["id"]
        self.db.execute("UPDATE addresses SET is_default = 0 WHERE user_id = ?", (self.buyer_id,))
        self.db.execute("UPDATE addresses SET is_default = 1 WHERE id = ?", (address_id,))
        return self.address_view(self.address_row(address_id))

    def remove_address(self, params, body):
        address_id = self.address_row(params["address_id"])["id"]
        self.db.execute("DELETE FROM addresses WHERE id = ?", (address_id,))

    def order_row(self, order_id):
        row = self.db.execute("SELECT * FROM orders WHERE id = ?", (order_id,)).fetchone()
        if row is None or (self.actor["role"] == "buyer" and row["user_id"] != self.buyer_id):
            raise ApiError(404, "没有找到该订单")
        return row

    def order_items(self, order_id):
        return self.db.execute(
            "SELECT * FROM order_items WHERE order_id = ? ORDER BY product_id", (order_id,)
        ).fetchall()

    def shipment_view(self, order_id):
        row = self.db.execute("SELECT * FROM shipments WHERE order_id = ?", (order_id,)).fetchone()
        if row is None:
            return None
        return {
            "carrierCode": row["carrier_code"], "carrierName": CARRIERS[row["carrier_code"]],
            "trackingNo": row["tracking_no"],
            "events": [
                {"time": event["event_time"], "label": event["label"], "detail": event["detail"]}
                for event in self.db.execute(
                    "SELECT * FROM shipping_events WHERE order_id = ? ORDER BY id DESC", (order_id,)
                )
            ],
        }

    def actions(self, row, shipment):
        status, payment = row["status"], row["payment_status"]
        if self.actor["role"] == "buyer":
            actions = []
            if status in BUYER_CANCEL:
                actions.append("CANCEL")
            if status == "PLACED" and payment == "PENDING_PAYMENT":
                actions.append("PAY")
            if shipment:
                actions.append("TRACK")
            if status == "COMPLETED" and payment == "PAID":
                actions.append("AFTER_SALE")
            return actions
        actions = []
        if status in NEXT_STATUS and payment != "PENDING_PAYMENT":
            actions.append(NEXT_STATUS[status])
        if status in SELLER_CANCEL:
            actions.append("CANCEL")
        return actions

    def order_view(self, row):
        order_id = row["id"]
        payment = self.db.execute(
            "SELECT * FROM payments WHERE order_id = ? AND result = 'SUCCESS'", (order_id,)
        ).fetchone()
        refund = self.db.execute("SELECT * FROM refunds WHERE order_id = ?", (order_id,)).fetchone()
        shipment = self.shipment_view(order_id)
        order_prefix = "C" if row["payment_status"] is not None else "B"
        buyer = self.db.execute("SELECT username FROM users WHERE id = ?", (row["user_id"],)).fetchone()
        return {
            "id": order_id, "orderNo": f"{order_prefix}-{order_id:04d}",
            "status": row["status"], "paymentStatus": row["payment_status"],
            "totalAmount": row["amount"] / 100, "buyerName": buyer["username"],
            "address": json.loads(row["address_snapshot"]) if row["address_snapshot"] else None,
            "items": [
                {
                    "productId": item["product_id"], "name": item["name"], "quantity": item["quantity"],
                    "unitPrice": item["unit_price"] / 100, "image": item["image"],
                }
                for item in self.order_items(order_id)
            ],
            "payment": {"channel": payment["channel"], "amount": payment["amount"] / 100} if payment else None,
            "refund": {"amount": refund["amount"] / 100} if refund else None,
            "shipment": shipment, "allowedActions": self.actions(row, shipment),
            "createdAt": row["created_at"],
        }

    def orders(self, params, body):
        query = "SELECT * FROM orders"
        if self.actor["role"] == "buyer":
            rows = self.db.execute(query + " WHERE user_id = ? ORDER BY id DESC", (self.buyer_id,)).fetchall()
        else:
            rows = self.db.execute(query + " ORDER BY id DESC").fetchall()
        return [self.order_view(row) for row in rows]

    def order_detail(self, params, body):
        return self.order_view(self.order_row(params["order_id"]))

    def log_order(self, order_id, status):
        self.db.execute(
            "INSERT INTO order_events(order_id,status,actor_role,event_time) VALUES (?, ?, ?, ?)",
            (order_id, status, self.actor["role"], now()),
        )

    def order_create(self, params, body):
        items = self.cart_products(positive_ids(body))
        address_id = body.get("deliveryAddressId")
        address = None
        if "deliveryAddressId" in body:
            if type(address_id) is not int or not 1 <= address_id <= MAX_ID:
                raise ApiError(400, "请选择收货地址")
            address = self.address_view(self.address_row(address_id))
        if any(item["quantity"] > item["stock"] for item in items):
            raise ApiError(409, "商品库存有变化，请调整购物车")
        amount = sum(item["price"] * item["quantity"] for item in items)
        order_id = self.db.execute(
            "INSERT INTO orders(user_id,status,payment_status,amount,address_snapshot,created_at)"
            " VALUES (?, 'PLACED', ?, ?, ?, ?)",
            (self.buyer_id, "PENDING_PAYMENT" if address else None, amount,
             json.dumps(address, ensure_ascii=False) if address else None, now()),
        ).lastrowid
        for item in items:
            self.db.execute(
                "INSERT INTO order_items VALUES (?, ?, ?, ?, ?, ?)",
                (order_id, item["id"], item["name"], item["quantity"], item["price"], item["image"]),
            )
            self.db.execute("UPDATE products SET stock = stock - ? WHERE id = ?", (item["quantity"], item["id"]))
            self.db.execute(
                "DELETE FROM cart WHERE user_id = ? AND product_id = ?", (self.buyer_id, item["id"])
            )
        self.log_order(order_id, "PLACED")
        return self.order_view(self.order_row(order_id))

    def pay(self, params, body):
        row = self.order_row(params["order_id"])
        request_id = string_field(body, "requestId", "支付请求标识", 100)
        channel = body.get("channel")
        scenario = body.get("scenario", "SUCCESS")
        if not isinstance(channel, str) or channel not in CHANNELS:
            raise ApiError(400, "请选择受支持的支付方式")
        if not isinstance(scenario, str) or scenario not in {"SUCCESS", "FAILURE"}:
            raise ApiError(400, "请选择正确的模拟结果")
        previous = self.db.execute(
            "SELECT * FROM payments WHERE order_id = ? AND request_id = ?", (row["id"], request_id)
        ).fetchone()
        if previous:
            if previous["channel"] != channel or previous["result"] != scenario:
                raise ApiError(409, "支付请求标识已用于另一笔尝试")
            return {"result": previous["result"], "order": self.order_view(row)}
        if row["status"] != "PLACED" or row["payment_status"] != "PENDING_PAYMENT":
            raise ApiError(409, "订单当前状态不可发起支付")
        self.db.execute(
            "INSERT INTO payments(order_id,request_id,channel,amount,result,created_at) VALUES (?, ?, ?, ?, ?, ?)",
            (row["id"], request_id, channel, row["amount"], scenario, now()),
        )
        if scenario == "SUCCESS":
            self.db.execute("UPDATE orders SET payment_status = 'PAID' WHERE id = ?", (row["id"],))
        return {"result": scenario, "order": self.order_view(self.order_row(row["id"]))}

    def cancel(self, params, body):
        row = self.order_row(params["order_id"])
        if row["status"] == "CANCELLED":
            return self.order_view(row)
        statuses = BUYER_CANCEL if self.actor["role"] == "buyer" else SELLER_CANCEL
        if row["status"] not in statuses:
            raise ApiError(409, "订单已超出当前身份的取消时限")
        for item in self.order_items(row["id"]):
            self.db.execute(
                "UPDATE products SET stock = stock + ? WHERE id = ?", (item["quantity"], item["product_id"])
            )
        if row["payment_status"] == "PAID":
            self.db.execute("INSERT INTO refunds VALUES (?, ?, ?)", (row["id"], row["amount"], now()))
        self.db.execute("UPDATE orders SET status = 'CANCELLED' WHERE id = ?", (row["id"],))
        self.log_order(row["id"], "CANCELLED")
        return self.order_view(self.order_row(row["id"]))

    def shipping_event(self, order_id, label, detail):
        self.db.execute(
            "INSERT INTO shipping_events(order_id,event_time,label,detail) VALUES (?, ?, ?, ?)",
            (order_id, now(), label, detail),
        )

    def send_shipment(self, order_id, body):
        carrier = body.get("carrierCode")
        if not isinstance(carrier, str) or carrier not in CARRIERS:
            raise ApiError(400, "请选择演示快递")
        tracking = string_field(body, "trackingNo", "运单号", 32).upper()
        if not re.fullmatch(r"[A-Z0-9][A-Z0-9-]{3,31}", tracking):
            raise ApiError(400, "运单号须为 4–32 位字母、数字或短横线")
        if self.db.execute(
            "SELECT 1 FROM shipments WHERE carrier_code = ? AND tracking_no = ?", (carrier, tracking)
        ).fetchone():
            raise ApiError(409, "该承运商运单号已用于另一笔订单")
        self.db.execute("INSERT INTO shipments VALUES (?, ?, ?)", (order_id, carrier, tracking))
        self.shipping_event(order_id, "已揽收", f"{CARRIERS[carrier]}已揽收演示包裹")
        self.shipping_event(order_id, "运输中", "演示包裹已离开寄件分拨中心")

    def update_order(self, params, body):
        row = self.order_row(params["order_id"])
        status = body.get("status")
        expected = NEXT_STATUS.get(row["status"])
        if not expected or expected != status:
            raise ApiError(409, "请按顺序推进订单状态")
        if row["payment_status"] == "PENDING_PAYMENT":
            raise ApiError(409, "请等待买家完成支付")
        if status == "SHIPPED" and row["address_snapshot"]:
            self.send_shipment(row["id"], body)
        if status == "COMPLETED" and row["address_snapshot"]:
            self.shipping_event(row["id"], "已签收", "演示包裹已签收")
        self.db.execute("UPDATE orders SET status = ? WHERE id = ?", (status, row["id"]))
        self.log_order(row["id"], status)
        return self.order_view(self.order_row(row["id"]))

    def tracking(self, params, body):
        shipment = self.shipment_view(self.order_row(params["order_id"])["id"])
        if shipment is None:
            raise ApiError(409, "订单发货后才可查询物流")
        return shipment

    @staticmethod
    def sale_view(row):
        return {
            "id": row["id"], "orderId": row["order_id"], "productId": row["product_id"],
            "productName": row["name"], "title": row["title"], "description": row["description"],
            "images": json.loads(row["images"]), "status": row["status"], "result": row["result"],
            "note": row["note"], "refundAmount": row["refund_amount"] / 100,
            "createdAt": row["created_at"], "updatedAt": row["updated_at"],
        }

    @staticmethod
    def sales_query():
        return (
            "SELECT a.*, i.name, o.user_id FROM after_sales a"
            " JOIN order_items i ON i.order_id = a.order_id AND i.product_id = a.product_id"
            " JOIN orders o ON o.id = a.order_id"
        )

    def sales(self, params, body):
        query = self.sales_query()
        if self.actor["role"] == "buyer":
            rows = self.db.execute(query + " WHERE o.user_id = ? ORDER BY a.id DESC", (self.buyer_id,))
        else:
            rows = self.db.execute(query + " ORDER BY a.id DESC")
        return [self.sale_view(row) for row in rows]

    def sale_row(self, sale_id):
        row = self.db.execute(self.sales_query() + " WHERE a.id = ?", (sale_id,)).fetchone()
        if row is None or (self.actor["role"] == "buyer" and row["user_id"] != self.buyer_id):
            raise ApiError(404, "没有找到该售后申请")
        return row

    def sale_detail(self, params, body):
        return self.sale_view(self.sale_row(params["sale_id"]))

    def create_sale(self, params, body):
        order = self.order_row(params["order_id"])
        product_id = int(params["product_id"])
        if order["status"] != "COMPLETED" or order["payment_status"] != "PAID":
            raise ApiError(409, "仅已完成的 C 订单可申请售后")
        if not any(item["product_id"] == product_id for item in self.order_items(order["id"])):
            raise ApiError(404, "该商品不在这笔订单中")
        if self.db.execute(
            "SELECT 1 FROM after_sales WHERE order_id = ? AND product_id = ? AND status <> 'CLOSED'",
            (order["id"], product_id),
        ).fetchone():
            raise ApiError(409, "该商品已有进行中的售后申请")
        title = string_field(body, "title", "售后标题", 80)
        description = string_field(body, "description", "问题描述", 1000)
        images = checked_images(body.get("images", []))
        time = now()
        sale_id = self.db.execute(
            "INSERT INTO after_sales(order_id,product_id,title,description,images,status,created_at,updated_at)"
            " VALUES (?, ?, ?, ?, ?, 'SUBMITTED', ?, ?)",
            (order["id"], product_id, title, description, json.dumps(images), time, time),
        ).lastrowid
        return self.sale_view(self.sale_row(sale_id))

    def check_refund(self, row, result, amount):
        if result not in REFUND_RESULTS:
            if amount:
                raise ApiError(400, "该售后结果无需填写退款金额")
            return
        item = self.db.execute(
            "SELECT quantity, unit_price FROM order_items WHERE order_id = ? AND product_id = ?",
            (row["order_id"], row["product_id"]),
        ).fetchone()
        refunded = self.db.execute(
            "SELECT COALESCE(SUM(refund_amount), 0) AS amount FROM after_sales"
            " WHERE order_id = ? AND product_id = ? AND status = 'CLOSED'",
            (row["order_id"], row["product_id"]),
        ).fetchone()["amount"]
        if not 0 < amount <= item["quantity"] * item["unit_price"] - refunded:
            raise ApiError(400, "退款金额须大于 0，且不能超过商品剩余可退金额")

    def update_sale(self, params, body):
        row = self.sale_row(params["sale_id"])
        status = body.get("status")
        if row["status"] == status:
            return self.sale_view(row)
        if row["status"] == "SUBMITTED" and status == "NEGOTIATING":
            self.db.execute(
                "UPDATE after_sales SET status = ?, updated_at = ? WHERE id = ?", (status, now(), row["id"])
            )
        elif row["status"] == "NEGOTIATING" and status == "CLOSED":
            result = body.get("result")
            if not isinstance(result, str) or result not in SALE_RESULTS:
                raise ApiError(400, "请选择售后结果")
            note = string_field(body, "note", "结案说明", 240)
            amount = cents_from_amount(body.get("refundAmount", 0))
            self.check_refund(row, result, amount)
            self.db.execute(
                "UPDATE after_sales SET status = ?, result = ?, note = ?, refund_amount = ?,"
                " updated_at = ? WHERE id = ?", (status, result, note, amount, now(), row["id"])
            )
        else:
            raise ApiError(409, "请按售后流程操作")
        return self.sale_view(self.sale_row(row["id"]))


BUYER = "/api/customers/me"
ADMIN = "/api/admin"
ORDER_ID = r"(?P<order_id>[1-9][0-9]{0,15})"
PRODUCT_ID = r"(?P<product_id>[1-9][0-9]{0,15})"
ADDRESS_ID = r"(?P<address_id>[1-9][0-9]{0,15})"
SALE_ID = r"(?P<sale_id>[1-9][0-9]{0,15})"

ROUTES = [
    ("GET", "/api/products", None, Shop.products),
    ("GET", BUYER + "/state", "buyer", Shop.customer_state),
    ("GET", ADMIN + "/state", "seller", Shop.seller_state),
    ("PUT", BUYER + f"/favorites/{PRODUCT_ID}", "buyer", Shop.add_favorite),
    ("DELETE", BUYER + f"/favorites/{PRODUCT_ID}", "buyer", Shop.remove_favorite),
    ("PUT", BUYER + f"/cart/items/{PRODUCT_ID}", "buyer", Shop.set_cart),
    ("POST", BUYER + "/cart/to-favorites", "buyer", Shop.cart_to_favorites),
    ("GET", BUYER + "/addresses", "buyer", Shop.addresses),
    ("POST", BUYER + "/addresses", "buyer", Shop.add_address),
    ("PUT", BUYER + f"/addresses/{ADDRESS_ID}", "buyer", Shop.edit_address),
    ("DELETE", BUYER + f"/addresses/{ADDRESS_ID}", "buyer", Shop.remove_address),
    ("PUT", BUYER + f"/addresses/{ADDRESS_ID}/default", "buyer", Shop.default_address),
    ("GET", BUYER + "/orders", "buyer", Shop.orders),
    ("GET", ADMIN + "/orders", "seller", Shop.orders),
    ("POST", BUYER + "/orders", "buyer", Shop.order_create),
    ("GET", BUYER + f"/orders/{ORDER_ID}", "buyer", Shop.order_detail),
    ("GET", ADMIN + f"/orders/{ORDER_ID}", "seller", Shop.order_detail),
    ("POST", BUYER + f"/orders/{ORDER_ID}/cancel", "buyer", Shop.cancel),
    ("POST", ADMIN + f"/orders/{ORDER_ID}/cancel", "seller", Shop.cancel),
    ("POST", BUYER + f"/orders/{ORDER_ID}/payments", "buyer", Shop.pay),
    ("PUT", ADMIN + f"/orders/{ORDER_ID}/status", "seller", Shop.update_order),
    ("GET", BUYER + f"/orders/{ORDER_ID}/tracking", "buyer", Shop.tracking),
    ("GET", ADMIN + f"/orders/{ORDER_ID}/tracking", "seller", Shop.tracking),
    ("POST", BUYER + f"/orders/{ORDER_ID}/items/{PRODUCT_ID}/after-sales", "buyer", Shop.create_sale),
    ("GET", BUYER + "/after-sales", "buyer", Shop.sales),
    ("GET", ADMIN + "/after-sales", "seller", Shop.sales),
    ("GET", BUYER + f"/after-sales/{SALE_ID}", "buyer", Shop.sale_detail),
    ("GET", ADMIN + f"/after-sales/{SALE_ID}", "seller", Shop.sale_detail),
    ("PUT", ADMIN + f"/after-sales/{SALE_ID}/status", "seller", Shop.update_sale),
]
ROUTES = [(method, re.compile(path), role, action) for method, path, role, action in ROUTES]


class RequestHandler(SimpleHTTPRequestHandler):
    def do_GET(self):
        if self.path.startswith("/api/"):
            self.api_request()
        else:
            super().do_GET()

    def do_POST(self):
        self.api_request()

    def do_PUT(self):
        self.api_request()

    def do_DELETE(self):
        self.api_request()

    def send_result(self, code, message, data=None):
        payload = json.dumps({"code": code, "message": message, "data": data}, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(payload)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.end_headers()
        self.wfile.write(payload)

    def json_body(self):
        try:
            size = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            raise ApiError(400, "请求大小无效") from None
        if not 0 <= size <= 3_000_000:
            raise ApiError(413, "请求或图片总大小超出限制")
        if not size:
            return {}
        try:
            body = json.loads(self.rfile.read(size))
        except (json.JSONDecodeError, UnicodeDecodeError):
            raise ApiError(400, "请求格式错误") from None
        if not isinstance(body, dict):
            raise ApiError(400, "请求格式错误")
        return body

    def login(self, body):
        role = body.get("role")
        username = body.get("username") or ("buyer" if role == "buyer" else "admin")
        account = next((user for user in USERS if user[1] == username and user[2] == role), None)
        if not account:
            raise ApiError(400, "请选择有效的演示账号")
        token = secrets.token_urlsafe(28)
        actor = {"id": account[0], "username": account[1], "role": account[2]}
        self.server.sessions[token] = actor
        return {"token": token, **actor}

    def authenticated_actor(self, role):
        if role is None:
            return None
        provider, _, token = self.headers.get("Authorization", "").partition(" ")
        actor = self.server.sessions.get(token) if provider == "Bearer" else None
        if actor is None:
            raise ApiError(401, "请先进入演示账号")
        if actor["role"] != role:
            raise ApiError(403, "当前身份无法使用此功能")
        return actor

    def dispatch_api(self, path):
        if self.command == "GET" and path == "/api/health":
            return {"status": "ok"}
        if self.command == "POST" and path == "/api/session":
            return self.login(self.json_body())
        for method, expression, role, action in ROUTES:
            match = expression.fullmatch(path)
            if method != self.command or match is None:
                continue
            actor = self.authenticated_actor(role)
            body = self.json_body() if method != "GET" else {}
            with closing(open_database(self.server.db_path)) as db:
                db.execute("BEGIN" if method == "GET" else "BEGIN IMMEDIATE")
                with db:
                    return action(Shop(db, actor), match.groupdict(), body)
        raise ApiError(404, "没有找到该接口")

    def api_request(self):
        try:
            data = self.dispatch_api(urlsplit(self.path).path)
        except ApiError as error:
            self.send_result(error.status, str(error))
        except sqlite3.Error as error:
            self.log_error("SQLite request failed: %s", error)
            self.send_result(500, "数据服务暂时无法处理请求")
        else:
            self.send_result(200, "操作成功", data)


def main():
    parser = argparse.ArgumentParser(description="运行挑战需求 C 的本地课程演示")
    parser.add_argument("--port", type=int, default=8080, help="浏览器访问端口")
    parser.add_argument("--db", type=Path, default=APP_DIR / ".demo" / "shop.sqlite3", help="SQLite 数据文件")
    args = parser.parse_args()
    initialize(args.db)
    handler = partial(RequestHandler, directory=str(APP_DIR / "frontend"))
    with ThreadingHTTPServer(("127.0.0.1", args.port), handler) as server:
        server.db_path = args.db
        server.sessions = {}
        print(f"挑战需求 C 课程演示已启动 http://127.0.0.1:{server.server_port}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
