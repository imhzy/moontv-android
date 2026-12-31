# MoonTV Android

适配电视遥控器的 Kotlin 原生 MoonTV 客户端。可连接自己的 MoonTV 服务或导入兼容的 TVBox 订阅，支持跨设备续播、片库、弹幕、M3U 直播和手机扫码输入。

**1.2.1** · Android TV 6.0+ · [MIT](LICENSE) · [遥控器指南](docs/remote.md) · [接口兼容性](docs/compatibility.md) · [测试方法](docs/testing.md)

![MoonTV 首页，使用模拟数据](docs/screens/home.jpg)

## 快速开始

请自备有权使用的服务或订阅。客户端不内置站点、账号、直播列表或影视内容。推荐使用 HTTPS。应用在红米 A55 上开发和测试，其他 Android TV 设备也可以安装，实际解码能力取决于设备。

安装 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0，配置 `JAVA_HOME` 和 `ANDROID_HOME`。用 Android Studio 打开仓库根目录，或在终端运行以下命令。

```sh
git clone https://github.com/imhzy/moontv-android.git
cd moontv-android
./gradlew assembleDebug
```

调试包位于 `app/build/outputs/apk/debug/app-debug.apk`。可将它复制到 U 盘安装，或在已授权的电视上通过 ADB 安装。

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

