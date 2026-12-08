# RetroCamera Android 应用

RetroCamera 是一款回溯录像相机。开始预拍摄后，应用只循环保留最近 10、15、30 或 60 秒的编码视频；看到精彩瞬间时再按录制，结束后将回溯段和正式录制段保存为一个 MP4。需求与验收用例见 [第一期需求](docs/requirements/REQUIREMENTS_V1.md)、[计时与缓存增补](docs/requirements/REQUIREMENTS_V1_1.md) 和 [v1.1 功能增补](docs/requirements/REQUIREMENTS_V1_2.md)；v2.0 起的规划见 [v2.0 需求](docs/requirements/REQUIREMENTS_V2.md)。

代码版本为 **v2.0.1**，最低 Android 10（API 29），优先在小米设备上验证；设置页底部显示当前安装版本。**v1.1.6 为已验证的稳定线**；v2.0 的物理镜头切换与曝光修正仍在 dev 通道确认，dev 包与正式包名不同（`com.retrocamera.app.dev`），可与正式版同时安装、设置互不影响。

v1.1.6 修正了曝光标尺：该机 HAL 把 `CONTROL_AE_EXPOSURE_COMPENSATION` 当作二值开关，补偿恰为 0 时增益会塌到非零值的约三分之一，导致标尺中点最暗。现在非负档位统一 +1 跳过这个坏值，序列保持严格递增，只在原处留一个两档缺口。自定义色调曲线与后 RAW 增益通道在同一设备上已实测无效，不再使用。

v2.0 按初始焦距切换到对应物理镜头：变焦只改变 zoom ratio，物理镜头由逻辑相机内部的 HAL 选择，拖动变焦不再重建会话。小米 13 Pro 实测 0.6× 走 14mm 超广角、1×/2× 走主摄、2.9× 起切到 75mm 长焦。长焦的物理 id 直开会短暂出流后报错，因此应用始终打开物理成员最多的逻辑相机。

正式包使用 Release 构建、关闭调试标志，并沿用现有调试签名以便覆盖安装、保留原有设置；正式上架前需改用专用发布密钥。

## 下载与安装

构建产物见仓库 Release 页面，文件名形如 `RetroCamera-v<版本>-release.apk`，同目录附 `.zip` 与 `.sha256` 校验值。安装前需允许「安装未知来源应用」。

- 正式版包名 `com.retrocamera.app`，覆盖安装保留原有设置。签名密钥固定，换用其他密钥构建的包会报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。
- 开发版包名 `com.retrocamera.app.dev`，应用名带 Dev 后缀、图标为冷色调，可与正式版同时安装，两者数据完全独立，便于一边使用一边调试。
- 部分小米机型会拦截 `adb install`（`INSTALL_FAILED_USER_RESTRICTED`）。把 APK 推到设备后改用 `pm install` 可绕过。

## 功能

