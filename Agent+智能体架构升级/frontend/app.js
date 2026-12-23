"use strict";

const { call } = window.ShopApi;
const view = document.querySelector("#view");
const dialog = document.querySelector("#dialog");
const notice = document.querySelector("#notice");
const navigation = document.querySelector("#navigation");

const buyerPages = { catalog: "商品浏览", favorites: "我的收藏", cart: "购物车", addresses: "地址簿", orders: "我的订单", afterSales: "我的售后" };
const sellerPages = { orders: "订单管理", afterSales: "售后管理" };
const flow = ["PLACED", "CONFIRMED", "PREPARED", "SHIPPED", "COMPLETED"];
const statusLabels = {
  PLACED: "客户下单", CONFIRMED: "商家确认", PREPARED: "备货完成", SHIPPED: "开始发货",
  COMPLETED: "交易完成", CANCELLED: "已取消", PENDING_PAYMENT: "待支付", PAID: "已支付",
  SUBMITTED: "已提交", NEGOTIATING: "协商中", CLOSED: "已结案"
};
const actionLabels = { CONFIRMED: "确认订单", PREPARED: "标记备货完成", SHIPPED: "开始发货", COMPLETED: "标记交易完成" };
const channels = { BANK_CARD: "银行卡（借记卡）", CREDIT_CARD: "信用卡", ALIPAY: "支付宝", WECHAT: "微信支付" };
const carriers = { SF: "顺丰速运", JD: "京东物流" };
const results = { RETURN: "退货", REFUND: "退款", RETURN_AND_REFUND: "退货并退款", CLOSE_ONLY: "无退换退款结案" };
const currency = new Intl.NumberFormat("zh-CN", { style: "currency", currency: "CNY" });
const selectedCart = new Set();

let role = "buyer";
const linkedOrder = new URLSearchParams(location.search).get("order");
let page = linkedOrder ? "orders" : "catalog";
let orderId = null;
let keyword = "";
let state = {};
let busy = false;
let noticeTimeout;

function escapeHtml(value) {
  return String(value ?? "").replace(/[&<>"']/g, char => ({
    "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;"
  })[char]);
}

function money(value) {
  return currency.format(Number(value));
}

function showDate(value) {
  if (!value) return "";
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? escapeHtml(value) : escapeHtml(date.toLocaleString("zh-CN", { hour12: false }));
}

function flash(message, error = false) {
  clearTimeout(noticeTimeout);
  notice.textContent = message;
  notice.classList.toggle("error", error);
  notice.hidden = false;
  noticeTimeout = setTimeout(() => { notice.hidden = true; }, 4300);
}

function chip(value) {
  if (!value) return "";
  const style = ["PENDING_PAYMENT", "SUBMITTED", "NEGOTIATING"].includes(value) ? "pending" :
    value === "CANCELLED" ? "bad" : "";
  return `<span class="chip ${style}">${escapeHtml(statusLabels[value] ?? value)}</span>`;
}

function action(label, name, { id, value, style = "", test = name, disabled = false } = {}) {
  return `<button type="button" class="${style}" data-action="${name}" data-testid="${test}"${id == null ? "" : ` data-id="${id}"`}${value == null ? "" : ` data-value="${escapeHtml(value)}"`}${disabled ? " disabled" : ""}>${escapeHtml(label)}</button>`;
}

function pageHead(title, detail = "", aside = "") {
  return `<div class="page-head"><div><h1>${title}</h1>${detail ? `<p class="muted">${detail}</p>` : ""}</div>${aside}</div>`;
}

function empty(message, button = "") {
  return `<section class="panel"><p class="muted">${message}</p>${button}</section>`;
}

function productById(id) {
  return state.products.find(product => product.id === Number(id));
}

function selectedOrder(id = orderId) {
  return state.orders.find(order => order.id === Number(id));
}

function selectedRows() {
  return state.cart.filter(item => selectedCart.has(item.productId));
}

function sumItems(rows) {
  return rows.reduce((sum, item) => sum + Math.round(item.price * 100) * item.quantity, 0) / 100;
}

async function refresh() {
  try { state = await window.ShopApi.load(role); }
  catch (error) {
    if (!window.ShopApi.token(role)) { promptLogin(role); return; }
    throw error;
  }
  if (role === "buyer") {
    const available = new Set(state.cart.map(item => item.productId));
    for (const id of selectedCart) if (!available.has(id)) selectedCart.delete(id);
  }
  render();
}

