# LemurTV

面向遥控器操作的 Android TV 客户端。当前为离线界面预览，包含四个精选位、继续观看、分类浏览、本地收藏和示例详情。搜索、设置、动漫和综艺为占位页。没有联网、认证或播放功能。

## 构建

使用 JDK 21 运行 Gradle，Java 和 Kotlin 编译目标为 17。安装 Android SDK Platform 37.2 和 Build Tools 37.0.0，设置 ANDROID_HOME 或在本机 local.properties 配置 sdk.dir。

```sh
./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

预览版包名为 io.github.lemur9.lemurtv.debug，最低 Android API 24。入口为电视桌面。首次构建需访问 Google Maven、Maven Central 和 Gradle 官方分发服务。

依赖版本见 gradle/libs.versions.toml。发布签名、服务端凭据和构建产物不进入版本库。
