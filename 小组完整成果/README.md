# 第 10 组 · 逐风骑行 Agent+ 完整成果

| 文件 | 内容 |
| --- | --- |
| [下载完整项目 ZIP](https://github.com/sjj124390/-/raw/refs/heads/main/%E5%B0%8F%E7%BB%84%E5%AE%8C%E6%95%B4%E6%88%90%E6%9E%9C/%E7%AC%AC10%E7%BB%84-%E9%80%90%E9%A3%8E%E9%AA%91%E8%A1%8C-Agent%E5%AE%8C%E6%95%B4%E9%A1%B9%E7%9B%AE.zip) | 约 22 MB。前端、Java 后端、商家智能体、MySQL 脚本、可运行 JAR、测试和交接文档 |
| [下载运行演示 MP4](https://github.com/sjj124390/-/raw/refs/heads/main/%E5%B0%8F%E7%BB%84%E5%AE%8C%E6%95%B4%E6%88%90%E6%9E%9C/%E7%AC%AC10%E7%BB%84-%E9%80%90%E9%A3%8E%E9%AA%91%E8%A1%8C-Agent%E5%AE%9E%E6%B5%8B%E6%BC%94%E7%A4%BA.mp4) | 3 分钟，1080p。课程平台接入、商品咨询、加购下单、商城履约及售后 |

## 在本机运行

1. 完整解压 ZIP，进入 `Agent10`，先看 `README.md`。准备 JDK 17 或 21、MySQL 8.0.21 以上的 8.0 版本或 8.4，以及 Python 3.9 以上。
2. Mac 运行 `启动商城.command`，Windows 运行 `start-windows.bat`。启动器使用独立演示库。已在 Mac 验证，Windows 尚未实机测试。
3. 浏览器打开 <http://127.0.0.1:18091/>。本机演示无需模型密钥。支付、物流、退款和短信验证码均为课程模拟。

## 准备汇报

- 看完整流程，可对照包内 `docs/视频时间轴.txt` 和 `docs/实测画面/`。
- 后端和数据库可先看 `docs/后端交接.md`、`database/` 和 `main/java/com/shop/online/agent/`。
- 前端和联调可看 [前端与联调目录](../Agent%2B智能体架构升级/) 及包内 `docs/联调测试报告.md`。

真实商家问答需自行配置 DeepSeek 密钥。请勿分享密钥、令牌或运行生成的 `.local` 目录。视频中的临时网址已经关闭，重新接入由小组统一登记。