function render() {
  const pages = role === "buyer" ? buyerPages : sellerPages;
  document.querySelectorAll("[data-role]").forEach(button => {
    button.setAttribute("aria-pressed", String(button.dataset.role === role));
  });
  navigation.innerHTML = Object.entries(pages).map(([key, label]) =>
    `<button type="button" data-nav="${key}" data-testid="nav-${key}" ${page === key ? 'aria-current="page"' : ""}>${label}${key === "cart" && state.cart.length ? `<span class="nav-count">${state.cart.length}</span>` : ""}</button>`
  ).join("");
  view.innerHTML = {
    catalog: renderCatalog, favorites: renderFavorites, cart: renderCart,
    addresses: renderAddresses, orders: renderOrders, afterSales: renderAfterSales
  }[page]();
}

function renderCatalog() {
  const products = state.products.filter(product =>
    [product.name, product.description, product.categoryName].join(" ").toLowerCase().includes(keyword.toLowerCase()));
  return `
    <section class="hero">
      <div><p class="eyebrow">骑行装备</p><h1>城市骑行好物</h1><p>用下单手机号登录，在「我的订单」查看智能购物助手代下的订单。</p></div>
      <div class="hero-image"><img src="img/product-bike.svg" alt="通勤自行车插图"></div>
    </section>
    <div class="row between catalog-head">
      <h2>商品浏览 <span class="chip neutral">${products.length} 件</span></h2>
      <form class="search" data-form="search">
        <input type="search" name="keyword" aria-label="搜索商品" placeholder="搜索商品" value="${escapeHtml(keyword)}">
        <button class="secondary" type="submit">搜索</button>
      </form>
    </div>
    ${products.length ? `<section class="grid">${products.map(productCard).join("")}</section>` : empty("没有匹配的商品。")}
  `;
}

function productCard(product) {
  const favorites = state.favorites.includes(product.id);
  return `<article class="product" data-testid="product-${product.id}">
    <div class="product-image">${/^\/img\/p[1-6]\.svg$/.test(product.imageUrl) ? `<img src="${product.imageUrl}" alt="${escapeHtml(product.name)}">` : `<span class="product-art art-${product.id % 6 || 6}" aria-hidden="true"></span>`}</div>
    <div class="product-body">
      <h3>${escapeHtml(product.name)}</h3>
      <p class="muted">${escapeHtml(product.description)}</p>
      <div class="row between"><span class="price">${money(product.price)}</span><span class="stock">库存 ${product.stock}</span></div>
      <div class="actions">
        ${action(product.stock > 0 ? "加入购物车" : "库存不足", "add-cart", { id: product.id, disabled: product.stock < 1, test: `add-${product.id}` })}
        ${action(favorites ? "取消收藏" : "收藏", "favorite", { id: product.id, style: "secondary", test: `favorite-${product.id}` })}
      </div>
    </div>
  </article>`;
}

function renderFavorites() {
  const favorites = state.products.filter(product => state.favorites.includes(product.id));
  return pageHead("我的收藏") + (favorites.length
    ? `<section class="grid">${favorites.map(productCard).join("")}</section>`
    : empty("还没有收藏商品。", action("去浏览", "shop", { style: "link" })));
}

function renderCart() {
  const rows = state.cart;
  const chosen = selectedRows();
  return pageHead("购物车", "选择这次要购买或转入收藏的商品。") + (rows.length ? `
    <div class="columns cart-layout">
      <section class="panel">
        <div class="row between"><h2>商品清单</h2><span class="chip neutral">已选 ${chosen.length} 种</span></div>
        ${rows.map(item => {
          const product = { ...item, id: item.productId };
          return `<div class="list-row" data-testid="cart-${product.id}">
            <input type="checkbox" aria-label="选择${escapeHtml(product.name)}" data-select-cart="${product.id}" ${selectedCart.has(product.id) ? "checked" : ""}>
            <div><h3>${escapeHtml(product.name)}</h3><span class="muted">${money(product.price)} / 件</span></div>
            <label class="inline">数量 <input type="number" data-quantity="${product.id}" aria-label="${escapeHtml(product.name)}数量" min="1" max="${product.stock}" value="${item.quantity}"></label>
            ${action("移除", "remove-cart", { id: product.id, style: "link" })}
          </div>`;
        }).join("")}
      </section>
      <aside class="panel cart-totals">
        <h2>结算信息</h2>
        <div class="row between"><span class="muted">已选 ${chosen.length} 种</span><strong class="price">${money(sumItems(chosen))}</strong></div>
        <div class="actions">
          ${action("去结算", "checkout", { disabled: !chosen.length })}
          ${action("将所选转入收藏", "move-favorites", { style: "secondary", disabled: !chosen.length })}
        </div>
      </aside>
    </div>
  ` : empty("购物车还没有商品。", action("去浏览", "shop", { style: "link" })));
}