调试包使用 `tv.moon.redmi.debug`，与正式包 `tv.moon.redmi` 数据独立。正式版本的签名和升级见[开发与发布](#开发与发布)。

## 连接与迁移

![连接 MoonTV](docs/screens/connect.jpg)

1. **需要同步 OrionTV 的云记录时**，填写原来的 MoonTV 站点根地址和账号密码。数据库模式填用户名，本地单密码模式留空用户名。也可扫码导入 MoonTV 生成的 TVBox 链接，再输入账号密码。此时只使用站点地址、用户名和输入的账号密码登录。优先使用 HTTPS。电视上的 localhost 指电视本身。
2. **只有 TVBox 订阅时**，在“扫码导入”中用同一可信局域网的手机发送完整订阅链接，或直接粘贴在地址栏，留空账号密码并按“连接”。订阅模式直连 JSON 片源，进度、搜索记录、收藏、追更和片头片尾仅保存在本机。订阅口令与 MoonTV 账号密码用途不同。订阅链接和登录凭据经 Android Keystore 加密保存，退出登录会清除当前连接凭据。
3. 进入 **片库** 核对收藏和进度。云端数据通过同一 MoonTV 账号同步。本地模式按服务器分开存储，无法读取 OrionTV 私有存储里的历史。直播订阅、片源偏好和播放器设置需在新客户端设置。
4. 两款应用可同时安装。确认常看的片源、音轨、续播和弹幕都能在你的电视上使用后，再决定是否移除旧客户端。

支持 `oriontv://` 的常用页面和播放参数。两款应用并装时，系统可能要求选择打开方式。首次安装本项目可用 U 盘，后续升级使用相同签名覆盖安装。

## 遥控器

只有十字方向键、确定和返回的遥控器也可以完成主要操作。选择 **设置 → 遥控器** 可以调整点播步长、切换直播键位，或打开 **按键检测** 查看电视收到的键码、按住时长和连发次数。详见[按键表与验证记录](docs/remote.md)。

| 位置 | 操作 |
| --- | --- |
| 首页 | 左右移动，确定打开影片。最近播放按确定续播，长按可管理记录 |
| 电影、剧集和综艺 | 选择分类后向下浏览。接近末尾时加载下一页 |
| 详情 | 选择片源、收藏、追更、正倒序或指定集数。长按某集从头播放。编号明确的正片优先排列，彩蛋和备用条目保留在末尾 |
| 搜索和片库 | 长按搜索词可删除单条记录。片库中长按卡片可移除单条，清空收藏或播放记录需要二次确认，账号模式会同步删除云端记录 |
| 点播全屏 | 确定暂停或继续，长按确定打开弹幕。左右默认跳 20 秒，长按连续跳转。上键进入进度条，下键唤出按钮 |
| 点播控制栏 | 左右选按钮，上键聚焦进度条后左右定位，下键回到原按钮。返回逐层关闭菜单、收起控制栏、退出播放 |
| 菜单键 | 主界面进入设置，点播中打开弹幕设置，直播中打开频道列表。系统占用菜单键时，可在全屏长按确定或选控制栏对应按钮 |
| 直播全屏 | 默认左右换台、下键选台、上键打开控制栏。可在设置切换为上下换台。有数字键时可直接输入本组频道序号。支持带 EXTINF 的 HTTP(S) M3U 订阅 |
| 手机输入 | 扫码发送服务地址、订阅地址或片名。临时 HTTP 页面提交一次后关闭，最长 2 分钟。订阅链接含口令，只在可信局域网使用，账号密码在电视输入。可在设置中关闭登录后的手机输入 |

## 弹幕

播放器读取当前 MoonTV 网页注入的 `window.RUNTIME_CONFIG.DANMU_API_BASE_URL`。也可在 **设置 → 弹幕服务** 填写 Dandanplay 兼容服务的根地址，保留服务要求的前缀路径。留空跟随后台，后台未配置时尝试 MoonTV 同站路径。电视必须能直接访问弹幕服务。第三方服务接收用于匹配的片名、季集和平台，不接收 MoonTV 登录 Cookie。

自动匹配调用 `POST /api/v2/match`，手动选择使用 `/api/v2/search/episodes`，评论来自 `/api/v2/comment/{episodeId}`。优先解析 XML，并兼容 JSON。无法匹配时，使用 **弹幕 → 手动搜索与匹配**。支持滚动、顶部与底部定点、颜色、字号、速度、透明度、显示区域和时间校准。时间校准和手选剧集对应关系在本次播放中有效。其他样式及开关会保留。直播没有点播弹幕。

## 性能与排查

- Media3 默认 SurfaceView 视频输出，启用解码器回退。低内存设备把自适应视频选择上限优先设为 1080p，标准模式为 2160p。实际分辨率由片源和系统解码器决定。可用 **更多 → 视频清晰度** 选择支持的轨道。
- 低内存模式的图片内存缓存为 10 MiB，目标播放缓冲为 22 MiB，标准模式分别为 28 MiB 和 48 MiB。低内存模式减少弹幕刷新次数和轨道数量。视频退出或进入后台时释放播放器。
- 换源菜单按需读取 HLS 播放列表，显示请求耗时和可用的最高标注分辨率。**更多 → 播放信息** 展示实际分辨率、视频编码、渲染帧数、丢帧、缓冲和内存模式。
- 视频失败时最多连续尝试三个来源，尽量保留当前集与进度。只在有下一集且启用连播时自动跳过片尾。片尾按 MoonTV 所用的负秒数存储。
- 点播进度每 12 秒及暂停、切集和退出时保存。账号模式的收藏、追更、进度及跳过设置先写入本地，连线失败的更改在下次同步时重试。

![模拟器的详情页，使用自建测试数据](docs/screens/detail.jpg)

## 客户端升级

默认没有更新服务器。可将发布脚本生成的 版本清单 `dist/version.json` 和同目录 APK 放在自己的 HTTPS 站点，在 **设置 → 客户端更新 → 版本清单** 中填入该 JSON 的完整网址。不能使用 TVBox 链接或 OrionTV 的更新源。只读同源 APK，校验 SHA-256、包名、版本和签名，通过后由系统安装器确认。需要电视系统允许此来源安装。启动检查默认关闭，开启后每 12 小时最多检查一次，不自动安装。也可继续用 U 盘覆盖更新。

## 开发与发布

单元测试和调试构建不需要发布密钥。需要生成正式包时，在 macOS 或 Linux 上使用 Bash、OpenSSL 和 shasum 运行发布脚本。

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
./tools/release.sh
```

正式包和校验文件输出至 `dist/`，该目录不提交到 Git。发布脚本在本机首次运行会生成独立签名。默认目录为 `~/.android/RedmiTV/`。请将整个目录安全备份，保留 `release.p12` 和 `signing.pass`。不要随源码分发或提交到 Git。换机器后可使用 MOON_SIGN_DIR 指向原来的私有签名目录。签名改变将导致无法直接升级。

- `MainActivity.kt`、`TvUi.kt`、`PhoneInput.kt` 实现电视交互、焦点、页面和扫码。
- `Remote.kt`、`RemoteSettings.kt`、`TvMediaSession.kt` 负责按键分发、连发处理、电视按键检测和系统媒体控制。
- `MoonApi.kt`、`Account.kt`、`Models.kt` 负责 MoonTV 会话、存储和数据格式。
- `TvBox.kt`、`TvRoute.kt`、`Updates.kt` 负责订阅导入、客户端链接和独立更新。
- `WatchActivity.kt`、`StreamInfo.kt` 管理播放、选轨、换源和播放列表探测。
- `Danmaku.kt`、`DanmakuView.kt` 负责弹幕解析、匹配、时间轴与原生绘制。

其他资料包括 [测试说明](docs/testing.md)、[背景图与生成提示词](docs/artwork.md)、[首页](docs/screens/home.jpg) 和 [弹幕菜单](docs/screens/danmaku.jpg)。截图中的影片、评论和测试图均来自本地夹具。

## 贡献与许可

欢迎提交 Issue 和 Pull Request。反馈问题时请注明系统版本、操作步骤及预期结果，遮盖服务器地址、二维码、账号和订阅参数。提交前请运行 `./gradlew testDebugUnitTest lintDebug`。测试中的示例账号只供本地模拟服务使用。

本项目采用 [MIT 许可证](LICENSE)。客户端兼容 MoonTV 接口，遥控器操作参考 [OrionTV](https://github.com/orion-lib/OrionTV)。Gradle Wrapper 和第三方依赖保留各自的许可证。
