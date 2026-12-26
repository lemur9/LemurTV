# LemurTV

面向 Android TV 和投影仪的点播客户端。支持遥控器操作、扫码登录、按集续播、换源、弹幕和观看历史同步。

[下载最新版](https://github.com/lemur9/LemurTV/releases/latest) · [版本记录](https://github.com/lemur9/LemurTV/releases) · [功能说明](docs/FEATURE_GAPS.md) · [维护与发布](docs/MAINTENANCE.md)

## 安装与升级

1. 准备 Android 8.0 或更高版本的 ARM 电视设备，以及可用的 MoonTVPlus 兼容 HTTPS 登录站点。应用不内置个人站点、账户或 TMDB 密钥。
2. 日常使用选择文件名以 **-arm.apk** 结尾的正式版。已使用调试版并希望保留配置时，选择 **-arm-debug.apk**。两个版本数据独立，升级同一版本时直接覆盖安装。
3. 将 APK 传到电视，用文件管理器打开并确认安装。首次安装可能需要允许该文件管理器安装应用。
4. 在电视上输入站点和账号，或选择扫码登录，在同一可信局域网内用手机填写。登录后可在「设置 → 手机配置」修改选填服务。

## 界面预览

| 电影筛选 | 动漫每日放送 |
| --- | --- |
| ![电影筛选](docs/screenshots/browse-movie.jpg) | ![每日放送](docs/screenshots/browse-calendar.jpg) |
| 剧集分类 | 综艺分类 |
| ![剧集分类](docs/screenshots/browse-series.jpg) | ![综艺分类](docs/screenshots/browse-show.jpg) |

以上为已有版本的投影仪截图。片单内容和海报随站点配置变化。

## 构建

使用 JDK 21 运行 Gradle，Java 和 Kotlin 编译目标为 17。安装 Android SDK Platform 37.2 和 Build Tools 37.0.0，设置 ANDROID_HOME 或在本机 local.properties 配置 sdk.dir。

```sh
./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

调试版包名为 io.github.lemur9.lemurtv.debug，最低 Android API 26（Android 8.0），支持 armeabi-v7a 和 arm64-v8a。入口为电视桌面。首次构建需访问 Google Maven、Maven Central 和 Gradle 官方分发服务。

依赖版本见 gradle/libs.versions.toml。发布签名、服务端凭据和构建产物不进入版本库。

## 播放操作

详情主按钮播放或续播，选集后按确认直接播放。全屏隐藏控制栏时，确认暂停或继续，左右快退或快进（默认 10 秒），下键显示底部控制栏并聚焦播放或暂停，选集从控制栏进入，菜单键打开来源。控制栏可见时左右选择命令，上键切换到进度条，下键返回控制栏。列表左右翻页，上下逐项选择。返回键先关闭面板和播放信息，回到播放画面后 500 毫秒内连按两次返回退出。

正式版使用根目录未入库的 key.properties，或通过 -PreleaseSigningFile 指定配置文件。storeFile 相对配置文件所在目录解析，另需 storePassword、keyAlias、keyPassword。使用 ./gradlew :app:assembleRelease 构建并核验签名。

## 分类浏览

配置片单来源后进入电影、剧集或综艺，切到「全部」可组合类型、地区、年代和排序。剧集、综艺及动漫番剧还可以选择平台。动漫默认打开今天的「每日放送」，左右选择星期后按确认切换，也可进入番剧和剧场版。方向键移动，确认筛选或查看详情，返回取消浮层或回到之前的海报位置。向下浏览会自动加载后续内容。

### 应用更新

在「设置 → 关于与更新」手动检查或开关自动下载。在带有此功能的版本中，应用进入前台时检查更新，确认已是最新版后六小时内不重复自动查询。下载完成后由用户确认安装。旧版 v1.3.0 及以前需先手动升级一次。

发布维护请参阅[检查与发布流程](docs/MAINTENANCE.md)。