function addressLine(address) {
  return `${escapeHtml(address.region)} ${escapeHtml(address.detailAddress)}`;
}

function renderAddresses() {
  const addresses = state.addresses;
  return pageHead("地址簿", "可保存多个收货地址，结算时优先选中默认地址。", action("新增地址", "add-address")) + (addresses.length ? `
    <section class="grid">${addresses.map(address => `
      <article class="address ${address.isDefault ? "active" : ""}" data-testid="address-${address.id}">
        <div class="row between"><h3>${escapeHtml(address.receiverName)}</h3>${address.isDefault ? '<span class="chip">默认地址</span>' : ""}</div>
        <p>${escapeHtml(address.receiverPhone)}<br>${addressLine(address)}</p>
        <div class="actions">
          ${action("编辑", "edit-address", { id: address.id, style: "secondary" })}
          ${address.isDefault ? "" : action("设为默认", "default-address", { id: address.id, style: "secondary" })}
          ${action("删除", "remove-address", { id: address.id, style: "link" })}
        </div>
      </article>`).join("")}
    </section>` : empty("暂无收货地址。"));
}

function renderOrders() {
  const isBuyer = role === "buyer";
  const intro = isBuyer ? "查看支付、订单处理和配送进度。" : "处理已支付订单，备货后录入运单并发货。";
  const picked = selectedOrder() ?? state.orders.find(o=>o.orderNo===linkedOrder) ?? state.orders[0];
  return pageHead(isBuyer ? "我的订单" : "订单管理", intro, action("刷新订单","refresh-orders",{style:"secondary"})) + (picked ? `
    <div class="columns">
      <section class="order-list" aria-label="订单列表">${state.orders.map(order => `
        <button type="button" class="order-selector" data-action="select-order" data-id="${order.id}" data-testid="order-${order.id}" aria-pressed="${order.id === picked.id}">
          <span class="row between"><strong>${escapeHtml(order.orderNo)}</strong><strong>${money(order.totalAmount)}</strong></span>
          <span class="row wrap">${order.orderNo.startsWith("AG10-") ? '<span class="chip source">智能体下单</span>' : ""}${chip(order.status)}${chip(order.paymentStatus)}</span>
        </button>`).join("")}</section>
      ${orderDetails(picked)}
    </div>` : empty(isBuyer ? "暂无订单。" : "暂无待处理订单。"));
}

