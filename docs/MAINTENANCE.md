# 维护与发布

## 隐私检查

使用 GitHub 提供的 noreply 邮箱提交。签名文件、服务配置和个人密钥只保留在本机。不要上传包含登录信息、配对二维码、局域网地址或访问令牌的截图。

- 在仓库根目录运行 `python3 tools/privacy-check.py` 检查 Git 跟踪文件的工作区内容。新文件需要先加入 Git。
- 使用 `python3 tools/privacy-check.py --history=v1.3.3..HEAD` 检查新增提交。使用 `--history=--all` 审阅本地可达历史，包括旧版本。历史发现只显示对象位置和类型。
- 使用 `--apk 文件路径` 检查 DEX、资源和 assets，并核对两种 ARM 播放库。
- 规则匹配只能发现部分凭据格式和可疑地址，需人工检查截图、二进制内容及变更。命中真实凭据时先撤销或轮换，再评估历史处理。改用隐私邮箱不会删除旧提交或发布附件。

## 代码维护

弹幕匹配、自动恢复及内存缓存由 CommentTrack.kt 管理。Comments.kt 负责排布、帧时钟和绘制。SettingsCenter.kt 负责菜单、焦点和设置写入，SettingsPanels.kt 负责账户、更新、缓存和手机设置。退出登录时由 Account 清理进程内会话缓存。历史同步子任务随会话关闭而取消。

## 从主分支发布

准备 JDK、Android SDK、Python 3、GitHub CLI、sha256sum、正式版与原调试版签名。先增加 versionCode 和 versionName，编写 docs/RELEASE-X.Y.Z.md，检查差异并提交到 main。签名配置保存在仓库外。

```sh
tools/publish.sh vX.Y.Z -PreleaseSigningFile=/path/to/key.properties
```

默认只检查和构建。与上一版分别比对签名后推送主分支。确认两个安装包都应公开时再执行以下命令。

```sh
tools/publish.sh vX.Y.Z --publish -PreleaseSigningFile=/path/to/key.properties
```

发布流程要求工作区干净、本地 HEAD 与远程 main 一致、上一标签对应当前最新版。脚本创建草稿，核对上传摘要后才发布。若上传中断，先检查已有草稿，避免重复上传。发布后核对最新清单及下载链接。仅需本机构建时仍可使用 tools/prepare-release.sh。
