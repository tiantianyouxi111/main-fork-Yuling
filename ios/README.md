# folia-xinxin iOS（第一阶段 MVP）

这是 folia-xinxin 的原生 iOS 版本，第一阶段先把**本地播放**跑通：

- SwiftUI 原生界面，沿用蓝底彩虹 F 图标与 `folia-xinxin` 名称
- 从系统“文件”导入音频（MP3 / M4A / FLAC / WAV 等），复制到 App 沙盒 `Documents/Music`
- 曲库列表、播放/暂停、上一首/下一首、进度拖动、删除
- 后台音频（`UIBackgroundModes = audio`）、锁屏与控制中心 Now Playing 控制
- 设置页显示版本和当前 MVP 范围

暂未包含（后续迭代）：网易云/QQ/酷狗在线源、逐字歌词与歌词样式、液态玻璃界面、均衡器与音效、应用内更新。

## 目录

```
ios/
  project.yml                 # XcodeGen 工程描述
  folia-xinxin/               # SwiftUI 源码、Info.plist、Assets.xcassets（AppIcon）
  README.md
.github/workflows/ios.yml     # macOS runner：编译 + 模拟器冒烟 + 未签名 IPA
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

- `folia-xinxin-ios-0.5.77-unsigned.ipa`：未签名真机包
- `ios-simulator-home.png`：模拟器启动后的主界面截图

## 自签安装（iPhone / iPad）

1. 在 Windows 或 Mac 安装 [Sideloadly](https://sideloadly.io/)（或 AltStore）。
2. 用数据线连接 iPhone，把未签名 IPA 拖进 Sideloadly，Apple ID 填自己的普通 Apple ID（无需付费开发者账号）。
3. 首次安装后，在 iPhone「设置 → 通用 → VPN与设备管理」信任对应开发者证书。
4. 免费证书 7 天有效，到期后用 Sideloadly 重新签一次；免费账号同时通常最多保留 3 个自签 App。

## 当前验证边界

- CI 会用 iOS Simulator 编译并启动 App、截主界面图，能验证工程、资源、Swift 代码和基础界面。
- 真机上的签名安装、后台音频、锁屏控制、音频输出和流畅度需要借用或购买一台 iPhone 后实际验证。
- 未签名 IPA 需要自签后才能安装；不能直接装到非越狱 iPhone。