function orderDetails(order) {
  const options = new Set(order.allowedActions);
  const isBuyer = role === "buyer";
  const controls = [];
  if (options.has("PAY")) controls.push(action("前往支付", "pay", { id: order.id }));
  if (options.has("SIGN")) controls.push(action("模拟签收", "sign", { id: order.id }));
  if (options.has("TRACK")) controls.push(action("查看物流", "track", { id: order.id, style: "secondary" }));
  for (const step of flow) {
    if (options.has(step)) controls.push(action(actionLabels[step], "advance", { id: order.id, value: step, test: `step-${step}` }));
  }
  if (options.has("CANCELLED")) controls.push(action("取消订单", "cancel-order", { id: order.id, style: "danger" }));
  const stepIndex = flow.indexOf(order.status);
  const shipment = order.shipment;
  return `<article class="order-main" data-testid="order-detail">
    <div class="row between wrap"><div><p class="eyebrow">${order.orderNo.startsWith("AG10-") ? "智能购物助手 · 订单详情" : "商城订单详情"}</p><h2>${escapeHtml(order.orderNo)}</h2></div>
      <div class="row">${chip(order.status)}${chip(order.paymentStatus)}</div></div>
    ${order.status !== "CANCELLED" ? `<ol class="timeline">${flow.map((step, index) =>
      `<li class="${index <= stepIndex ? "done" : ""} ${index === stepIndex ? "current" : ""}">${statusLabels[step]}</li>`
    ).join("")}</ol>` : '<p class="hint">订单已取消。</p>'}
    ${!isBuyer && order.status === "PLACED" && order.paymentStatus === "PENDING_PAYMENT"
      ? '<p class="hint">等待买家支付，支付成功后可确认订单。</p>' : ""}
    ${order.paymentStatus === "PENDING_PAYMENT" && order.status === "PLACED" ? '<p class="hint">请在下单后 24 小时内支付，超时将自动取消并退回库存。</p>' : ""}
    ${order.paymentStatus && !order.deliveryAddress && order.status!=="CANCELLED" ? `<div class="hint">发货前需补充收货地址。 ${isBuyer ? action("补填地址","supply",{id:order.id}) : ""}</div>` : ""}
    <div class="summary-grid">
      <div class="summary"><span class="muted">订单合计</span><strong class="price">${money(order.totalAmount)}</strong></div>
      <div class="summary"><span class="muted"> ${order.paymentStatus ? "支付记录" : "交易地点"}</span><strong>${order.paymentStatus ? statusLabels[order.paymentStatus] + (order.paymentChannel ? " · " + escapeHtml(channels[order.paymentChannel]) : "") + (order.paidAt ? " · " + showDate(order.paidAt) : "") : escapeHtml(order.tradePlace)}</strong></div>
      ${order.deliveryAddress ? `<div class="summary"><span class="muted">下单时的收货地址</span><strong>${escapeHtml(order.deliveryAddress.receiverName)} · ${escapeHtml(order.deliveryAddress.receiverPhone)}</strong><span>${addressLine(order.deliveryAddress)}</span></div>` : ""}
      ${shipment ? `<div class="summary"><span class="muted">配送单</span><strong>${escapeHtml(shipment.carrierName ?? carriers[shipment.carrierCode])} · ${escapeHtml(shipment.trackingNo)}</strong><span>${shipment.signed ? "已签收" : "运输中"} · ${showDate(shipment.updatedAt)}</span></div>` : ""}
      ${order.refundSummary ? `<div class="summary"><span class="muted">整单模拟退款</span><strong>${money(order.refundSummary.amount)}</strong></div>` : ""}
    </div>
    ${controls.length ? `<div class="actions">${controls.join("")}</div>` : ""}
    <h3>商品明细</h3>
    ${order.items.map(item => {
      const opening = state.afterSales.find(entry => entry.orderId === order.id && entry.productId === item.productId && entry.status !== "CLOSED");
      const closed = state.afterSales.find(entry => entry.orderId === order.id && entry.productId === item.productId && entry.status === "CLOSED");
      const canApply = isBuyer && options.has("AFTER_SALE") && !opening;
      return `<div class="item-line row between">
        <div><strong>${escapeHtml(item.name)}</strong><p class="muted">${money(item.price)} × ${item.quantity}</p>${closed ? `<small>最近售后 · ${escapeHtml(results[closed.resultType])} · 已结案</small>` : ""}</div>
        ${canApply ? action("申请售后", "apply-case", { id: order.id, value: item.productId, style: "secondary", test: `apply-${item.productId}` }) : opening ? chip(opening.status) : ""}
      </div>`;
    }).join("")}
  </article>`;
}

function renderAfterSales() {
  if (!state.afterSales.length) return pageHead(role === "buyer" ? "我的售后" : "售后管理") + empty("暂无售后申请。");
  return pageHead(role === "buyer" ? "我的售后" : "售后管理", role === "buyer" ? "查看商品级申请和商家登记的协商结果。" : "线下协商后，在此记录处理结果。") +
    `<section class="grid">${state.afterSales.map(entry => `
      <article class="case-card" data-testid="case-${entry.id}">
        <div class="row between wrap"><span class="eyebrow">售后单 #${entry.id}</span>${chip(entry.status)}</div>
        <h2>${escapeHtml(entry.title)}</h2>
        <p class="muted">${escapeHtml(entry.productName)} · ${escapeHtml(selectedOrder(entry.orderId)?.orderNo ?? "")}</p>
        ${entry.resultType ? `<p><strong>${escapeHtml(results[entry.resultType])}</strong>${entry.refundAmount ? " · 模拟退款 " + money(entry.refundAmount) : ""}</p>` : ""}
        <div class="actions">
          ${action("查看详情", "case-detail", { id: entry.id, style: "secondary" })}
          ${role === "seller" && entry.status === "SUBMITTED" ? action("开始协商", "negotiate", { id: entry.id }) : ""}
          ${role === "seller" && entry.status === "NEGOTIATING" ? action("登记处理结果", "resolve", { id: entry.id }) : ""}
        </div>
      </article>`).join("")}</section>`;
}

function openDialog(title, contents) {
  dialog.innerHTML = `<div class="dialog-head row between"><h2 id="dialog-title">${escapeHtml(title)}</h2>
    ${action("关闭", "close-dialog", { style: "secondary" })}</div>${contents}`;
  if (!dialog.open) dialog.showModal();
}

function dialogForm(name, fields, actions, id) {
  return `<form class="dialog-body" data-form="${name}"${id == null ? "" : ` data-id="${id}"`}>
    ${fields}<p class="form-error" role="alert" hidden></p>
    <div class="actions">${actions}</div>
  </form>`;
}

function submit(label, test, value = "") {
  return `<button type="submit" value="${value}" data-testid="${test}">${label}</button>`;
}

