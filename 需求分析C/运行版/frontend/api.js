"use strict";

window.ShopApi = (() => {
  const tokens = new Map();
  const scope = { buyer: "/customers/me", seller: "/admin" };

  async function request(path, { token, method = "GET", data } = {}) {
    const headers = {};
    if (token) headers.Authorization = `Bearer ${token}`;
    if (data !== undefined) headers["Content-Type"] = "application/json";
    const response = await fetch(`/api${path}`, {
      method, headers, body: data === undefined ? undefined : JSON.stringify(data)
    });
    const body = await response.json();
    if (!response.ok || body.code !== 200) {
      const error = new Error(body.message || "请求未完成");
      error.status = response.status;
      throw error;
    }
    return body.data;
  }

  async function session(role) {
    if (!tokens.has(role)) {
      const { token } = await request("/session", { method: "POST", data: { role } });
      tokens.set(role, token);
    }
    return tokens.get(role);
  }

  async function call(role, path, method = "GET", data) {
    try {
      return await request(scope[role] + path, { token: await session(role), method, data });
    } catch (error) {
      if (error.status !== 401) throw error;
      tokens.delete(role);
      return request(scope[role] + path, { token: await session(role), method, data });
    }
  }

  return { call };
})();
