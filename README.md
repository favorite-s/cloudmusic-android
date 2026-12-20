# 云盘音乐 · Android 版

**作者：栖叶** · © 2026 栖叶

> **目前**是一款把**你自己的天翼云盘**当曲库的个人 Android 音乐播放器。  
> **当前版本（v9.17.0）**不内置在线曲库 / 在线下载源、不抓取盗版资源，只播放你云盘里已有的音频文件；后续版本可能增加可选的在线搜索 / 下载能力（见「关于后续版本」）。

**目前本仓库只发布 Android 手机 APK。**  
Windows 电脑版目前是独立项目、独立安装包、独立 Release：[favorite-s/cloudmusic-pc](https://github.com/favorite-s/cloudmusic-pc)。

[下载最新 APK](https://github.com/favorite-s/cloudmusic-android/releases/latest) · [更新日志](CHANGELOG.md) · [隐私说明](PRIVACY.md)

---

## 截图

| 首页 / 我喜欢的 · 底栏歌词 | 播放页 · 封面 / 歌词 |
|---|---|
| <img src="screenshots/01-home.jpg" width="280" alt="首页与底栏歌词"> | <img src="screenshots/02-player.jpg" width="280" alt="播放页封面与歌词"> |

| 通知 / 锁屏媒体卡片 | 设置 · 缓存与存储统计 |
|---|---|
| <img src="screenshots/03-notification.jpg" width="360" alt="通知媒体卡片"> | <img src="screenshots/04-settings-cache.jpg" width="280" alt="设置页缓存统计"> |

| 打赏作者 · 为爱发电（完全自愿） |
|---|
| <img src="screenshots/05-support.jpg" width="280" alt="打赏作者入口"> |

| 设置 · 作者署名 |
|---|
| <img src="screenshots/06-settings-about.jpg" width="280" alt="设置页作者署名"> |

---

## 它是什么

目前（v9.17.0）的云盘音乐 Android 版是一个**本地优先**的个人音乐播放器：

- 用**你自己的天翼云盘账号**登录（App 内嵌天翼云盘官方网页登录，Cookie 只存在本机）；
- 扫描你云盘根目录里的音乐文件，按你的磁盘/目录结构生成曲库，不需要你自己建歌单目录、也不上传音频到第三方服务器；
- 提供接近本地音乐 App 的播放体验：封面、逐字歌词、通知/锁屏媒体卡片、后台播放、收藏、随机/单曲循环、预加载滚动缓存、手动下载、云同步等；
- 所有个人数据都在**你的手机**或**你自己的天翼云盘**里，开发者没有服务器，不收集账号密码、Cookie 或曲库。
- **当前版本**不内置在线搜索 / 在线下载源，只围绕你自己的云盘曲库提供播放能力；后续版本规划见「关于后续版本」。

> ⚠️ 本应用是个人开发的第三方工具，**不是天翼云盘官方应用**，与中国电信/天翼云盘没有隶属或合作关系。使用时仍需遵守天翼云盘的服务条款。

---

## 当前版本（v9.17.0）已实现功能

### 登录 / 账号
- 内嵌天翼云盘官方网页登录（`cloud.189.cn` / `open.e.189.cn`），不读取、不保存账号密码；
- 登录 Cookie 只保存在本机应用私有目录；
- **账号级歌词/封面缓存**：按 `encryptAccount` 分账号目录保存歌词、封面和自定义歌词；换账号互不干扰，切回原账号不用重新下载，退出登录也不删这些缓存；
- 退出登录清空本机收藏、已删除记录、同步状态与曲库列表，云盘里的共享名单保留，重新登录可恢复。

### 曲库
- 扫描云盘音乐文件（分页扫描、进度提示）；本地音乐 / 我喜欢的两个标签；
- 搜索：歌名、歌手、拼音全拼、首字母、模糊音、拼音+汉字混搜；
- 排序：默认扫描顺序、歌名（拼音）、歌手、文件大小；
- **自动整理**：去掉 `[mqms2]`、`(1)` 等后缀，纠正「歌手 / 歌名」顺序，过滤非音乐文件；
- **合并同名歌曲**：同名不同版本可合并或分别保留，合并时保留收藏版本；
- 已从曲库删除的歌曲可在设置里恢复；
- 手动下载的歌曲有单独的「已下载」列表。

### 播放
- 默认使用 Android MediaPlayer 播放；设置里可开启**新版播放引擎（Media3 / ExoPlayer，试用）**，默认关闭；
- 后台播放（前台服务）、通知媒体卡片、锁屏媒体卡片；
- 顺序播放 / 随机播放 / 单曲循环，模式图标与播放页、通知卡片同步；
- **暂停时直接点上一首 / 下一首，会自动开始播放新歌**；
- 音乐卡片显示：封面、当前歌词（无歌词时歌名）+「歌名 · 歌手」、进度、上一首 / 播放暂停 / 下一首；左侧是播放模式，最右是收藏心形；
- 通知卡片/锁屏卡片支持收藏、切歌、拖进度；耳机线控与系统媒体控制；
- 预加载滚动缓存：播放时缓存当前歌曲，随机模式预取洗牌队列的下一首；下一首尽量走本地缓存，切歌更顺；
- 断流自动重连、过期直链刷新并续播；
- 缓冲期按暂停会记住暂停意图（准备好后保持暂停）。

### 歌词
- 自动联网匹配歌词（多公开源：网易云音乐、QQ 音乐、酷狗音乐、LRCLIB 等，带时长校验，选最匹配版本）；
- 手动「换歌词」搜索并保存自定义歌词；
- 歌词时间偏移（±0.5s），可微调并随云同步保存；
- 播放页逐字扫光歌词；首页底部播放条也能显示当前歌词行（不用先点进封面页）；
- 歌词颜色可选；通知/锁屏媒体卡片用当前歌词作大标题；
- 歌词按登录账号分别缓存。

### 收藏与云同步
- 点红心收藏/取消；
- 在**你自己的天翼云盘根目录**维护一份 `云盘音乐收藏名单-<时间>.json`，同一账号手机/电脑共用；
- 同步内容：收藏（含取消收藏的墓碑）、自定义歌词（`lyrics`）、每首歌歌词偏移（`lyricOffsets`）、已从曲库删除/恢复的记录（`deleted`）；
- 合并优先（merge-first）：每次同步先拉取云端最新再合并，多设备/多端不会互相覆盖；
- 取消收藏会写删除记录（墓碑），换设备同账号也能恢复删除状态；
- 两端共用同一份云盘名单格式：`favorites` / `favoriteRemoved`（取消收藏墓碑） / `lyrics` / `lyricOffsets` / `deleted`。

### 缓存 / 下载
- **预加载滚动缓存（`files/audio`）**：默认上限 **150MB**，可在设置里改成 10–4096MB；超限按时间自动淘汰最旧；当前播放的音频和未完成的 `.part` 也计入上限，但当前播放/在途下载不会被误删；启动时也会按上限收敛；
- **手动下载缓存（`files/download`）**：你自己下载的歌曲，不参与滚动淘汰，只能手动清空；
- 封面/歌词缓存按账号存放（`files/accounts/<accountKey>/`）；
- 设置里有：清空网页缓存 / 清空歌词缓存 / 清空封面缓存 / 清空歌曲缓存 / 清空下载缓存 / 清空诊断日志；
- 诊断日志本地保存 4MB 滚动，可导出到手机 Download 目录分享（不含密码、Cookie 原文或完整签名直链）。

### 其他
- 深色 / 浅色跟随系统，自适应刷新率（高刷屏自动 120Hz，静止/省电时降频）；
- 单曲删除对话框：从曲库移除 / 只删下载缓存；
- 设置里显示存储占用统计（网页缓存、歌词、封面、歌曲缓存、下载缓存、诊断日志）；
- **打赏作者 · 为爱发电**：设置里的完全自愿入口，展示本地打包的支付宝收款码；不收费、无广告、无会员功能，不打赏也不影响任何功能。

---

## 目前 Android 版 与 电脑版 的区别

目前两个版本是**各自独立的仓库、独立的 Release、独立的安装包**，不要混装：

| | 云盘音乐 · Android 版（本仓库） | 云盘音乐 · 电脑版 |
|---|---|---|
| 平台 | Android 7.0+ 手机 / 平板 | Windows 10 / 11（x64） |
| 安装包 | **APK**，见本仓库 [Releases](https://github.com/favorite-s/cloudmusic-android/releases) | Windows Setup / Portable EXE，见 [cloudmusic-pc Releases](https://github.com/favorite-s/cloudmusic-pc/releases) |
| 源码仓库 | [favorite-s/cloudmusic-android](https://github.com/favorite-s/cloudmusic-android) | [favorite-s/cloudmusic-pc](https://github.com/favorite-s/cloudmusic-pc) |
| 使用场景 | 手机后台播放、通知媒体卡片、锁屏歌词 | Windows 桌面窗口 / 托盘播放、本地目录管理 |
| 账号级歌词/封面缓存 | `files/accounts/<encryptAccount>/{meta,cover}` + `chosen_lyric_<key>` | `data/accounts/<sha256(encryptAccount) 前16位>/{meta,cover,chosen_lyrics.json}` |
| 共享同步名单 | 读 + 写（含 `lyrics` / `lyricOffsets` 双向合并、`favoriteRemoved` 墓碑、`deleted`） | 读 + 写收藏/墓碑/删除；`lyrics` / `lyricOffsets` 仅原样透传保留，不消费、不上传 PC 自有歌词/偏移（见同步标准 §9） |
| 曲库/下载/音频缓存 | 设备本地；不按账号搬 | 设备本地；不按账号搬 |
| 通知 / 系统集成 | Android 通知媒体卡片、锁屏歌词、耳机线控 | Windows 系统媒体控制、托盘、窗口控制 |
| 打赏作者 | 设置页「打赏作者 · 为爱发电」（支付宝扫码） | 设置页「打赏作者 · 为爱发电」（同一张收款码） |

> 两端通过同一份云盘名单同步收藏、歌词偏移与删除记录；**手机端是歌词/偏移双向合并的一端，PC 端目前只透传保留**（详见电脑版仓库里的同步标准）。

---

## 下载与安装

### 从 Releases 下载（推荐）

1. 打开 [Releases](https://github.com/favorite-s/cloudmusic-android/releases)；
2. 下载最新 Android 版 APK（文件名形如 `cloudmusic-android-9.17.0.apk`）；
3. 在手机上允许「安装未知应用」后安装；
4. 打开 App → 点「登录」→ 在嵌入的天翼云盘官方网页里登录自己的账号 → 返回 App → 点「扫描」；
5. 首次扫描需要一定时间（取决于云盘文件数量），完成后在「本地音乐」里点歌播放。

### 系统要求

- Android 7.0（API 24）及以上；
- 联网（登录 / 扫描 / 获取播放直链 / 歌词封面）；
- 建议给通知权限，以便显示媒体卡片与后台播放通知。

### 权限说明

| 权限 | 用途 |
|---|---|
| `INTERNET` / `ACCESS_NETWORK_STATE` | 登录云盘、扫描曲库、获取直链、播放/下载/同步、获取歌词封面 |
| `POST_NOTIFICATIONS` | 显示播放控制 / 歌词媒体卡片和下载进度通知（Android 13+） |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | 后台播放与媒体卡片 |
| `FOREGROUND_SERVICE_DATA_SYNC` | 扫描云盘 / 同步等前台任务 |
| `WAKE_LOCK` | 播放/切歌时保持 CPU 唤醒，避免息屏断流 |
| `VIBRATE` | 轻触反馈 |

- **发布版不申请 `SYSTEM_ALERT_WINDOW`（悬浮窗）**：源码 `app/src/release/AndroidManifest.xml` 会把开发用的桌面歌词权限与服务移除；
- 不申请存储读写、定位、通讯录、相机、麦克风等权限；
- 导出的诊断日志使用系统 Download 目录（Android 10+ 不需要存储权限）。

---

## 从源码构建

环境要求：

- JDK **17**
- Android SDK：**platform android-34**、**build-tools 34.0.0**
- Gradle **8.7**（Android Gradle Plugin 8.5.2；仓库自带 `gradlew` / `gradlew.bat`）

```bash
# 1. 准备 SDK 路径（local.properties 已在 .gitignore 中，不会提交）
echo "sdk.dir=/path/to/Android/sdk" > local.properties

# 2. 调试包
./gradlew assembleDebug          # Windows: gradlew.bat assembleDebug

# 3. 发布包（可选，需要自己的签名）
cp keystore.properties.example keystore.properties
#   编辑 keystore.properties 填入你的 keystore 路径 / 密码 / alias
./gradlew assembleRelease
```

- 未配置 `keystore.properties` 时也能构建（release 不签名）；**仓库不包含任何签名密钥**；
- 依赖来自 `androidx.viewpager2`、`androidx.media3`(exoplayer/common/session)、`androidx.webkit`；
- `gradle.properties` 只包含 JVM/编码/AndroidX 开关，不含本机路径或密钥；
- 首次运行 wrapper 会从 `services.gradle.org` 下载 Gradle 8.7；也可以直接用本机 Gradle 8.7。

### 项目结构

```
app/src/main/java/com/grok/cloudmusic/
  MainActivity.java          曲库 / 列表 / 搜索 / 歌词底栏 / 播放控制
  PlayerActivity.java        封面页 / 歌词页 / 歌词偏移 / 换歌词
  PlayerService.java         前台播放服务、MediaSession、通知媒体卡片
  ExoEngine.java             Media3 / ExoPlayer 试玩引擎
  AudioCache.java            滚动缓存 + 手动下载、上限淘汰
  AccountScope.java          账号级歌词/封面目录与 chosen prefs
  FavoritesSync.java         云盘收藏名单 v2 同步（merge-first）
  LyricSync.java / LyricCache.java / LyricSearchActivity.java
  CoverCache.java / CloudUrlResolver.java / Downloads.java
  SettingsActivity.java      设置、缓存统计、打赏作者入口、退出登录
  ...
app/src/main/assets/login_fix.js   登录页适配脚本（只用于天翼云盘官方登录页）
app/src/release/AndroidManifest.xml  release 移除悬浮窗权限/桌面歌词服务
app/src/main/res/                   图标、矢量图标、打赏二维码（drawable-nodpi/support_qr.jpg）
```

---

## 数据与隐私（简版）

- **没有开发者服务器**：不收集、不上传、不出售你的账号、密码、Cookie 或曲库数据；
- 登录 Cookie 只存在本机应用私有目录，用来访问你自己的云盘；
- 歌词/封面来自公开第三方接口（会发送歌名/歌手等查询参数与常规网络信息）；版权归原作者；
- 云盘里唯一会写入的文件是 `云盘音乐收藏名单-<时间>.json`（收藏、墓碑、歌词、偏移、删除记录），只用于同账号跨设备恢复；
- 详细说明见 [PRIVACY.md](PRIVACY.md)。

---

## 关于后续版本

- 本页描述的是**当前版本 v9.17.0** 的功能范围：以你自己的天翼云盘曲库播放为主，**不内置**在线搜索、在线下载源。
- 后续版本**可能**增加可选的在线搜索 / 在线下载等能力；如果提供，**相关连接 / 来源由用户自行添加、配置**，不会在公开版本中预置第三方内容源。
- 使用者应自行确认所访问、搜索、下载的内容合法并获得授权，遵守所在地版权法律法规；后续版本的具体功能、数据处理方式与免责声明以对应版本的 README 与发布说明为准。

---

## 免责声明

- 本应用是个人开发的开源第三方工具，**不是**天翼云盘 / 中国电信官方应用，与其无隶属或合作关系；
- 当前版本用于播放**你合法拥有、有权访问**的云盘音频文件；请遵守天翼云盘服务条款及所在地版权法律法规；请勿用于传播侵权内容或商业用途；
- 后续版本若提供在线搜索 / 在线下载等可选能力，相关连接 / 来源由用户自行配置；用户应自行确认所访问内容的合法性，因使用第三方内容产生的版权等责任由用户自行承担；
- 第三方歌词、封面搜索结果来自公开网络接口，不保证准确性、完整性或长期可用；
- 本软件按「现状」提供，不附带任何明示或暗示的担保；使用本软件产生的任何风险与损失由使用者自行承担；
- 打赏完全自愿，不影响任何功能；打赏不是购买服务或内容。

## 作者

**栖叶** — 云盘音乐 · Android 版原创作者（设计、开发与维护）。  
GitHub 账号：[@favorite-s](https://github.com/favorite-s)

## License

[MIT](LICENSE) © 2026 栖叶

---

**相关链接**

- Android 版仓库：<https://github.com/favorite-s/cloudmusic-android>
- Android 版 Releases：<https://github.com/favorite-s/cloudmusic-android/releases>
- 电脑版仓库：<https://github.com/favorite-s/cloudmusic-pc>
- 电脑版 Releases：<https://github.com/favorite-s/cloudmusic-pc/releases>
