# 工程边界

- MainActivity 负责系统入口和 Compose 容器。
- LemurApp 负责本地页面状态、返回键和焦点恢复。示例影片只用于用户选择的离线预览。
- 后续功能按 feature 分包。数据访问、播放器引擎和界面状态分别管理，登录凭据不得进入媒体请求。
- 第二阶段使用 INTERNET 权限，尚未引入播放器原生库。调试 APK 不区分 CPU 架构。

## 首页预览

- Home.kt 管理精选位置、栏目滚动和焦点恢复。首屏按 1600 × 900 设计基准等比缩放。EdgeScroll 限制焦点滚动，避免启动时裁掉导航。
- Components.kt 提供按钮、文字、海报、进度卡片和空状态。WithPreviewArt 在后台解码并共享两张本地图片。
- Catalog.kt 提供虚构数据。LemurApp 管理页面返回栈和预览收藏。收藏仅在本机使用素材编号，正式服务端接入时需使用独立的账号及影片标识。

## MoonTVPlus 会话和首页

- Account 负责登录、扫码轮询、启动恢复和手动刷新。SessionStore 使用 Android Keystore 和 AES-GCM 保存会话，站点地址参与校验。退出仅清除本机登录。扫码会话可能与手机共享令牌，不主动撤销手机会话。
- MoonApi 绑定单个 HTTPS 服务地址，禁止自动跳转，不使用第三方媒体客户端。请求取消时取消 OkHttp Call。401 后使用互斥锁协调一次续期并重试原请求。失效时返回登录页。
- HomeRepository 并发读取片单和观看记录，单栏失败保留其他栏目，设置页显示失败项。启动和设置页刷新时读服务端。头像与海报不使用会话客户端。
- PosterProvider 单独创建 Coil 加载器。海报只接收 HTTPS 地址，禁止降级跳转，每跳移除 Cookie、Authorization 和旧 Referer，仅对豆瓣图片域发送固定 Referer。img3 的 /view/photo/ 图片预先选用 img9 同路径。
- 线上收藏按站点及用户分开保存在本机，目前仅展示仍在当前片单中的收藏。未实现远程收藏或播放进度写入。
