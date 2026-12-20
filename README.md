# LemurTV

面向遥控器操作的 Android TV 客户端。填写 MoonTVPlus 站点的 HTTPS 根地址，按遥控器确认键打开输入法。支持账号密码登录、扫码登录与离线预览。设置中可刷新首页或退出本机登录。可浏览片单、搜索影片、查看详情、选择来源和集数。播放器尚未接入。

## 构建

使用 JDK 21 运行 Gradle，Java 和 Kotlin 编译目标为 17。安装 Android SDK Platform 37.2 和 Build Tools 37.0.0，设置 ANDROID_HOME 或在本机 local.properties 配置 sdk.dir。

```sh
./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

预览版包名为 io.github.lemur9.lemurtv.debug，最低 Android API 24。入口为电视桌面。首次构建需访问 Google Maven、Maven Central 和 Gradle 官方分发服务。

依赖版本见 gradle/libs.versions.toml。发布签名、服务端凭据和构建产物不进入版本库。
