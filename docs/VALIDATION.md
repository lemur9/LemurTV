# 0.1.0-dev 验证记录

2026-12-20，Linux、JDK 21。首次下载时 Gradle 到 Google Maven 的默认连接出现 TLS 握手失败。排查期间临时使用本机转发获取部分插件。最终使用 JAVA_TOOL_OPTIONS=-Djava.net.preferIPv6Addresses=true 直接访问官方仓库构建成功。仓库未包含转发配置。

- 已通过 Gradle Wrapper 的 :app:assembleDebug 、离线增量构建和离线全量重跑（36 个任务全部执行）。
- aapt2 已确认调试包名、电视启动入口、图标、横幅和两个 ARM ABI。apksigner 验证 v2 签名通过。
- Compose Animation Core 1.13.1 要求 API 24，最低系统已调整为 Android 7.0。
- 本机未能连接投影仪。待验证桌面启动、方向键导航、详情返回焦点、截图和崩溃日志。尚未实现实际播放。
