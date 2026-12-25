# folia-xinxin iOS（UIKit 版，支持 iOS 12+）

这是 folia-xinxin 的原生 iOS 版本。从 0.5.78 起界面由 SwiftUI 改为 **UIKit**，最低部署目标降到 **iOS 12.0**，用于适配 iPhone 5s（iOS 12.5.7）等旧设备。

## 功能

- 原生 UIKit 界面，沿用蓝底彩虹 F 图标与 `folia-xinxin` 名称，适配 4 英寸小屏
- 从系统“文件”导入音频（MP3 / M4A / FLAC / WAV 等），复制到 App 沙盒 `Documents/Music`
- 曲库列表、播放/暂停、上一首/下一首、进度拖动、左滑删除
- 后台音频（`UIBackgroundModes = audio`）、锁屏与控制中心 Now Playing 控制
- 设置页显示版本和当前 MVP 范围

暂未包含（后续迭代）：网易云/QQ/酷狗在线源、逐字歌词与歌词样式、液态玻璃界面、均衡器与音效、应用内更新。

## 目录

```
ios/
  project.yml                 # XcodeGen 工程描述（iOS 12.0）
  folia-xinxin/               # UIKit 源码、Info.plist、LaunchScreen.storyboard、Assets.xcassets
  README.md
.github/workflows/ios.yml     # 编译 + 模拟器冒烟 + 未签名 IPA
```

## 本地构建（需要 macOS + Xcode）

```bash
brew install xcodegen
cd ios
xcodegen generate
open FoliaXinxin.xcodeproj
```

- 真机直接运行：在 Xcode 的 Signing & Capabilities 里选择自己的 Apple ID（免费个人团队即可，不需要付费开发者账号），把 Bundle Identifier 改成全局唯一值，然后连 iPhone 运行。
- 模拟器：直接选一个 iPhone Simulator 运行即可。

## 用 GitHub Actions 构建未签名 IPA（不需要 Mac）

推送到 `main` 或手动触发 `iOS Build` workflow 后，在 Actions 运行页下载 `folia-xinxin-ios` artifact，里面包含：

- `folia-xinxin-ios-0.5.78-unsigned.ipa`：未签名真机包（部署目标 iOS 12.0）
- `ios-simulator-home.png`：模拟器启动后的主界面截图

## 自签安装（iPhone / iPad）

1. 在 Windows 或 Mac 安装 [Sideloadly](https://sideloadly.io/)（或 AltStore）。
2. 用数据线连接 iPhone，把未签名 IPA 拖进 Sideloadly，Apple ID 填自己的普通 Apple ID（无需付费开发者账号）。
3. 首次安装后，在 iPhone「设置 → 通用 → VPN与设备管理」信任对应开发者证书。
4. 免费证书 7 天有效，到期后用 Sideloadly 重新签一次；免费账号同时通常最多保留 3 个自签 App。

## 兼容性说明与验证边界

- 源码只使用 iOS 12 已有的 UIKit / AVFoundation / MediaPlayer / UIDocumentPicker API，不使用 SwiftUI、Combine、SF Symbols 等 iOS 13+ 能力。
- CI 的运行环境只有 Xcode 26.6（官方支持 iOS 15+ 部署目标，不包含 iOS 12 模拟器），因此只能在当前模拟器上验证启动与界面；部署目标、二进制 `LC_BUILD_VERSION minos` 与代码静态检查单独核对。
- 真机上的签名安装、后台音频、锁屏控制、音频输出和流畅度需要在 iPhone 5s 真机自签后实际验证。
- 未签名 IPA 需要自签后才能安装；不能直接装到非越狱 iPhone。