function inputField(label, name, { value = "", maxlength = 120, type = "text", full = false, required = true } = {}) {
  return `<label class="field${full ? " full" : ""}">${label}
    <input type="${type}" name="${name}" maxlength="${maxlength}" value="${escapeHtml(value)}" ${required ? "required" : ""}>
  </label>`;
}

function addressDialog(id, pendingOrder = null) {
  const address = state.addresses.find(item => item.id === id) ?? {};
  openDialog(id ? "编辑收货地址" : "新增收货地址", dialogForm("address", `
    ${pendingOrder ? `<input type="hidden" name="pendingOrder" value="${pendingOrder}">` : ""}
    <div class="form-grid">
      ${inputField("收件人", "receiverName", { value: address.receiverName, maxlength: 30 })}
      ${inputField("联系电话", "receiverPhone", { value: address.receiverPhone, maxlength: 20, type: "tel" })}
      ${inputField("省市区", "region", { value: address.region, maxlength: 60, full: true })}
      ${inputField("详细地址", "detailAddress", { value: address.detailAddress, full: true })}
      <label class="inline full"><input type="checkbox" name="isDefault" ${address.isDefault ? "checked" : ""}>设为默认地址</label>
    </div>`, submit("保存地址", "save-address"), id));
}

function checkoutDialog() {
  if (!state.addresses.length) {
    openDialog("添加收货地址", `<div class="dialog-body"><p>请先新增一个收货地址，再回购物车结算。</p>
      <div class="actions">${action("去地址簿", "go-addresses")}</div></div>`);
    return;
  }
  const rows = selectedRows();
  openDialog("确认订单", dialogForm("checkout", `
    <div class="row between"><span>已选 ${rows.length} 种商品</span><strong class="price">${money(sumItems(rows))}</strong></div>
    <h3>选择收货地址</h3>
    ${state.addresses.map(address => `<label class="choice">
      <input type="radio" name="deliveryAddressId" value="${address.id}" ${address.isDefault ? "checked" : ""} required>
      <span><strong>${escapeHtml(address.receiverName)}</strong> ${address.isDefault ? '<span class="chip">默认</span>' : ""}
        <small>${escapeHtml(address.receiverPhone)} · ${addressLine(address)}</small></span></label>`).join("")}
    `, submit("提交订单", "submit-order")));
}

function payDialog(id) {
  const order = selectedOrder(id);
  openDialog("选择模拟支付方式", dialogForm("payment", `
    <div class="row between"><span>${escapeHtml(order.orderNo)}</span><strong class="pay-amount">${money(order.totalAmount)}</strong></div>
    <div class="form-grid">${Object.entries(channels).map(([code, name], index) =>
      `<label class="choice"><input type="radio" name="channel" value="${code}" ${index === 0 ? "checked" : ""} required>${name}</label>`
    ).join("")}</div><p class="hint">仅使用课程模拟结果，无需填写银行卡号或付款凭据。</p>
  `, submit("模拟支付失败", "pay-failure", "FAIL") + submit("模拟支付成功", "pay-success", "SUCCESS"), id));
}

function shipDialog(id) {
  openDialog("录入运单并发货", dialogForm("ship", `
    <label class="field">快递承运商<select name="carrierCode">${Object.entries(carriers).map(([code, name]) =>
      `<option value="${code}">${name}</option>`).join("")}</select></label>
    ${inputField("模拟运单号", "trackingNo", { maxlength: 32 })}
    <p class="hint">保存运单后，买家即可查询模拟物流轨迹。</p>
  `, submit("确认发货", "submit-ship"), id));
}

function trackDialog(shipment) {
  openDialog("物流轨迹", `<div class="dialog-body">
    <div class="row between wrap"><div><h3>${escapeHtml(shipment.carrierName ?? carriers[shipment.carrierCode])}</h3>
      <p class="muted">运单 ${escapeHtml(shipment.trackingNo)}</p></div><span class="chip">模拟物流</span></div>
    <p class="muted">最后更新 ${showDate(shipment.updatedAt)}</p><ol class="track">${shipment.nodes.map(event =>
      `<li><strong>${escapeHtml(event.description)}</strong><p>${escapeHtml(shipment.carrierName)}</p><small>${showDate(event.occurredAt)}</small></li>`
    ).join("")}</ol></div>`);
}

