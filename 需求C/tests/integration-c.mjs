import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";

const origin = process.env.SHOP_C_ORIGIN || "http://127.0.0.1:8080";
const id = randomUUID().slice(0,8);
const pass = (order, message) => console.log("PASS", order.orderNo || id, message);
async function api(path, token, method="GET", body, expected=200) {
  const headers = token ? { Authorization: "Bearer " + token } : {};
  if (body && !(body instanceof FormData)) {
    headers["Content-Type"] = "application/json";
    body = JSON.stringify(body);
  }
  const r = await fetch(origin + "/api" + path, {method, headers, body});
  assert.equal(r.status, expected, method+" "+path+" "+r.status+" (expected "+expected+")");
  const result = await r.json();
  assert.equal(result.code, expected, result.message);
  return result.data;
}
const account = name => api("/customers/register", null, "POST", {
  username: name+id, password: "local123", phone: "13900001234", defaultTradePlace: "东门"
});
const {token: a} = await account("test");
const {token: b} = await account("other");
const {token: s} = await api("/admin/login", null, "POST", {username:"admin",password:"admin123"});
const buyer = (path,...args) => api("/customers/me"+path,a,...args);
const other = (path,...args) => api("/customers/me"+path,b,...args);
const admin = (path,...args) => api("/admin"+path,s,...args);
const addr = {receiverName:"测试买家",receiverPhone:"13900001234",region:"测试区",detailAddress:"东门一号"};
const one = await buyer("/addresses","POST",addr);
const two = await buyer("/addresses","POST",{...addr,detailAddress:"西门二号"});
assert.ok(one.isDefault && !two.isDefault);
await Promise.all([two,one].map(row => buyer("/addresses/"+row.id+"/default","PUT")));
assert.equal((await buyer("/addresses")).filter(x=>x.isDefault).length,1);
await buyer("/addresses/"+two.id+"/default","PUT");
await other("/addresses/"+two.id,"DELETE",null,404);
const foreign=await other("/addresses","POST",addr);
await buyer("/cart/items","POST",{productId:1,quantity:1});
await buyer("/orders","POST",{productIds:[1],deliveryAddressId:foreign.id},404);
await buyer("/cart/items/1","DELETE");
pass({}, "地址唯一、并发切换默认、他人地址隔离");
const add = productId => buyer("/cart/items","POST",{productId,quantity:1});
const order = async (ids,address=two) => {
  for(const pid of ids) await add(pid);
  return buyer("/orders","POST",{productIds:ids,deliveryAddressId:address.id,totalAmount:0.01});
};
const route = o => "/orders/"+o.id;
const next = (o,status,extra={},code=200) => admin(route(o)+"/status","PUT",{status,...extra},code);
const pay = (o,channel,requestId=randomUUID(),simulateResult="SUCCESS",expected=200) =>
  buyer(route(o)+"/payments","POST",{channel,requestId,simulateResult},expected);
