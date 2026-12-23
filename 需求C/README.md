# 在线购物系统 · 挑战需求 C

第 10 组的联调入口。Nginx 提供买家和商家页面，通过同一地址的 `/api/` 访问 Spring Boot，订单、运单、退款记录和售后图片保存在 MySQL 数据卷。支付、退款和物流使用课程模拟数据。

## 用已发布的镜像启动

需要已启动的 Docker Engine 和 Compose v2，也可以使用 Docker Desktop。支持 Linux amd64 及 arm64 容器。进入当前目录，或将本目录的 [compose.yaml](compose.yaml) 单独下载到空目录后执行。

```sh
docker compose pull
docker compose up -d --no-build --wait --wait-timeout 240
docker compose ps
```

三个服务显示 healthy 后打开 <http://127.0.0.1:8080>。默认仅绑定本机回环地址。无需安装 Java、Node 或 MySQL，也无需填写 GitHub 账号。初次创建数据卷需要等待 MySQL 建表和 Java 初始化账号。

| 角色 | 课堂用户名 | 课堂密码 | 可演示流程 |
|---|---|---|---|
| 买家 | buyer | 123456 | 地址簿、收藏、购物车、支付、查物流、按明细售后 |
| 商家 | admin | admin123 | 确认、备货、发货、交易完成、协商及结案 |

右上角切换身份，首次进入各端分别登录。两个角色的 JWT 在当前标签页分开保存，退出登录会清除两者。课堂账号和默认参数仅供隔离环境演示。不要开放到公网，不要录入真实地址、卡号或付款凭据。

## 按一笔订单演示

1. 买家新增两条地址，设置默认地址。将车灯和水壶各一件加入购物车，改选另一地址后下单，合计 88.90 元。此时商家不能确认。
2. 模拟信用卡支付失败，再选支付宝成功。刷新后进入“我的订单”，确认支付状态和地址快照。
3. 商家按订单号确认、备货，选择顺丰或京东，填写测试运单号并发货。买家查看揽收和运输节点。商家先点“模拟签收”，买家此时看到签收记录，订单仍为已发货。再由商家标记交易完成。
4. 买家只对车灯提交售后，可上传多张测试图片。商家查看图片，开始协商，登记退款 12 元及说明。买家查看结案结果，水壶明细与订单完成状态保持不变。
5. 新建另一笔订单，模拟付款后在发货前取消，检查整单模拟退款和库存回补。

## 镜像、数据与排障

- 镜像仓库为 `ghcr.io/sjj124390/online-shopping/{frontend,backend,database}`。默认使用 `requirement-c`。复现某次验收时，在 compose.yaml 旁的 `.env` 写入 `C_TAG=requirement-c-完整提交哈希`，参见[验收记录](汇报材料/Docker-联调验收记录.md)。
- 端口冲突时在 `.env` 写入 `C_PORT=18080`，重新启动后访问 <http://127.0.0.1:18080>。只需对宿主机开放前端端口，后端和数据库使用 Compose 内网。
- 停止用 `docker compose down`。订单保存在命名卷 cdata 里。**不要加 -v**，该参数会删除本项目的数据卷。使用 `docker compose -p shop-c-fresh up -d --wait` 可以在停止旧项目后创建一套独立演示环境。
- 若启动失败，运行 `docker compose ps -a` 和 `docker compose logs --tail 80 db app frontend`。数据库先验证最后一张表，后端和 Nginx 再验证商品接口。空卷才会执行初始化。已初始化卷的数据库密码不会随环境变量修改，升级前应备份并保留原配置。
- 可在首次建卷前用 `.env` 覆盖 C_DB_PASSWORD、C_ROOT_PASSWORD 和 C_JWT_SECRET（至少 32 字节）。勿将 .env 提交到仓库。

## 从源码构建

在仓库的 `需求C` 目录运行。Compose 的第二份配置为本地构建补充上下文，第一份配置可以独立用于拉取部署。

```sh
docker compose -f compose.yaml -f docker/build.yaml build --pull
docker compose up -d --no-build --pull never --wait --wait-timeout 240
```

[后端](main/java/com/shop/online) 使用 Java 17 和 Maven，执行 `mvn -B package` 会把 [frontend](frontend) 也打入 JAR。手工运行时设置 DB_HOST、DB_PORT、DB_NAME、DB_USER、DB_PASSWORD 和 JWT_SECRET。Docker 部署时由 Nginx 单独提供静态页面。

**数据库顺序**　在独立的空库 shop_req_c 执行 [base.sql](database/base.sql)，再执行 [integration-c.sql](database/integration-c.sql)。前者包含 B 的 10 张表、触发器和联调字段，后者保留明细复合键，添加 C 的 8 张业务表。已有 B 联调库请在包含 integration-b.sql 字段的独立副本上仅执行后者一次。保留原 B 库。原 [schema-c.sql](database/schema-c.sql) 属于单独的存储过程实验，含重建表语句，切勿在本联调库混跑。

## 自动化验证

在专用空卷环境、仓库目录 `需求C` 下使用 Node.js 22 和 Bash。测试会创建账号、订单及退款记录并消耗测试库存。B 回归使用仓库相邻的 `需求B/frontend/api.js`，需保留该目录。

```sh
bash tests/verify.sh
npm install --prefix .test-browser --ignore-scripts --no-audit playwright@1.56.1
NODE_PATH="$PWD/.test-browser/node_modules" node tests/browser.cjs
```

浏览器用例需要已安装 Google Chrome。端口变更后设置 SHOP_C_ORIGIN 指向新的前端地址。各脚本和 SQL 断言见 [tests](tests)，自动构建与匿名拉取见 [Actions 工作流](../.github/workflows/requirement-c-docker.yml)。