function applyDialog(id, productId) {
  const item = selectedOrder(id).items.find(row => row.productId === productId);
  openDialog("申请商品售后", dialogForm("apply", `
    <div class="summary"><strong>${escapeHtml(item.name)}</strong><span class="muted">仅关联这条订单明细</span></div>
    <input type="hidden" name="productId" value="${productId}">
    ${inputField("问题标题", "title", { maxlength: 80 })}
    <label class="field">问题描述<textarea required name="description" maxlength="1000"></textarea></label>
    <label class="field">问题图片 <small>最多 3 张 JPG、PNG 或 WebP，每张不超过 700 KB</small>
      <input type="file" name="images" accept="image/jpeg,image/png,image/webp" multiple>
    </label>
    <div class="attachment" id="file-preview"></div>
  `, submit("提交售后", "submit-case"), id));
}

async function caseDetail(id) {
  const entry = state.afterSales.find(item => item.id === id);
  const images = await Promise.all(entry.images.map(file => window.ShopApi.image(role, file.url)));
  dialog.addEventListener("close", () => images.forEach(url => URL.revokeObjectURL(url)), { once: true });
  openDialog("售后详情", `<div class="dialog-body">
    <div class="row between wrap"><h3>${escapeHtml(entry.title)}</h3>${chip(entry.status)}</div>
    <p class="muted">${escapeHtml(entry.productName)} · ${escapeHtml(selectedOrder(entry.orderId)?.orderNo ?? "")}</p>
    <p>${escapeHtml(entry.description)}</p>
    <div class="attachment">${images.map(image =>
      `<img class="thumb" src="${escapeHtml(image)}" alt="售后申请图片">`).join("")}</div>
    ${entry.resultType ? `<div class="summary"><h3>${escapeHtml(results[entry.resultType])}</h3>
      <p>${escapeHtml(entry.merchantRemark)}</p>${entry.refundAmount ? `<p>模拟退款 <strong>${money(entry.refundAmount)}</strong></p>` : ""}</div>` : ""}
  </div>`);
}

function resolveDialog(id) {
  openDialog("登记售后处理结果", dialogForm("resolve", `
    <label class="field">协商结果<select name="result">
      ${Object.entries(results).map(([code, name]) => `<option value="${code}">${name}</option>`).join("")}</select></label>
    <label class="field" id="refund-field" hidden>模拟退款金额
      <input type="number" name="refundAmount" min=".01" step=".01" disabled>
    </label>
    <label class="field">结案说明<textarea name="note" maxlength="240" required></textarea></label>
  `, submit("确认结案", "submit-resolution"), id));
}

function confirmation(title, detail, name, id, label) {
  openDialog(title, dialogForm(name, `<p>${detail}</p>`, submit(label, name + "-confirm"), id));
}

async function go(next) {
  const available = role === "buyer" ? buyerPages : sellerPages;
  if (!(next in available)) return;
  page = next;
  notice.hidden = true;
  await refresh();
  window.scrollTo({ top: 0 });
}

function phoneDialog() {
  openDialog("手机号登录", dialogForm("phone", `
    <p class="muted">使用智能购物助手下单时填写的手机号，首次登录将自动创建账户。</p>
    ${inputField("手机号", "phone", { maxlength: 11, type: "tel" })}
    <div class="row">${inputField("验证码","code",{maxlength:6})}${action("获取验证码","send-code",{style:"secondary"})}</div>
    <p id="sms" class="hint">课堂模拟短信，仅使用测试号码。验证码 5 分钟有效。</p>
  `,submit("登录并查看订单","phone-login")+action("密码登录","password-form",{style:"link"})));
}
function promptLogin(next) {
  const buyer = next === "buyer";
  openDialog((buyer ? "买家" : "商家") + "登录", dialogForm("login", `
    <input type="hidden" name="role" value="${next}">
    ${inputField("用户名", "username", { value: buyer ? "buyer" : "admin" })}
    ${inputField("密码", "password", { type: "password" })}
    <small>课堂测试账号见部署手册。请勿输入真实支付信息。</small>
  `, submit("登录", "login") + (buyer ? action("手机号登录","phone-form",{style:"secondary"}) : "")));
}

async function switchRole(next) {
  if (!window.ShopApi.token(next)) return promptLogin(next);
  if (role === next && state.orders) return;
  const previous = { role, page, orderId };
  role = next;
  orderId = null;
  try { await go("orders"); }
  catch (error) {
    role = previous.role;
    page = previous.page;
    orderId = previous.orderId;
    throw error;
  }
}

async function cartMutation(id, quantity) {
  if (!quantity) await call("buyer", `/cart/items/${id}`, "DELETE");
  else if (state.cart.some(item => item.productId === id)) await call("buyer", `/cart/items/${id}`, "PUT", { quantity });
  else await call("buyer", "/cart/items", "POST", { productId: id, quantity });
  if (quantity > 0) selectedCart.add(id);
  else selectedCart.delete(id);
  await refresh();
}

