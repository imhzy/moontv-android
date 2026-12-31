# 测试与复现

接口验证与限制见 [接口核对](compatibility.md)。以下复现步骤仅使用本机临时服务。

## 隔离环境已覆盖

- 本地参考代码为 OrionTV 1.3.14（41c7a60）和 MoonTV（fcd0a77）。原仓库保持不变。测试在独立目录导入 MoonTV 的登录、鉴权、搜索、详情、收藏、追更、进度、片头片尾和搜索历史处理函数。
- Android TV 12 模拟器使用 ARM64、2 GB 内存和软件图形后端。分别检查 1920×1080 和 1280×720 布局、焦点、返回路径及签名包覆盖安装。
- 测试视频是本地合成的 1280×720、24 fps、120 秒 H.264 HLS 测试图。分别使用无音轨版本和带 48 kHz 立体声静音 AAC 轨道的版本。推荐数据、图片、两个上游片源、M3U 频道、网页配置和 375 条弹幕均由测试夹具提供。写入测试没有使用生产账号或生产数据库。
- 单密码模式和临时 Redis 账号模式都成功登录。电视写入收藏、追更、片头标记和进度，另一个会话读回后将进度改到第 3 集第 45 秒。电视从该处续播，弹幕请求跟随到 S1E3。
- 覆盖遥控器搜索、同名结果归并、换源续播、暂停、跳转、1.5 倍速、手选弹幕、片头跳过、自动进入下一集及读取播放信息。通过读取模拟器二维码并提交 HTTP 表单，验证订阅地址回填和频道播放。
- 单元测试覆盖 MoonTV 记录格式、片尾时间方向、M3U 和 HLS、季集匹配、XML 与 JSON、定位与防重叠、流式搜索、过期会话、跳转处理、外部弹幕服务的 Cookie 隔离。运行 `./gradlew testDebugUnitTest lintDebug`，报告位于 `app/build/reports/`。

## 复测智能广告过滤

本地单元测试用 `./gradlew testDebugUnitTest --tests '*AdFilterTest'`。测试数据全部合成。以下可选设备测试只依赖 FFmpeg、Python 3、ADB 与调试包，无需连接 MoonTV 后台。使用专用测试设备，测试会清空调试包的设置和测试片库。

先运行 `./tools/ad-fixture.sh`，它会在临时目录生成无音轨的 H.264 测试图，并在本机环回地址的 37921 端口提供清单。在另一个终端用 `adb devices` 确认测试设备，替换下面的序列号。

```sh
export ANDROID_SERIAL=emulator-5554
./gradlew assembleDebug assembleDebugAndroidTest
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb reverse tcp:37921 tcp:37921
adb shell am instrument -w -e adFixture true -e class 'tv.moon.redmi.RemoteFlowTest#adPlayback' tv.moon.redmi.debug.test/androidx.test.runner.AndroidJUnitRunner
adb reverse --remove tcp:37921
```

预期输出 `OK (1 test)`。清单在开头、第 318 秒和第 636 秒各放置同一组 6 个分片，每组 18 秒。首次启动的首个视频请求应为 `/main/6.ts`，主动回看时应请求 `/insert/0.ts`。测试还检查自动跳过中间和结尾、手动快退、从第 120 秒续播、没有分段边界及关闭过滤时的原始起点。在第一个终端按 Ctrl+C 清理合成文件。

## 在本机复现

确保测试目录独立，使用有 Node.js、pnpm 和 FFmpeg 的开发机。先将兼容的 MoonTV 服务端源码放在本仓库的同级目录 `../MoonTV`。以下命令从 Android 项目根目录开始执行。示例服务只监听本机环回地址，用于模拟器。