- 音量上、下键及屏幕主按钮均按“预拍摄 → 录制 → 停止保存”切换；预拍摄可取消，录制手动结束。右上角显示相应状态和秒数。
- 前后摄像头分别记住各自的画质、视频保存方式、HDR、防抖与动态对焦；切回镜头时恢复该镜头的设置。设置页可开启“启动自动预拍摄”，下次打开应用且相机就绪后自动进入预拍摄；保存或取消后仍由用户手动开始下一轮。首次使用说明若出现，会在关闭说明后再自动开始。
- 视频按约 1 秒的关键帧片段缓存在应用私有磁盘，只保留回溯窗口及少量剪辑余量；进程异常退出后的旧片段在下次拍摄前清理。成片保存到系统媒体库 `Movies/RetroCamera`。
- 前后摄、0.6×/1×/2×/3.2× 常用倍率、滑动微调与低矮弧形罗盘、后置补光灯、点击对焦准星、上下滑动曝光补偿标尺、辅助线及可选前置镜像成片。小米 12 实测后置 0.6×～15×；小米 13 Pro 向第三方应用开放约 0.681×～10×，应用将广角端标为 0.6×，10×～15× 以画面裁剪实现，清晰度会随倍率下降。横屏时主按钮在右侧中央，变焦按钮在其左侧纵向排列，其余控件移至对应角落。录制期间允许变焦、调曝光和开关补光灯；前置镜头的补光灯按钮保留但禁用。
- 应用图标以相机轮廓和回溯箭头组成；独立矢量稿见 `assets/retrocamera-logo.svg`。
- 曝光滑动直接下发目标补偿值，由相机的自动曝光自行平滑；下调档位时先越过目标一档再落回，因为该机 HAL 不会主动降低已持有的增益——实测同一补偿值从高往低与从低往高到达，ISO 相差约 1 EV，画面观感明显不同。
- 在设备支持时优先使用取景与录像同步防抖；小米 13 Pro 报告支持此模式。其他设备若仅支持传统视频防抖，预览稳定程度可能不同。实际采用的模式会记录在日志中。
- 首次打开显示三步使用说明和宠物拍摄时间线示例；横屏将示例与步骤左右排列，正文可滚动，勾选项和开始按钮同排固定。时间线文字会根据列宽缩放。勾选“下次不再显示”后不再自动弹出，仍可从设置页底部重新打开。
- 深色设置面板与 `docs/reference/camera-ui-reference.html` 一致：竖屏从底部、横屏从右侧展开；设置可保存回溯时长、画质、H.264 或 H.265 MP4、录音、防抖、动态对焦、HDR、前置成片镜像及辅助线。动态对焦默认开启；关闭后仍可点击画面单次对焦。拍摄中仅辅助线可调整。画质列表只显示当前镜头通过公开 Camera2 接口支持的 1080p、2K、4K 及相应帧率；设备没有开放普通 60fps 接口时不显示 60fps。若相机支持但当前编码或 HDR 组合不支持，档位会灰显。不兼容的录制组合失败后回退到标准 1080p/30fps。设置页和选项浮层可以点外围返回，当前选项有选中标记。
- 当前设备允许时使用 HLG10 / H.265 HDR。前置镜像成片与 HDR 暂不组合使用，开启镜像时 HDR 会关闭。
- 仅前台拍摄；应用不可见、锁屏或相机资源丢失时取消预拍摄，已进入正式录制则尽力保存。录音被系统静音或麦克风不可用时提示，并继续录制画面。
- 小米手机的相册按钮直接打开系统小米相册；其他设备通过系统图库入口打开。
- 取景窗口按成片比例设置为竖屏 9:16、横屏 16:9；参照小米相机录像页的留白比例，竖屏画面位置微调，横屏画面利用完整屏幕高度并暂时收起手势导航横条，边缘上滑仍可唤出系统导航。快门、变焦和角落按钮放在取景框内，随画面尺寸和位置移动。竖屏分辨率、帧率分两行放在顶部图标右侧，三枚底部按钮按中心线对齐；横屏将信息留在左侧黑区、操作键放进右侧画面，左侧按画质、设置、闪光灯从上到下排列，右侧按钮也按中心线对齐。变焦条采用更轻的半透明配色，横屏变焦条收窄。按传感器方向和屏幕旋转角度校正。取景窗口尺寸会记录在日志中，便于对照成片边界。

## 已验证与设备边界

小米 12（2201123C，Android 15）已验证 1080p/30fps 的长时间回溯裁剪、音画时间轴、音量键流程、前置普通成片与镜像成片、后置 4K/30fps H.264 与 H.265 短录，以及小米相册入口。30 秒回溯在约 5 分 25 秒预拍摄后继续正式录制约 10 秒，最终 MP4 长 41.45 秒；私有缓存保持约 33 个短片段、约 41 MB。前置镜像成片已对照普通成片检查播放方向与左右关系。横屏布局、预拍摄秒数、0.6× 取景、左右滑动方向、15× 预览和 15× MP4 成片也已实机检查。