async function run(task) {
  if (busy) return;
  busy = true;
  const formError = dialog.querySelector(".form-error");
  if (formError) formError.hidden = true;
  try { await task(); }
  catch (error) {
    if (dialog.open && formError) {
      formError.textContent = error.message || "操作未完成";
      formError.hidden = false;
    } else flash(error.message === "Failed to fetch" ? "未连上课程演示服务，请检查启动窗口。" :
      error.message || "操作未完成", true);
  } finally { busy = false; }
}

document.addEventListener("click", event => {
  const button = event.target.closest("button");
  if (!button || button.type === "submit") return;
  if (button.dataset.action === "close-dialog") { dialog.close(); return; }
  run(async () => {
    if (button.dataset.action === "logout") { window.ShopApi.logout(); location.reload(); return; }
    if (button.dataset.action==="phone-form") return phoneDialog();
    if (button.dataset.action==="password-form") return promptLogin("buyer");
    if (button.dataset.action==="send-code") {
      const result=await window.ShopApi.sendCode(dialog.querySelector('[name="phone"]').value.trim());
      dialog.querySelector("#sms").textContent="模拟短信 · 验证码 "+result.demoCode+"，5 分钟内有效";
      dialog.querySelector('[name="code"]').focus();
      return;
    }
    if (button.dataset.role) { await switchRole(button.dataset.role); return; }
    if (!window.ShopApi.token(role)) return promptLogin(role);
    if (button.dataset.nav) { await go(button.dataset.nav); return; }
    const id = Number(button.dataset.id);
    const value = button.dataset.value;
    switch (button.dataset.action) {
      case "refresh-orders": orderId=null; await refresh(); flash("订单已更新"); break;
      case "supply":
        if(!state.addresses.length){ addressDialog(null,id); break; }
        openDialog("补填收货地址",dialogForm("supply",state.addresses.map(a=>`<label class="choice"><input type="radio" name="addressId" value="${a.id}" required>${escapeHtml(a.receiverName)} · ${addressLine(a)}</label>`).join(""),submit("保存地址","save-supply"),id)); break;
      case "shop": await go("catalog"); break;
      case "add-cart": {
        const item = state.cart.find(row => row.productId === id);
        await cartMutation(id, (item?.quantity ?? 0) + 1);
        flash("已加入购物车");
        break;
      }
      case "remove-cart": await cartMutation(id, 0); flash("已从购物车移除"); break;
      case "favorite": {
        const removing = state.favorites.includes(id);
        await call(role, `/favorites/${id}`, removing ? "DELETE" : "PUT");
        await refresh();
        flash(removing ? "已取消收藏" : "已添加收藏");
        break;
      }
      case "move-favorites": {
        await call(role, "/cart/to-favorites", "POST", { productIds: selectedRows().map(row => row.productId) });
        await refresh();
        flash("所选商品已转入收藏");
        break;
      }
      case "add-address": addressDialog(null); break;
      case "edit-address": addressDialog(id); break;
      case "remove-address": confirmation("删除收货地址", "已下单的收货地址快照会继续保留。", "delete-address", id, "删除地址"); break;
      case "default-address": await call(role, `/addresses/${id}/default`, "PUT"); await refresh(); flash("已更新默认地址"); break;
      case "checkout": checkoutDialog(); break;
      case "go-addresses": dialog.close(); await go("addresses"); break;
      case "select-order": orderId = id; render(); break;
      case "pay": payDialog(id); break;
      case "cancel-order": confirmation("取消订单", "请确认取消这笔订单。如果已支付，系统会记录整单模拟退款。", "cancel-order", id, "确认取消"); break;
      case "advance":
        if (value === "SHIPPED" && selectedOrder(id).deliveryAddress) shipDialog(id);
        else {
          await call(role, `/orders/${id}/status`, "PUT", { status: value });
          await refresh();
          flash(`订单已更新：${statusLabels[value]}`);
        }
        break;
      case "sign":
        await call(role, `/orders/${id}/sign`, "PUT");
        await refresh();
        flash("已模拟签收，交易仍待完成");
        break;
      case "track": trackDialog(await call(role, `/orders/${id}/tracking`)); break;
      case "apply-case": applyDialog(id, Number(value)); break;
      case "case-detail": await caseDetail(id); break;
      case "negotiate": await call(role, `/after-sales/${id}/status`, "PUT", { status: "NEGOTIATING" }); await refresh(); flash("已标记为协商中"); break;
      case "resolve": resolveDialog(id); break;
    }
  });
});

function readImages(files) {
  return Promise.all([...files].map(file => new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(reader.result);
    reader.onerror = () => reject(new Error("无法读取所选图片"));
    reader.readAsDataURL(file);
  })));
}

