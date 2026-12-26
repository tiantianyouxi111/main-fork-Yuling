# folia-xinxin

<div align="center">
<img src="docs/icon.png" width="120" alt="folia-xinxin">
</div>

folia-xinxin 是一款 Android 本地/在线音乐播放器，基于开源项目 **Folia-rust-android**（作者 Techuouo520，AGPL-3.0）二次开发。项目早期名为「屿灵（Yuling）」，0.5.76 起对外品牌统一为 **folia-xinxin**（当前版本 0.5.81），分叉版 Android 包名改为 `top.izuna.forkyuling.foliaxinxin`。

> 本项目是**第三方修改版**，与上游 Folia-rust / Folia-rust-android 的作者无隶属关系，也未获得其官方背书。上游名称与标识归上游作者所有，本项目不使用其名称、图标作为自身品牌。

- 许可证：**AGPL-3.0**（见 [LICENSE](LICENSE)）
- 上游仓库：https://github.com/Techuouo520/Folia-rust
- 发布页：https://github.com/tiantianyouxi111/main-fork-Yuling/releases
- 修改说明与声明：[NOTICE](NOTICE)
- 第三方组件：[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)

## 与上游的差异

本仓库基于 Folia-rust-android 的 v0.1.2 源码快照（对应原版 0.1.0.24 功能面）修改，主要变更：

1. **品牌**：应用名保持 `folia-xinxin`（早期为「屿灵」；分叉版包名自 0.5.81 起改为 `top.izuna.forkyuling.foliaxinxin`），图标替换为自有设计；Kotlin 包命名空间（含 uniffi 绑定）统一改为 `top.izuna.yuling`，不再使用上游命名空间。
2. **移除两个在线音源**：波点音乐、汽水音乐在 Rust 内核层不再注册（删除 provider 与 feature），不是界面隐藏；曲库来源仅保留网易云、酷狗、QQ 音乐。
3. **移除赞助条**：歌词页赞助卡片、多语言赞助文案、`sponsors.json` 全部删除。
4. **关于页重做**：版本卡、设备架构 / 正式版标签、检查更新、更新源、包名与来源说明。
5. **应用内更新**：固定读取自有 GitHub Releases 的最新版本，优先通过页面解析避免 API 限流；下载带国内镜像回退，下载后校验包名、版本号与签名证书，再交系统安装器。已移除上游的签名自动更新通道（`UpdateManager`），不会请求上游更新域名。
6. **下载目录**：默认 `Music/Yuling`。
7. **性能**：封面解码上限 768、主页目录刷新降频、封面等待超时收敛；动画效果未删减。

因为基于 0.1.2 内核，原版 beta 线中的**评论、黑胶唱片、杜比音效、臻品母带、下载中心**等能力不在本版本内。

## 功能

- 本地音乐扫描与播放、播放队列、后台播放与通知栏控制
- 网易云 / 酷狗 / QQ 音乐扫码登录、搜索、歌单与在线播放
- 手机 / 平板双布局，资料库支持「网格 / Bravais 墙面」双模式与独立合集页
- 液态玻璃界面与控件：设置侧栏、分段胶囊（滑块滑动时整块玻璃胶囊拉伸跨接首尾、到位回缩并抖动）、搜索面板、全屏进度条、悬浮播放条
- 莫奈歌词（彩虹逐字、重点词特效、多语言浪漫句）、心象歌词与镜台舞台
- 音效与均衡器、深浅色与外观设置、歌词导入导出
- 应用内检查更新（自有 GitHub Releases + 国内镜像）

## 构建

环境要求：

- JDK 17
- Android SDK：platform 37、build-tools 36.0.0、NDK `29.0.14206865`
- Rust `1.99.1`（见 `rust-toolchain.toml`）与 `cargo-ndk`
- `LIBCLANG_PATH` 指向 NDK 自带 libclang

```bash
cp local.properties.example local.properties   # 填入 sdk.dir
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk
export LIBCLANG_PATH=$ANDROID_HOME/ndk/29.0.14206865/toolchains/llvm/prebuilt/linux-x86_64/lib
./gradlew :app:assembleRelease
```

发布版与调试版的区别：

- `Release`：包名 `top.izuna.forkyuling.foliaxinxin`，非 debuggable，桌面名 `folia-xinxin`；
- `Debug`：包名 `top.izuna.forkyuling.foliaxinxin.debug`，桌面名同样为 `folia-xinxin`，仅本地调试使用。

签名通过环境变量或 `local.properties` 提供，**不要把 keystore 与口令提交到仓库**：

```
RELEASE_STORE_FILE=/absolute/path/release.jks
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=...
RELEASE_KEY_PASSWORD=...
```

未提供签名配置时，Release 变体会回落到当前本机 debug 证书，仅适合自用分发与本地验证；正式对外分发请配置独立 release keystore。注意：Debug 版与 Release 版包名不同、签名证书可能不同，不能相互覆盖安装；从旧 Debug 版切换到 Release 版需要手动安装一次。

## 更新源

更新地址固定为 `https://github.com/tiantianyouxi111/main-fork-Yuling/releases`（写入 `BuildConfig.UPDATE_SOURCE` 与 `resValue update_source`），构建时不再需要外部参数。App 内「设置 → 关于 → 更新 → 检查更新」会读取该仓库最新 Release 的 APK 资产。

## 许可证与义务（重要）

本项目沿用上游的 **GNU Affero General Public License v3.0**：

- 你可以复制、修改、分发本项目，但分发（包括以网络服务方式提供）时必须同样以 AGPL-3.0 提供完整对应源码，并保留版权与修改声明。
- 本仓库即为对应源码；若你分发 APK，请同时给出本仓库地址。
- 请勿移除源码文件头部的上游版权信息。

## 致谢

液态玻璃与水滴镜片控件的实现思路参考了以下两位作者的开源项目，感谢分享：

- [yinzige/liquid-glass](https://github.com/yinzige/liquid-glass)：液态玻璃底栏、镜片跟手拖动与吸附、光学场与背景折射思路。
- [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)：Lens 折射、色散、圆角矩形折射与玻璃材质分层思路。

本项目未直接引入上述项目的二进制库或源码，相关视觉效果是结合本项目的 Compose/Kotlin 与 Rust 渲染结构重新实现的；两个项目的著作权与许可归各自作者所有。

## 商标与第三方

- `folia-xinxin` 名称与图标由本项目维护者提供。
- 「Folia」「Folia-rust」等名称与标识归上游作者所有；本项目仅作事实性来源说明，不主张任何关联或授权。
- 内置的在线音乐接口来自第三方平台，本项目不托管任何音乐内容；使用时请遵守各平台服务条款与当地法律。
- 第三方库与素材的许可见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 免责声明

本项目按“现状”提供，不附带任何担保。在线接口可能随平台策略变化而失效；请自行承担使用风险，并仅用于个人学习与研究。