HDR 在小米 12 的公开后置接口下没有报告可用组合；改用辅助镜头 id=4 后，1080p/30fps 报告 `hdr=true`，但该结论只对那颗镜头成立，换镜头仍需重新判定。该机也没有列出安全的 60fps 档位。其他型号的 HDR、4K、60fps、物理镜头切换、来电静音恢复与不同自拍杆遥控器仍需对应真机验证。可用功能取决于设备提供的 Camera2 和硬件编码能力；尚不能声称已覆盖所有小米 12～18 或所有 2020 年后的 Android 手机。

小米 13 Pro（2210132C）的公开 Camera2 普通录制配置报告 1080p/30fps、2K/30fps 和 4K/30fps 可用；三档 60fps 的最短帧间隔均约 33ms，且普通录制的自动曝光帧率范围不含 60fps，因此当前版本隐藏 60fps。该机的受限高速录制接口报告至少 120fps，不能直接替代本应用的普通 60fps 回溯录制。

## 项目结构

```
仓库本身是 `source/` 这个目录 —— 它同时是 Git 仓库根和 Gradle 工程根，构建命令都在这里执行。

```
source/                         Git 仓库根 + Gradle 工程根
├─ app/                         应用模块（纯 Java，无第三方依赖，无 XML 布局）
│  ├─ build.gradle              构建与签名配置
│  ├─ signing/                  签名配置：key.properties.example 入库，真实密钥与 key.properties 不入库
│  └─ src/main/
│     ├─ AndroidManifest.xml
│     ├─ java/com/retrocamera/app/   18 个类，全部业务与界面代码
│     └─ res/drawable/          应用图标与按钮矢量图
├─ assets/retrocamera-logo.svg  应用图标的独立矢量稿
├─ docs/
│  ├─ requirements/             需求与验收用例（V1 / V1_1 / V1_2 / V2）
│  ├─ device-tests/             真机回归记录
│  ├─ reference/                交互参考单页（camera-ui-reference.html + html-check.js）
│  └─ screenshots/              版本留档截图
├─ scripts/build-release.ps1    一键构建 → 校验签名 → 打包 → 生成哈希
├─ build.gradle / settings.gradle / gradle.properties / gradlew
└─ LICENSE                      MIT 许可证
```

构建产物与临时文件放在仓库之外的同级目录，不进入版本控制：

```
RetroCamera_App/                工作区根，本身不是 Git 仓库
├─ source/                      上面那个仓库
├─ dist/                        构建产物
└─ _trash/                      待手动清理的临时文件
```
```

## 开源协议

本项目以 [MIT 许可证](LICENSE) 发布，版权属于 **baimudakafei** 与 **CheN.exe**。

MIT 允许自由使用、复制、修改、合并、再分发与商用，包括闭源二次开发；唯一义务是在再发布的副本中保留上面的版权声明与许可声明。

二次开发时请注意：

- **签名密钥不入库**。`app/signing/key.properties` 与 `.keystore` 已列入 `.gitignore`，仓库只提供 `key.properties.example`。用不同密钥签名的安装包无法覆盖已有安装，升级前请确认沿用原证书。
- **不要提交 `local.properties`**，它包含本机 Android SDK 路径。
- 改动较大时，请同步更新 `docs/requirements/` 中的需求文档与 `README.md`，保持文档与实现一致。

## 版本控制与上传

仓库已初始化，默认分支 `main`，首次提交 `2e42283` 为 v1.1.0 基线。

```bash
git remote add origin <仓库地址>
git push -u origin main
```

**入库范围**：应用源码、Gradle 配置、需求与实测文档、交互参考页、构建脚本、应用图标矢量稿。

**不入库**（见 `.gitignore`）：签名密钥与口令（`app/signing/key.properties`、`*.keystore`）、本机配置（`local.properties`）、构建产物（`dist/`、`app/build/`）、助手工作区（`.workbuddy/`）。

克隆后首次构建需要三步：

1. 复制 `app/signing/key.properties.example` 为 `app/signing/key.properties`，填入密钥路径与口令；把密钥文件放到 `app/signing/` 下
2. 写 `local.properties` 指定 `sdk.dir`，或设置环境变量 `ANDROID_HOME`
3. 在仓库根执行 `.\scripts\build-release.ps1`（加 `-Install` 可顺带覆盖安装到已连接设备）

