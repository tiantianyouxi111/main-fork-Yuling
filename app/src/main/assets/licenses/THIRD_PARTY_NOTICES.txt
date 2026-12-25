# 第三方组件与素材

本项目包含或依赖以下第三方内容，均保留其原始许可证与版权信息。

## 上游项目

- **Folia-rust / Folia-rust-android** — Copyright (C) Techuouo520 — AGPL-3.0
  https://github.com/Techuouo520/Folia-rust
  本仓库为其修改版本，完整许可文本见 `LICENSE`。

## 内置源码（crates/）

`crates/` 下随仓库分发的代码保留各自许可证文件，例如：

- `crates/cryoglyph/` — Apache-2.0 / MIT / Zlib（见该目录 `LICENSE-*`）
- 其余 crate 的许可与版权见各目录 `Cargo.toml` 与源文件头。

## Rust 依赖

依赖版本锁定于 `Cargo.lock`，各 crate 的许可证以其发布包内的 LICENSE 为准（常见为 MIT / Apache-2.0 / MPL-2.0）。分发二进制时请随附相应许可文本。

## Android / Kotlin 依赖

AndroidX、Jetpack Compose、Media3 等按 Apache-2.0 授权；UniFFI 生成的绑定按其上游许可（MPL-2.0）使用。

## 预编译库

- `app/libs/hiddenapibypass-6.1.aar` — HiddenApiBypass（作者 Rikka），Apache-2.0，用于反射访问隐藏 API。

## 素材

- `app/src/main/assets/nebbia/` — 笔画数据由 AnimCJK 生成，按 **Arphic Public License** 分发，原文见同目录 `ARPHICPL.TXT`、`COPYING.txt`、`NOTICE.txt`；该目录内容不在 AGPL-3.0 授权范围内。
- `app/src/main/assets/shaders/` — 本项目与上游自有着色器代码，随 AGPL-3.0 分发。
- `docs/icon.png` — 本项目维护者提供的应用图标，不来自上游。
- 应用内展示的音乐平台名称与图标为各平台商标，仅用于标识对应平台，归各权利人所有，不在本项目授权范围内；本项目与这些平台无关联。

如你是权利人并认为此处署名有误，请提交 Issue，我们会及时更正。
