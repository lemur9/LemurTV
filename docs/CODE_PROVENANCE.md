# 初始代码和素材

工程从空目录创建。开发者此前接触过 Selene-TV-source。当前工程没有导入其代码、签名、资源或 Git 历史。MoonTVPlus 的公开功能说明仅供产品规划参考。

- design/lemur.svg 为本项目的原创矢量图，使用 rsvg-convert 导出图标。
- hero.png 来自本项目设计阶段生成的虚构剧集配图。示例剧情与元数据为虚构内容。
- Gradle Wrapper 由 Gradle 生成，Android、Kotlin 和 AndroidX 组件通过官方仓库获取。
- 发布前需审查最终依赖及素材许可。
stills.png 是设计阶段生成的六幅示例剧照合集。docs/screenshots 收录 K990CN 设备实拍屏幕截图。
第二阶段参考 MoonTVPlus 的公开接口和栏目参数。新增 OkHttp、Coil 与 ZXing，版本见 Gradle 目录。
Media3 ExoPlayer、HLS、UI 和 OkHttp 数据源取自 Google Maven，版本统一在 Gradle 版本目录。

- MPV 使用 Maven Central 的 dev.jdtech.mpv:libmpv:1.1.0（[上游](https://github.com/jarnedemeulemeester/libmpv-android)，GPL-3.0）。对外分发前需核对许可证、对应源码及原生依赖声明。

v1.2.0 插播过滤参考 [e-show](https://github.com/EdNovas/e-show/tree/80ec376aeadf602a81f19b79fe0e8bc75e3907be) 的 HLS 分组、视频时间戳连续性检测及预检策略。LemurTV 使用 Kotlin 与 Media3 实现，未打包对方脚本或样本。
