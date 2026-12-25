# MuseHand 版本与发布

用户要求后续每次推送项目更新时同步迭代版本、维护 CHANGELOG.md 并发布 GitHub Release。

1. 核对 origin/main、远端标签、已有 Release 和 app/build.gradle.kts。小修默认递增 CN 末位及 versionCode，保持 versionName 与展示版本一致。同步三语 README 和其他引用当前版本的位置。
2. 开发期间将用户可见的变化记入 CHANGELOG.md 的“未发布”。推送前按实际发布日期、版本和 versionCode 归档，注明兼容性变化和已知问题。
3. 在 Windows 上运行 `.\gradlew.bat :core:test :app:testDebugUnitTest :app:assembleDebug`。按改动范围补充设备测试。检查发布签名和升级兼容性，构建并验证签名 APK，计算 SHA-256。不要提交密钥或口令，不要将调试包当作正式包。
4. 检查差异，提交并推送更新。按已有标签格式打标签，首次默认用 v 加 versionName。确认标签指向经过验证的提交并推送标签。
5. 在 OGzkl/MuseHand 发布对应 GitHub Release，使用本版中文日志，附 APK 和 SHA-256。核对发布页、版本及附件，向用户返回链接和验证结果。若测试失败或缺少签名等发布条件，说明阻塞项，保留未发布状态。
