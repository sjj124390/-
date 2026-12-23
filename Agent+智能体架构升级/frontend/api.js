"use strict";

window.ShopApi = (() => {
  const scope = { buyer: "/customers/me", seller: "/admin" };
  const key = role => "shopping-c-" + role;
  const token = role => sessionStorage.getItem(key(role));
  async function request(path, role, method = "GET", data) {
    const headers = {};
    if (role && token(role)) headers.Authorization = "Bearer " + token(role);
    const multipart = data instanceof FormData;
    if (data !== undefined && !multipart) headers["Content-Type"] = "application/json";
    const response = await fetch("/api" + path, {
      method, headers, body: multipart ? data : JSON.stringify(data)
    });
    if (role && response.status === 401) sessionStorage.removeItem(key(role));
    const body = await response.json();
    if (!response.ok || body.code !== 200) throw new Error(body.message || "请求未完成");
    return body.data;
  }
  async function login(role, credentials) {
    const path = role === "buyer" ? "/customers/login" : "/admin/login";
    const data = await request(path, null, "POST", credentials);
    sessionStorage.setItem(key(role), data.token);
  }
  async function phoneLogin(phone, code) {
    const data = await request("/customers/phone/login", null, "POST", { phone, code });
    sessionStorage.setItem(key("buyer"), data.token);
  }
  const sendCode = phone => request("/customers/phone/code", null, "POST", { phone });
  const call = (role, path, method, data) => request(scope[role] + path, role, method, data);
  async function catalog() {
    const products = [];
    for (let page = 1; ; page++) {
      const { records, total } = await request("/products?size=100&page=" + page);
      products.push(...records);
      if (!records.length || products.length >= total) return products;
    }
  }
  async function load(role) {
    const get = path => call(role, path);
    const [orders, afterSales] = await Promise.all([get("/orders"), get("/after-sales")]);
    if (role === "seller") return { orders, afterSales };
    const [products, cart, favorites, addresses] = await Promise.all([
      catalog(), get("/cart/items"), get("/favorites"), get("/addresses")
    ]);
    return { orders, afterSales, products, cart, favorites: favorites.map(item => item.id), addresses };
  }
  async function image(role, path) {
    if (!path.startsWith("/api" + scope[role] + "/after-sales/")) throw new Error("图片路径无效");
    const response = await fetch(path, { headers: { Authorization: "Bearer " + token(role) } });
    if (!response.ok) throw new Error("无法读取售后图片");
    return URL.createObjectURL(await response.blob());
  }
  function logout() { Object.keys(scope).forEach(role => sessionStorage.removeItem(key(role))); }
  return { sendCode, phoneLogin, call, load, login, token, logout, image };
})();
