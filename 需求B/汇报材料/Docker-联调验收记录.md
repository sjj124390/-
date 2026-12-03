# 挑战需求 B Docker 联调验收记录

- 提交组：第10组
- 验证日期：2026-12-03
- 构建源码：[6b19c01](https://github.com/sjj124390/-/commit/6b19c01951503e1d19d91ae83ec7c849e04f5d14)
- 结果：前端、后端、数据库镜像均发布成功，退出 GHCR 登录后重新执行 `docker pull` 均成功。8 组前后端联调用例全部通过。

## Docker 镜像

| 服务 | 公开镜像地址 | 本次验证的镜像摘要 |
|---|---|---|
| 前端 | `ghcr.io/sjj124390/online-shopping/frontend:requirement-b` | `sha256:fe481c72d8310c946066af6ca67c8a19ea5c06fad3b4850e9f4c03664db94bba` |
| 后端 | `ghcr.io/sjj124390/online-shopping/backend:requirement-b` | `sha256:c5d466f3ffa027ef3ee4635d3a08819aceef6668a43b4b1060117dde46a79df4` |
| 数据库 | `ghcr.io/sjj124390/online-shopping/database:requirement-b` | `sha256:1de2ae791e2c9706e3cefb8c79000c01551f07cbfb678f8fbc5b13667d79e5ec` |

## 验证过程

1. 启动前端、后端和 MySQL 三个容器，确认服务健康。前端容器用 Nginx 提供页面，`/api/` 转发到后端。
2. 从前端容器读取首页并核对页面标题，再逐字节比对其实际提供的 `api.js` 与仓库源文件。
3. 通过前端容器的地址运行集成验收脚本，检查前端使用的 API 能否经 Nginx、后端和数据库完成业务操作。

- 通过｜登录、注册、角色校验与默认交易地点
- 通过｜二级分类、商品发布、分页搜索与商品详情
- 通过｜收藏幂等、并发加购、数量覆盖与超库存校验
- 通过｜批量下单、金额与快照、未选商品保留、售罄下架与订单隔离
- 通过｜购物车转收藏原子提交，重复收藏仍只有一条
- 通过｜订单按五个状态流转、跳级拦截、角色取消边界与客户购买记录
- 通过｜同一购物车重复结算、买家发货前取消、商家发货后取消与库存回补
- 通过｜两名买家并发购买最后一件，只生成一笔有效订单

脚本最终输出：`需求 B 通过 8 组前后端联调验收。`

[集成验收脚本](../tests/integration-e2e.mjs) · [构建、部署与验证配置](https://github.com/sjj124390/-/blob/6b19c01951503e1d19d91ae83ec7c849e04f5d14/.github/workflows/requirement-b-docker.yml)