document.addEventListener("change", event => {
  const input = event.target;
  if (input.dataset.selectCart) {
    const id = Number(input.dataset.selectCart);
    if (input.checked) selectedCart.add(id);
    else selectedCart.delete(id);
    render();
  }
  if (input.dataset.quantity) {
    run(async () => {
      const quantity = Number(input.value);
      if (!Number.isInteger(quantity) || quantity < 1) { render(); flash("请输入有效数量", true); return; }
      await cartMutation(Number(input.dataset.quantity), quantity);
    });
  }
  if (input.name === "result" && input.closest("[data-form=resolve]")) {
    const required = ["REFUND", "RETURN_AND_REFUND"].includes(input.value);
    const group = dialog.querySelector("#refund-field");
    const amount = group.querySelector("input");
    group.hidden = !required;
    amount.disabled = !required;
    amount.required = required;
  }
  if (input.name === "images") {
    run(async () => {
      const preview = dialog.querySelector("#file-preview");
      preview.replaceChildren();
      if (input.files.length > 3 || [...input.files].some(file => file.size > 700000)) {
        input.value = "";
        throw new Error("最多选择 3 张图片，每张不超过 700 KB。");
      }
      for (const img of await readImages(input.files)) {
        const node = document.createElement("img");
        node.src = img;
        node.alt = "待上传问题图片";
        node.className = "thumb";
        preview.append(node);
      }
    });
  }
});

document.addEventListener("submit", event => {
  const form = event.target;
  const name = form.dataset.form;
  if (!name) return;
  event.preventDefault();
  const data = Object.fromEntries(new FormData(form));
  const id = Number(form.dataset.id);
  const submitted = event.submitter?.value;
  run(async () => {
    let message;
    switch (name) {
      case "supply":
        await call("buyer", `/orders/${id}/address`, "POST", {addressId:Number(data.addressId)});
        message="收货地址已补充";break;
      case "phone":
        await window.ShopApi.phoneLogin(data.phone.trim(),data.code.trim());
        role="buyer";page="orders";orderId=null;selectedCart.clear();message="已登录";break;
      case "login":
        await window.ShopApi.login(data.role, { username: data.username, password: data.password });
        role = data.role;
        page = role === "seller" || linkedOrder ? "orders" : "catalog";
        orderId = null;
        selectedCart.clear();
        message = "已登录";
        break;
      case "search": keyword = data.keyword.trim(); render(); return;
      case "address":
        const pending=Number(data.pendingOrder);
        delete data.pendingOrder;
        const saved=await call(role, id ? `/addresses/${id}` : "/addresses", id ? "PUT" : "POST",
          { ...data, isDefault: data.isDefault === "on" });
        if (pending && saved?.id) {
          await call("buyer", `/orders/${pending}/address`, "POST", {addressId:saved.id});
          message = "已补填本单收货地址";
        } else message = "收货地址已保存";
        break;
      case "delete-address": await call(role, `/addresses/${id}`, "DELETE"); message = "地址已删除"; break;
      case "checkout": {
        const order = await call(role, "/orders", "POST", {
          productIds: selectedRows().map(row => row.productId), deliveryAddressId: Number(data.deliveryAddressId)
        });
        orderId = order.id;
        page = "orders";
        message = "订单已提交，等待支付";
        break;
      }
      case "payment": {
        const result = await call(role, `/orders/${id}/payments`, "POST",
          { channel: data.channel, requestId: crypto.randomUUID(), simulateResult: submitted || "SUCCESS" });
        message = result.attempt.result === "SUCCESS" ? "模拟支付成功" : "模拟支付失败，订单仍待支付，可重试";
        break;
      }
      case "cancel-order": await call(role, `/orders/${id}/cancel`, "POST"); message = "订单已取消"; break;
      case "ship":
        await call(role, `/orders/${id}/status`, "PUT", { ...data, status: "SHIPPED" });
        message = "已录入运单并发货";
        break;
      case "apply":
        const upload = new FormData(form);
        if (!form.elements.images.files.length) upload.delete("images");
        await call(role, `/orders/${id}/items/${data.productId}/after-sales`, "POST", upload);
        page = "afterSales";
        message = "商品售后申请已提交";
        break;
      case "resolve":
        await call(role, `/after-sales/${id}/status`, "PUT", {
          status: "CLOSED", resultType: data.result, merchantRemark: data.note, refundAmount: Number(data.refundAmount || 0)
        });
        message = "售后已结案";
        break;
    }
    await refresh();
    dialog.close();
    flash(message);
  });
});

if (window.ShopApi.token(role)) run(refresh); else if (linkedOrder) phoneDialog(); else promptLogin(role);