```sh
WORK="$(mktemp -d)"
cp -R ../MoonTV/src "$WORK/"
cp ../MoonTV/tsconfig.json tools/fixture.ts app/src/main/res/drawable-nodpi/orbit.jpg "$WORK/"
cd "$WORK"
printf '{"private":true}\n' > package.json
pnpm add next@14.2.30 react@18 react-dom@18 tsx@4 redis@4 @upstash/redis@1 crypto-js@4 he@1 hls.js@1.6.6
cat > src/lib/runtime.ts <<'TS'
export default {cache_time:0,api_site:{
  one:{api:'http://127.0.0.1:37891/vod',name:'一号片源'},
  two:{api:'http://127.0.0.1:37891/vod',name:'二号片源'}
}}
TS
ffmpeg -f lavfi -i testsrc2=size=1280x720:rate=24 -f lavfi -i anullsrc=channel_layout=stereo:sample_rate=48000 -t 120 -c:v libx264 -preset veryfast -crf 28 -pix_fmt yuv420p -g 48 -sc_threshold 0 -c:a aac -b:a 96k -f hls -hls_time 4 -hls_playlist_type vod demo.m3u8
adb reverse tcp:37891 tcp:37891
env PASSWORD=test NEXT_PUBLIC_STORAGE_TYPE=localstorage ./node_modules/.bin/tsx fixture.ts
```

电视端填写 `127.0.0.1:37891`，用户名留空，密码为 `test`。直播订阅填 `http://127.0.0.1:37891/local.m3u`。

### 复测遥控器

保持 37891 的单密码测试服务运行。在 RedmiTV 根目录另开终端，先用 `adb devices` 核对专用 Android TV 模拟器的序列号。以下示例只操作 `emulator-5554`，需要系统输入法可以显示。用例会清空调试包的设置和测试片库，正式包数据独立。使用默认的长按时长，并确保仅测试服务占用此端口。

```sh
export ANDROID_SERIAL=emulator-5554
adb reverse tcp:37891 tcp:37891
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w tv.moon.redmi.debug.test/androidx.test.runner.AndroidJUnitRunner
```

在原生 1920×1080 的专用模拟器上，可再用 `adb shell wm size 1280x720` 切换分辨率，重跑最后一行，结束后执行 `adb shell wm size reset`。预期两轮常规用例均有 9 组通过，单独运行的广告过滤用例默认跳过。按键与验证范围见[遥控器指南](remote.md)。

### 复测云端数据

验证账号模式时保持以上进程运行，在同一临时目录另开终端启动隔离的 Redis，确保 37999 端口空闲。只对本次启动的空数据库运行下列命令。

```sh
redis-server --bind 127.0.0.1 --port 37999 --save '' --appendonly no
```

再开一个终端切到同一临时目录。

```sh
adb reverse tcp:37892 tcp:37892
env PORT=37892 USERNAME=viewer PASSWORD=test NEXT_PUBLIC_STORAGE_TYPE=redis REDIS_URL=redis://127.0.0.1:37999 ./node_modules/.bin/tsx fixture.ts
```

两项服务就绪且临时 Redis 仍为空时，从 RedmiTV 项目根目录先执行 `node tools/check-fixture.mjs`。它只连接本机固定端口，验证模拟片源和空账号后测试增删改查，总计 50 个请求。请勿将端口映射到生产后台。然后电视端改填 `127.0.0.1:37892`，用 `viewer` 和 `test` 登录。两个服务共用 37891 的模拟上游。通过 `redis-cli -p 37999 --scan --pattern 'u:viewer:*'` 核对写入。结束时关闭测试进程并移除上面两个 adb reverse 映射。

## A55 真机待验收

| 场景 | 核对方式 |
| --- | --- |
| 安装和启动 | 记录 A55 批次、系统版本、可用内存、冷启动时间和电视桌面入口 |
| 视频和音频 | 在自己的 MoonTV 上用实际的 HLS、HEVC、4K 和常用音轨检查画面、声音、音画同步。用“更多 → 播放信息”记录缓冲、分辨率和丢帧 |
| 长时稳定性 | 弹幕打开与关闭各连续观看至少 30 分钟，试验切集、切源、待机唤醒以及后台恢复 |
| 电视操作 | 检查系统输入法、方向键长按、音量键、菜单键被系统占用时的弹幕按钮，以及同一 Wi-Fi 下手机扫码 |
| 故障处理 | 验证源失效、网络中断、弹幕服务器超时后的视频播放与账户进度同步 |

模拟器数据无法说明某一批次 A55 的实际解码能力。实体电视的安装、登录和搜索栏按键已验证，详见[按键记录](remote.md)。尚未验证实际扬声器出声、蓝牙音响、HDMI 回传、HEVC 或高码率 4K HDR 内容。
