# LemurTV

[下载独立版 v1.3.1](https://github.com/lemur9/LemurTV/releases/tag/v1.3.1) · [安装说明与已知限制](docs/RELEASE-1.3.1.md)

面向遥控器操作的 Android TV 客户端。填写 MoonTVPlus 站点的 HTTPS 根地址，按遥控器确认键打开输入法。支持账号密码登录和扫码登录。设置中可检查更新或退出本机登录。可浏览片单、搜索影片、查看详情、选择来源和集数。支持 Media3 ExoPlayer 和 MPV 点播（控制栏可保留进度切换内核）、换源、自动下一集和观看进度同步。

设置中心可配置豆瓣、TMDB、Bangumi、M3U8 代理、解码偏好和弹幕。ExoPlayer 控制栏可匹配与校准分集弹幕，或设置按线路共享的片头片尾。详见[使用说明和功能对照](docs/FEATURE_GAPS.md)及[投影仪验证记录](docs/VALIDATION.md)。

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

发布时同时增加 versionName 和 versionCode。运行 `tools/prepare-release.sh` 生成正式包和校验清单，签名配置可追加 `-PreleaseSigningFile=路径`。如需同时提供调试更新，在第一个参数传入 `--include-debug`，使用原调试签名构建。调试包允许调试，发布到公开仓库前应确认用途。将输出目录的 APK 和 SHA256SUMS.txt 一起上传到同版本 vX.Y.Z 的 GitHub 正式发布并设为 Latest。工具本身不会上传文件。
