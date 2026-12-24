# Windows USB 同机配对

适用于 Windows 10/11 x64、支持 BLE 外设模式的蓝牙适配器、Android SDK Platform Tools（adb.exe 在 PATH 或 Android SDK 中）和 USB 数据线。USB 负责连接 MuseDive，蓝牙负责让同一手机上的 Muse 发现电脑。配对完成后电脑可以断开。

## 启动

成品包解压后双击 pair.cmd。源码用户需先安装 Visual Studio Build Tools 的 Roslyn 编译器和 Windows 10/11 SDK，在本目录用 64 位 PowerShell 运行：

    .\build.ps1 -Test

也可用 -Compiler 和 -WinMD 指定 Roslyn csc.exe 和 SDK UnionMetadata 目录中的 Windows.winmd。测试使用模拟设备与本地回环，不需要手机。请勿将令牌输入电脑。

## 首次配对

1. 在私密环境操作。记下设备管理器 → 蓝牙 → 蓝牙适配器 → 属性 → 高级中的原蓝牙名称，临时改为 MuseGadget 加六位十六进制字符，例如 MuseGadgetA1B2C3。关闭再打开电脑蓝牙。无需修改计算机名。
2. 可先运行 .\bin\MuseDiveRelay.exe --discover，在 Muse → Devices 开启 Allow community devices，确认能看到该名称，先不要点连接。按 Ctrl+C 结束发现测试。
3. 只接一部手机，开启 USB 调试并仅授权可信电脑。双击 pair.cmd。若失败，用 .\bin\MuseDiveRelay.exe --usb-check 检查 ADB，用 --check-gatt 检查蓝牙外设支持。
4. 手机 MuseDive → Pair with Muse → USB, Bluetooth or pairing file → Use Muse on this phone。旧版 0.1.2 显示 Mac 也可使用。仅在手机粘贴 SDK token，点 Paste and start。请勿选择 Muse Pair 的二维码入口。
5. 等待广播就绪，在官方 Muse → Devices 添加刚才设置的蓝牙名称。若询问网络，选 Use current connection。不要在系统蓝牙设置中配对。遇到陌生连接立即按 Ctrl+C 取消。切换应用后卡住可将 MuseDive 保持在悬浮小窗。
6. 返回 MuseDive 确认已保存，再拔线。无论成功或失败，都请恢复电脑原蓝牙名并重开蓝牙，关闭 USB 调试，按需撤销调试授权。

## 来源

Windows 中继和测试来自 [eurus0919/musedive-windows-relay](https://github.com/eurus0919/musedive-windows-relay/tree/a8bd37b727de3c9f19ee3258632dec5a197b86a3)，保留 Apache-2.0 许可和声明。本项目新增 PowerShell 构建、启动脚本和 Android 引导。当前集成尚未完成真机配对验证。