## 构建

需要 Java 17、Android SDK 34 和 Android Gradle Plugin 8.2.0。

**签名密钥位置是硬约束**：本项目从 v1.0 起一直用同一把 debug 密钥签名（证书 SHA-256 `3d825b12…083243cb`），手机上的安装包也是这把钥匙。换一把密钥构建出来的包无法覆盖安装，会报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。密钥与口令放在 `app/signing/` 下，由该目录的 `key.properties` 指向：

```properties
storeFile=app/signing/retro-camera-debug.keystore
storePassword=android
keyAlias=androiddebugkey
keyPassword=android
```

`key.properties` 与 `.keystore` 本身不入库（见 `.gitignore`），仓库里只保留 `key.properties.example`。首次构建时复制模板并填好路径（`storeFile` 是相对 Gradle 工程根 `project/` 的路径，目录搬迁后无需修改）：

```powershell
Copy-Item app\signing\key.properties.example app\signing\key.properties
```

一键构建、打包、校验签名并生成哈希（在仓库根执行）：

```powershell
.\scripts\build-release.ps1
```

该脚本会执行 `:app:assembleRelease`、核对 APK 证书指纹、复制到仓库外的同级 `dist/`、生成 zip 与 `.sha256` sidecar。加 `-Install` 参数可顺带用 adb 覆盖安装。

<details>
<summary>手动构建命令</summary>

```powershell
$env:JAVA_HOME='E:\Environment\java\java17'
& 'C:\Users\CheN\.gradle\wrapper\dists\gradle-8.5-bin\5t9huq95ubn472n8rpzujfbqh\gradle-8.5\bin\gradle.bat' :app:assembleRelease --no-daemon
& 'E:\Environment\android-sdk\android-sdk-34\platform-tools\adb.exe' install -r .\app\build\outputs\apk\release\app-release.apk
```

</details>

两点注意：

- **不要加 `--offline`**。Gradle 缓存里缺少 `kotlin-reflect` / `kotlin-stdlib` 1.9.0，离线模式会直接失败。
- **Release 沿用 debug 签名**是为了支持覆盖安装、保留原有设置。正式上架前必须改用专用发布密钥，届时所有已安装的包都无法覆盖，需要用户明确安排卸载重装。

排查日志：

```powershell
& 'E:\Environment\android-sdk\android-sdk-34\platform-tools\adb.exe' logcat -v time -s RetroCamera:I '*:S'
```

日志记录相机、编码器、缓存裁剪、时间戳、合成与保存等状态，不记录画面或声音内容。实机反馈请附型号、系统版本、画质/回溯设置、复现步骤及相关日志。

## 文档索引

| 文档 | 内容 |
| --- | --- |
| [REQUIREMENTS_V1.md](docs/requirements/REQUIREMENTS_V1.md) | 第一期需求 R-01~R-24 与验收用例 UC-01~UC-41 |
| [REQUIREMENTS_V1_1.md](docs/requirements/REQUIREMENTS_V1_1.md) | 计时显示与有界缓存规则 |
| [REQUIREMENTS_V1_2.md](docs/requirements/REQUIREMENTS_V1_2.md) | 镜头独立设置与启动自动预拍摄 |
| [REQUIREMENTS_V2.md](docs/requirements/REQUIREMENTS_V2.md) | v2.0：按初始焦距选择摄像头（拍摄中不切换物理镜头） |
| [DEVICE_TEST_2026-09-21.md](docs/device-tests/DEVICE_TEST_2026-09-21.md) | 小米 12 首轮真机验证与时钟基线修复 |
| [DEVICE_TEST_2026-09-22.md](docs/device-tests/DEVICE_TEST_2026-09-22.md) | 前置镜像成片、4K/H.265 与相册入口回归 |
| [camera-ui-reference.html](docs/reference/camera-ui-reference.html) | 横竖屏交互参考单页（纯 JS 模拟，不调用摄像头） |