const cancel = (o,code=200) => buyer(route(o)+"/cancel","POST",null,code);
const stock = async pid => (await api("/products/"+pid)).stock;
const png = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=","base64");
async function apply(o,pid,code=200) {
  const form = new FormData();
  form.set("title","配件缺失"); form.set("description","缺少固定架，申请处理");
  for(const name of ["a.png","b.png"]) form.append("images",new Blob([png],{type:"image/png"}),name);
  return buyer(route(o)+"/items/"+pid+"/after-sales","POST",form,code);
}
const main = await order([1,2],one);
assert.equal(main.totalAmount,88.9);
assert.equal(main.paymentStatus,"PENDING_PAYMENT");
await buyer("/addresses/"+one.id,"PUT",{...addr,detailAddress:"新地址"});
await buyer("/addresses/"+one.id,"DELETE");
assert.ok((await buyer(route(main))).deliveryAddress.detailAddress.includes("东门一号"));
await next(main,"CONFIRMED",{},409);
await next(main,"SHIPPED",{carrierCode:"SF",trackingNo:"test"},409);
await apply(main,1,409);
await other(route(main),"GET",null,404);
pass(main,"多商品、非默认地址快照、金额重算、支付前确认与提前售后拦截");
assert.equal((await pay(main,"CREDIT_CARD","bad","FAIL")).attempt.result,"FAILED");
assert.equal((await pay(main,"CREDIT_CARD","bad")).paymentStatus,"PENDING_PAYMENT");
const results=await Promise.all(["good","good","replay"].map(k=>pay(main,"ALIPAY",k)));
assert.ok(results.every(r=>r.paymentStatus==="PAID"&&r.attempt.amount===88.9));
assert.equal(new Set(results.map(r=>r.attempt.requestId)).size,1);
assert.equal((await buyer(route(main))).paymentStatus,"PAID");
pass(main,"失败换渠道、并发重放与成功记录去重");
async function ship(o,carrierCode) {
  await next(o,"CONFIRMED");
  await next(o,"SHIPPED",{},409);
  await next(o,"PREPARED");
  await next(o,"SHIPPED",{carrierCode},400);
  await next(o,"SHIPPED",{trackingNo:"no-carrier"},400);
  assert.equal((await buyer(route(o))).shipment,null);
  const trackingNo=carrierCode+o.id;
  await next(o,"SHIPPED",{carrierCode,trackingNo});
  await cancel(o,409);
  const path=route(o)+"/tracking";
  const track=await buyer(path);
  assert.equal(track.trackingNo,trackingNo);
  assert.deepEqual(track.nodes.map(n=>n.code),["PICKED_UP","IN_TRANSIT"]);
  await other(path,"GET",null,404);
  await next(o,"COMPLETED",{},409);
  for (let i=0; i<2; i++) {
    const signed=await admin(route(o)+"/sign","PUT");
    assert.equal(signed.shipment.signed,true);
    assert.equal(signed.status,"SHIPPED");
  }
  assert.deepEqual((await buyer(path)).nodes.map(n=>n.code),["PICKED_UP","IN_TRANSIT","SIGNED"]);
  await next(o,"COMPLETED");
  assert.equal((await buyer(path)).nodes.at(-1).code,"SIGNED");
  await admin(route(o)+"/cancel","POST",null,409);
  pass(o,carrierCode+" 备货、运单、签收更新、查询权限与取消边界");
}
await ship(main,"SF");
const sale = await apply(main,1);
assert.equal(sale.images.length,2);
await apply(main,1,409);
const salePath=x=>"/after-sales/"+x.id;
await other(salePath(sale),"GET",null,404);
assert.equal((await other("/after-sales")).length,0);
assert.equal((await fetch(origin+sale.images[0].url)).status,401);
const detail=await admin(salePath(sale));
for (const [token,url,code] of [[s,detail.images[0].url,200],[a,sale.images[1].url,200],[b,sale.images[1].url,404]]) {
  const res=await fetch(origin+url,{headers:{Authorization:"Bearer "+token}});
  assert.equal(res.status,code);
  if(code===200)assert.deepEqual(Buffer.from(await res.arrayBuffer()),png);
}
pass(main,"多图上传、商家与买家读回原图、禁止跨用户访问与重复申请");
const negotiate = x=>admin(salePath(x)+"/status","PUT",{status:"NEGOTIATING"});
const close=(x,resultType,refundAmount=0,code=200,merchantRemark="已协商")=>
  admin(salePath(x)+"/status","PUT",{status:"CLOSED",resultType,refundAmount,merchantRemark},code);
await close(sale,"RETURN",0,409);
await negotiate(sale);
await close(sale,"REFUND",60,409);
await close(sale,"REFUND",15);
await close(sale,"REFUND",15,409);
assert.equal((await buyer(route(main))).items[1].refundedAmount,0);
for(const [pid,type,amount] of [[1,"RETURN_AND_REFUND",44],[2,"RETURN",0],[2,"CLOSE_ONLY",0]]) {
  const x=await apply(main,pid);
  await negotiate(x);
  if(pid===1) await close(x,type,44.01,409);
  if(type==="CLOSE_ONLY") await close(x,type,0,400,"");
  await close(x,type,amount);
  assert.equal((await buyer(salePath(x))).resultType,type);
}
const complete=await buyer(route(main));
assert.equal(complete.items[0].refundedAmount,59);
assert.equal(complete.status,"COMPLETED");
pass(main,"四种结案方式、累计退款上限、明细隔离与订单终态");
const jd=await order([3]);
await pay(jd,"WECHAT");
await ship(jd,"JD");
for(const channel of ["BANK_CARD","CREDIT_CARD",null]){
  const before=await stock(4);
  const o=await order([4]);
  if(channel)assert.equal((await pay(o,channel)).paymentStatus,"PAID");
  await cancel(o);
  await cancel(o,409);
  await pay(o,"ALIPAY","late","SUCCESS",409);
  assert.equal(await stock(4),before);
  const record=await buyer(route(o));
  assert.equal(record.status,"CANCELLED");
  assert.equal(record.paymentChannel,channel);
  assert.equal(record.refundSummary?.amount,channel?42:undefined);
  pass(o,channel?channel+" 支付后取消、单次退款与回补":"取消后迟到支付被拒");
}
