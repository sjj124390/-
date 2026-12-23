const assert = require("node:assert/strict");
const { chromium } = require("playwright");
(async () => {
  const browser = await chromium.launch({channel:"chrome", headless:true});
  const page = await browser.newPage({ viewport:{width:1440,height:1000}, locale:"zh-CN" });
  const errors = [];
  page.on("pageerror",e=>errors.push(e.message));
  page.on("response",r=>{if (r.status()>=400) errors.push(r.status()+" "+r.url())});
  page.setDefaultTimeout(9000);
  const click = async id => {
    await page.waitForFunction(()=>typeof busy==="boolean" && !busy);
    await page.getByTestId(id).first().click();
    await page.waitForFunction(()=>!busy);
  };
  const field = name => page.locator('dialog [name="'+name+'"]');
  const login = async password => {await field("password").fill(password);await click("login")};
  const check = text => page.getByText(text,{exact:false}).first().waitFor({state:"visible"});
  const snap = async name => {
    if (process.env.SCREEN_DIR) await page.screenshot({path:process.env.SCREEN_DIR+"/"+name+".png",fullPage:true});
  };
  try {
    await page.goto(process.env.SHOP_C_ORIGIN||"http://127.0.0.1:8080");
    await login("123456");
    await click("nav-addresses");
    await click("add-address");
    for(const [key,val] of Object.entries({receiverName:"演示买家",receiverPhone:"13800000000",region:"教学园区",detailAddress:"一号楼收发室"})) await field(key).fill(val);
    await field("isDefault").check();
    await click("save-address");
    await click("nav-catalog");
    await click("add-1"); await click("add-2");
    await click("nav-cart"); await click("checkout"); await click("submit-order");
    await check("等待支付");
    const detail=page.getByTestId("order-detail");
    const orderNo=await detail.locator("h2").innerText();
    await click("pay"); await click("pay-failure"); await check("仍待支付");
    await click("pay"); await page.locator('input[value="ALIPAY"]').check(); await click("pay-success");
    await page.reload(); await click("nav-orders"); await check("已支付");
    await snap("01-paid");
    await click("role-seller"); await login("admin123");
    assert.equal(await detail.locator("h2").innerText(),orderNo);
    for(const status of ["CONFIRMED","PREPARED","SHIPPED"])await click("step-"+status);
    await field("trackingNo").fill("SF"+orderNo); await click("submit-ship");
    await snap("02-shipped");
    await click("role-buyer"); await click("track"); await check("快件运输中"); await snap("03-tracking");
    await click("close-dialog"); await click("role-seller"); await click("sign"); await check("已签收");
    await click("step-COMPLETED");
    await click("role-buyer"); await click("apply-1");
    await field("title").fill("车灯固定架缺失"); await field("description").fill("申请退还缺少固定架的差价。");
    await field("images").setInputFiles({name:"order.png",mimeType:"image/png",buffer:await page.screenshot()});
    await page.locator("#file-preview img").waitFor();
    await click("submit-case"); await check("车灯固定架缺失");
    await click("role-seller"); await click("nav-afterSales"); await click("case-detail");
    await page.waitForFunction(()=>document.querySelector("dialog img")?.naturalWidth>0);
    await click("close-dialog"); await click("negotiate"); await click("resolve");
    await field("result").selectOption("REFUND"); await field("refundAmount").fill("12"); await field("note").fill("已与买家协商退还差价");
    await click("submit-resolution"); await click("role-buyer"); await click("nav-afterSales"); await click("case-detail");
    await check("已与买家协商退还差价"); await check("12.00"); await snap("04-refund");
    assert.deepEqual(errors,[]);
    console.log("PASS Chrome 买卖双方全流程，支付重试、刷新、发货、查物流、上传与读取售后图片、协商退款",orderNo);
  } catch(error) {
    console.error(errors, (await page.locator("body").innerText()).slice(-650));
    throw error;
  } finally {await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
