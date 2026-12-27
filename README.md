# 云盘音乐 · Android 版

> 作者：栖叶 · © 2026 栖叶  
> 当前公开版本：**v10.2.11（versionCode 1089）**  
> 本软件由 **DSH 生成**，并经过自动化测试与人工调试；仍可能存在缺陷或错误，详见应用内首次启动的完整声明。

一个面向 Android 的免费、开源、个人学习研究型云盘音乐工具。当前版本支持 **天翼云盘** 与 **中国移动云盘** 两个独立账号后端，可选择其一使用；本仓库只发布 Android 版，Windows 电脑版是独立项目 [cloudmusic-pc](https://github.com/favorite-s/cloudmusic-pc)。

## 界面截图（v10.2.x 真机）

| 深色模式主页 | 首次启动声明 |
| --- | --- |
| ![主页](screenshots/01-home.jpg) | ![首次启动声明](screenshots/02-disclaimer.jpg) |

| 双云盘账号与设置 |
| --- |
| ![设置](screenshots/03-settings.jpg) |

> 截图来自开发测试机真实界面：主页曲库为测试数据，仅用于展示布局；公开发布包不内置这些歌曲、账号、音乐源或第三方脚本。

## 公开版重要说明

- **仅供学习、技术研究与个人测试，非商业用途；下载/安装后 24 小时内请自行删除。**
- 公开发布包 **不内置任何云盘账号、Cookie、Token、音乐源、LX 脚本或音乐文件**。登录由用户在云盘官方页面自行完成，在线音源由用户自行配置。
- 所有音乐、歌词、封面版权归原作者及版权方所有；使用本工具搜索、试听、缓存、下载、上传、分享产生的版权及相关责任由用户自行承担，请支持正版。
- 首次启动及每次升级后必须先阅读完整《使用前声明并同意》：**阅读完成前同意按钮不可用**；不同意请选择“拒绝并退出”。
- 完整声明见 [DISCLAIMER.md](DISCLAIMER.md)，第三方致谢及来源核查见 [NOTICE.md](NOTICE.md)。

## 当前版本主要功能

### 账号与数据隔离
- **天翼云盘 / 中国移动云盘** 两个独立后端、同一套主界面，同一时间仅使用当前选中的账号。
- 切换账号**不再退出登录或清除另一方授权**，可来回切换；真正退出请使用设置页“退出登录”。
- 曲库、收藏/歌词/删除同步、歌词/封面缓存按账号隔离；本地下载与手动导入为设备级共享。
- 天翼登录使用官方网页；移动云盘登录仅允许官方 HTTPS 域名，不再暴露全局 JavaScript Bridge，授权使用 AndroidKeyStore AES-GCM 加密存储。
- 未登录不会自动打开任何登录页，由用户自行点击登录并选择云盘。

### 曲库与播放
- 天翼云盘：官方接口扫描、原生/网页辅助取链、收藏/歌词/偏移/删除事件共享 JSON 同步。
- 移动云盘：授权校验、递归只读扫描（音频扩展名白名单，不把 `.mp4` 视频当歌曲）、官方下载直链取链、同一主界面播放/预取/缓存/收藏同步。
- 媒体播放：默认旧 MediaPlayer，可选用 Media3/ExoPlayer 新引擎；支持暂停意图保留、断流重试、后台媒体通知、锁屏媒体卡片、自动下一首。
- 滚动缓存/预加载：按上限淘汰最旧缓存，手动下载独立保存；下载支持 Range、ETag/Last-Modified 校验、临时文件原子落盘。

### 在线搜索、上传与整理（用户自配来源）
- 支持用户自行添加 GD / flac 兼容接口、LX Music 自定义音源脚本；**Release 默认不内置任何来源**。
- 在线搜索支持部分音源失败降级、推广/下载 App 类音频过滤、断流时按原 Track 重新取链。
- 在线搜索结果可上传到当前云盘：天翼上传至 `/云盘音乐`；移动云盘流式上传到其 `/云盘音乐`，同名同大小复用、重名自动加序号。
- 云盘整理：由用户在设置页手动执行，不再自动弹窗。天翼按原有规则整理；移动云盘无损移动到 `/云盘音乐`，不删除不覆盖，延迟重试核对。

### 歌词与搜索歌词
- 歌词缓存、自定义歌词、歌词偏移、逐字扫光与悬浮桌面歌词（播放页「桌面歌词」按钮；首次启用由用户自行授予悬浮窗权限）。
- 歌词搜索页：四源并行搜索与内存缓存、当前唱到行原位逐字扫光并垂直居中、使用与正式播放相同解析器及 lyricOffset、保留“使用/修改”按钮。
- 自定义保存的歌词、歌词偏移与删除记录随共享收藏名单同步；同时间不同内容遵循三端共享向量（本机保留、需补传）。

### 隐私与发布安全
- Release 启用 R8 代码裁剪/混淆与资源裁剪。
- Release 默认不写诊断日志；用户可在设置中显式开启，再导出或清理。
- Release 默认禁止明文 HTTP，仅对已观察到的酷我音乐 CDN 域名族作兼容；其它在线源应使用 HTTPS。
- `allowBackup=false`；悬浮窗权限仅用于用户主动开启的桌面歌词，不默认开启。
- Keystore、账号 Cookie、日志与用户数据不会打包进公开 APK。

## 安装要求

- Android 7.0（API 24）及以上，targetSdk 34。
- 从 [Releases](https://github.com/favorite-s/cloudmusic-android/releases) 下载 APK；每次发布附 SHA-256。
- 首次安装需阅读完整声明；使用在线搜索与登录时会访问网络。部分云盘/在线功能依赖第三方服务，可能随时变化或不可用。

## 从源码构建

需要 JDK 17、Android SDK Platform 34、Gradle 8.7（仓库含 wrapper 时可使用 `gradlew`）。

```bash
# Windows PowerShell
./gradlew.bat testReleaseUnitTest lintRelease assembleRelease --no-daemon

# Linux / macOS
./gradlew testReleaseUnitTest lintRelease assembleRelease --no-daemon
```

- `keystore.properties`、`*.jks`、`*.keystore`、`local.properties` 已被 `.gitignore` 排除，切勿提交。示例见 `keystore.properties.example`。
- 没有签名配置时可构建 debug；正式 Release 请使用自己的发布密钥并妥善备份。
- 仓库含 GitHub Actions `Android CI`，推送/PR 自动运行单测、lint 门禁与 debug 构建；不需要任何本地签名文件。
- Release 默认 `ONLINE_PRESETS=false`，`-PonlinePresets=true` 不会覆盖 release 的公开默认。

## 已知限制

- 本项目由 DSH 生成，虽经过测试，仍可能存在未发现的程序错误、兼容问题或数据风险；重要数据请先备份。
- 移动云盘接口来自公开网页协议，官方调整后可能失效；在线源/歌词搜索依赖第三方脚本或公开接口，不保证长期可用。
- 自动化测试以纯 JVM 逻辑为主，UI、真实账号、多机型与第三方源需自行验证。
- 发布版禁止任意 HTTP，仅保留有限酷我 CDN 兼容；其它仅提供 HTTP 的在线源可能无法播放。
- Lint 使用基线管理历史静态告警，存量告警尚未全部逐条清理。

## 第三方致谢

- 感谢 **LX Music（洛雪音乐助手）** 作者 **lyswhut / 落雪无痕**。本项目自定义音源兼容层参考其公开的 LX 自定义音源脚本接口规范与生态；经仓库检索未包含其程序源码、图片资源或预置脚本，也未获官方背书。LX Music 采用 Apache License 2.0 及补充协议：<https://github.com/lyswhut/lx-music-desktop>、<https://lxmusic.toside.cn/desktop/license>。
- 感谢 AndroidX、Media3/ExoPlayer 等开源项目；第三方脚本、歌词搜索接口及云盘服务归各自权利人所有。

## 作者与许可

- 作者：栖叶 · © 2026 栖叶
- 代码与文档许可见 [LICENSE](LICENSE)（MIT）；第三方名称、接口、脚本及服务不因本项目许可而改变其权利归属。
- 本软件为独立第三方工具，与天翼云盘、中国移动云盘、LX Music 均无官方隶属或合作关系。
