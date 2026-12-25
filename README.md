# MuseHand for Android

[English](README.en.md) · [日本語](README.ja.md) · [指令参考](docs/API-REFERENCE.md) · [项目结构](docs/STRUCTURE.md)

**CN.12.3**（`0.1.2-cn.12.3`，版本号 143） · [更新日志](CHANGELOG.md)

MuseHand 是基于 MuseDive 开发的 Android 中文版。它把你的手机连接到 Muse，让 Muse 在你授权后读取当前界面、点击控件、滑动页面、输入文字和打开应用。手机端通过 Android 无障碍服务执行操作，无需 ESP32。

例如，打开系统设置后，你可以说「帮我找到显示设置，告诉我屏幕多久后会自动关闭，先不要修改」。执行期间，屏幕边缘的光圈会提示你 AI 正在操作。

## 随时接管手机

- 角色出现红色停止角标时，点头像任意位置即可中断任务并暂停后续操作。拖动仍可移动头像。已经提交给系统的操作可能完成，已发生的点击不会撤销。
- 角色变成橙色暂停标识后，再点头像，选择「恢复控制」或「保持暂停」。恢复后只接收新指令。也可回到主页恢复。
- 关闭常驻头像后，主页可单独关闭默认开启的「任务时显示角色」。如果只想结束当前任务，可在通知栏点「停止」。
- 备用方式为 450 毫秒内连按两次音量减键。任务期间无障碍服务请求按键过滤能力，仅在本机判断快捷键，不记录按键内容，不拦截系统音量调整。系统或其他无障碍服务可能影响快捷键的可用性。

## 手机如何读屏

| 场景 | 可用能力 |
| --- | --- |
| 普通列表、按钮和输入框 | 通过无障碍服务获取文字、控件位置和可操作状态 |
| 图片中的文字或自绘界面 | 按需截取画面，对指定区域进行文字识别（OCR） |
| 没有文字标签的图标 | 使用轻量图标模型辅助判断。识别结果可能有误 |
| 中文语音输入 | 使用 Vosk 中文模型进行本地语音识别。与 Muse 通信仍需联网 |

当前配对和指令通道面向 Muse。要接入其他 AI，需自行适配连接、授权和指令协议，可从 [指令参考](docs/API-REFERENCE.md) 开始。

## 安装与首次使用

最低支持 Android 8.0（API 26）。向 Muse 提供屏幕截图需要 Android 11 或更高版本，独立于输入法的文字输入方式需要 Android 13 或更高版本。

1. 在 [Releases](https://github.com/OGzkl/MuseHand/releases) 查看是否有对应版本的 APK。若没有，请按下方说明从源码构建。安装前核对版本和发布者提供的校验值。
2. 在手机上打开 APK，按提示允许该文件管理器安装应用。启动 MuseHand，阅读并确认屏幕数据使用说明。
3. 进入系统「设置 → 无障碍」，开启 MuseHand。若 Android 13 及以上版本将开关置灰，可在「设置 → 应用 → MuseHand → 右上角菜单」中查看「允许受限制的设置」。仅对确认来源的安装包开启。
4. 按引导授予语音所需的麦克风权限和通知权限。若锁屏后经常断开，可将 MuseHand 的电池策略设为「不受限制」。
5. 选择下方一种方式配对，确认连接的是自己的 Muse，然后启动服务。先用查询设置这类无需提交或付款的任务测试连接。

**从 MuseDive 中文版升级**时，应用 ID 仍为 `gg.neighbor.musedive.cn`。覆盖安装需要签名一致。若签名不同，请先确认能够重新配对，卸载会清除本机数据。

## 选择配对方式

| 你的设备 | 操作步骤 |
| --- | --- |
| Muse 和 MuseHand 在同一部手机上 | 用 USB 连接支持蓝牙的电脑，按 [Windows 中文指南](windows-relay/README.md) 或 [Mac 指南](mac-relay/README.md) 操作。中继方式只在手机上输入 SDK 令牌 |
| 电脑已安装 Muse Pair | 在 MuseHand 中选择 Mac 或 Windows。在电脑的 Muse Pair 中输入 [SDK 令牌](https://gadgets.muse.ai/settings/sdk-tokens)，到 Muse 的设备设置中添加设备，再用 MuseHand 扫描私密二维码。扫码依赖 Google Play 服务 |
| 已有这部手机专用的配对文件 | 在配对页选择 JSON 文件。验证成功后删除下载目录里的明文副本。生成方法见[英文指南](README.en.md#pairing-file) |
| Muse 在另一部手机或平板上 | 可尝试在 MuseHand 中输入 SDK 令牌并开始蓝牙配对，再到另一台设备的 Muse 中添加设备。此方式尚未完成实机验证 |

不要把令牌、配对二维码或配对文件发给他人，也不要提交到 Git。每台设备使用独立的配对文件，避免相互挤掉连接。

## 控制与隐私

- **对话与隐藏**　点击悬浮头像开始说话，长按可隐藏。隐藏头像后连接仍然有效。
- **停止与暂停**　通知栏的「停止」用于中断当前任务。「暂停」用于暂时禁止 Muse 操作手机。要撤销读屏和操作权限，请在系统无障碍设置中关闭 MuseHand。
- **限制访问**　在应用详情中将银行、支付、密码管理器等敏感应用加入排除列表。可在详情中查看最近指令的名称、结果和耗时。
- **数据去向**　执行任务时，屏幕文字、截图或语音输入可能发送到 Meta 服务器上的 Muse。最近一次上传的截图会保留在 Muse 的 `gadget-data/android-screen.jpg`，直到被下一张覆盖。请先关闭含验证码、密钥等敏感信息的页面。

## 从源码构建

以下命令适用于 macOS 或 Linux。准备 Git、Python 3、JDK 17、Android SDK Platform 36、NDK `27.2.12479018` 和 Bash。设置 `ANDROID_HOME` 指向 SDK，或在项目根目录的 `local.properties` 中设置 `sdk.dir`。头像模块的主机测试还需要 C 编译器，详见[头像构建说明](avatar/README.md)。

```bash
git clone https://github.com/OGzkl/MuseHand.git
cd MuseHand
python3 tools/prepare_vosk.py
./gradlew :app:assembleDebug
```

模型脚本会从 Alpha Cephei 下载约 44 MB 的中文语音模型并校验 SHA-256。若已有原版 `vosk-model-small-cn-0.22.zip`，请将其放在 `app/src/main/assets/vosk-cn.zip`，再运行同一脚本校验。首次构建还需联网获取 Gradle 依赖和头像模块源码。

构建成功后，将 `app/build/outputs/apk/debug/app-debug.apk` 复制到手机安装，或连接已授权 USB 调试的设备执行以下命令。

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 运行测试

```bash
# 核心协议、指令和 Android 应用单元测试
./gradlew :core:test :app:testDebugUnitTest

# 需要已连接的测试设备或模拟器
./gradlew :app:connectedDebugAndroidTest
```

## 源码与许可

[app](app/) 包含手机界面、无障碍服务和视觉处理，[core](core/) 实现指令和通信协议，[avatar](avatar/) 负责头像渲染。另见[设计说明](docs/DESIGN.md)。

本项目采用 [Apache License 2.0](LICENSE)。部分实现移植自 Meta 的 Muse Gadget SDK。版权归属、第三方库及模型许可见 [NOTICE](NOTICE) 和[第三方声明](THIRD_PARTY_NOTICES.md)。
