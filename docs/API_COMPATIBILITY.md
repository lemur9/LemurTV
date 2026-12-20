# MoonTVPlus 接口

参考 [上游路由](https://github.com/mtvpls/MoonTVPlus/tree/main/src/app/api) 与本机 227.0.1（e4b6e07）的请求、返回字段及栏目选择。客户端采用独立 Kotlin 实现。

| 请求 | 用途 |
| --- | --- |
| POST /api/login | username、password 登录，保存响应的 auth Cookie |
| POST /api/auth/qr/create | 获取短期 token，以配置站点构造 /qr-login 链接 |
| GET /api/auth/qr/status | 按 token 轮询，confirmed 时读取 auth Cookie |
| POST /api/auth/qr/cancel | 取消未完成的扫码 |
| POST /api/auth/refresh | 发送已有会话，替换为新 Cookie |
| GET /api/playrecords | 按 save_time 倒序，排除直播，同名同年只展示最近来源，保留原始键 |
| GET /api/douban/categories | 首页请求窗口 start=0、limit=15，展示每栏前五项 |

电影使用 movie / 热门 / 全部，剧集使用 tv / tv / tv，综艺使用 tv / show / show。动漫与纪录片分别使用 tv / tv / tv_animation 和 tv / tv / tv_documentary。顺序为 kind、category、type。

当前面向设置认证并返回 auth Cookie 的 HTTPS 站点。未验证匿名、OIDC 或额外人机验证模式。只读取首页所需的首个窗口。

## 搜索与详情

- GET /api/search/ws?q=... 读取 SSE 的 start、source_result、source_error、complete。仅在流接口不可用（404、405 或响应类型不符）时改用同站 GET /api/search?q=...。
- GET /api/detail?source=...&id=... 读取上次或手选的精确来源。只取来源标识、影片元数据与集名，不请求媒体地址。
- GET /api/searchhistory 读取同账号搜索词。手机扫码打开站点 /search，用户完成站内搜索后，在电视刷新记录并选词。二维码不含登录令牌，站点必须支持历史同步。

## 观看历史

POST /api/playrecords 提交 key 和 record，复用账号会话与单次续期。key 沿用来源加影片 ID。record 包含一基集号、集数、片名、年份、封面、来源名、搜索词、播放秒数、总秒数和保存时间。成功响应要求 success 为 true。冷启动通过 GET /api/playrecords 回读。
