# 0.1.0-dev 验证记录

2026-12-20，Linux、JDK 21。首次下载时 Gradle 到 Google Maven 的默认连接出现 TLS 握手失败。排查期间临时使用本机转发获取部分插件。最终使用 JAVA_TOOL_OPTIONS=-Djava.net.preferIPv6Addresses=true 直接访问官方仓库构建成功。仓库未包含转发配置。

- 已通过 Gradle Wrapper 的 :app:assembleDebug 、离线增量构建和离线全量重跑（36 个任务全部执行）。
- aapt2 已确认调试包名、电视启动入口、图标、横幅和两个 ARM ABI。apksigner 验证 v2 签名通过。
- Compose Animation Core 1.13.1 要求 API 24，最低系统已调整为 Android 7.0。
- 本机未能连接投影仪。待验证桌面启动、方向键导航、详情返回焦点、截图和崩溃日志。尚未实现实际播放。

## 2026-12-20 首页实机复验

K990CN，Android API 30，1920 × 1080。使用 ./gradlew --offline assembleDebug 构建，adb install -r 安装独立调试包，旧版保留。通过 ADB 发送方向键、确认键和返回键。

- [首屏](screenshots/Home.jpg) 默认聚焦续播，完整显示顶部导航与五张卡片。已修复默认焦点滚动导致的顶部裁切。
- 切换至[第二个精选](screenshots/Feature.jpg)，背景、文案和按钮同步变化。已验证收藏及取消收藏。
- 进入第二张卡片的详情，返回后[焦点回到该卡片](screenshots/Return.jpg)。
- [下滚到热门剧集](screenshots/Lower.jpg)，底部说明可见，返回键回到顶部续播按钮。
- 未接入真实媒体、历史及账号同步。未验证跨进程收藏恢复或其他设备尺寸。

## 第二阶段联调 · 2026-12-20

K990CN，API 30。隔离联调包使用独立包名和仅对 localhost 有效的临时信任配置，通过 ADB 反向端口连接本机 MoonTVPlus standalone 和独立 Valkey。真实豆瓣片单，临时账号的六条观看进度为手动构造的联调数据。未使用个人账号数据。

- 账号密码登录、强制停止后恢复、退出本机登录通过。读取投影画面中的二维码，用临时账号通过站点确认接口完成扫码登录，未使用真实手机。
- 核对[首页](screenshots/Connected.jpg)、[热门栏目](screenshots/Popular.jpg)、继续观看和方向键滚动。修正动漫、纪录片分类及部分图片加载失败。
- 移除联调包、临时端口和本机实例。正常调试包无临时信任配置，已构建、验签、覆盖安装并验证[登录页](screenshots/Login.jpg)确认键唤起键盘和返回键收起键盘。崩溃缓冲区未发现新版相关记录。
- 未验证用户日常站点、真实过期会话续期、手机扫码、播放或远程写入。
