import SwiftUI

struct SettingsView: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                Section("关于") {
                    LabeledContent("应用", value: "folia-xinxin")
                    LabeledContent("版本", value: "0.5.77 (193)")
                    LabeledContent("形态", value: "iOS 本地播放 MVP")
                }
                Section("播放") {
                    Label("后台与锁屏播放", systemImage: "waveform")
                    Text("已启用后台音频与锁屏控制：锁屏/控制中心可播放、暂停、切换上下曲和拖动进度。")
                        .font(.footnote)
                        .foregroundColor(.secondary)
                }
                Section("说明") {
                    Text("当前版本先完成本地音乐导入、播放、后台控制与基础播放页；网易云/QQ/酷狗在线源、逐字歌词和液态玻璃界面会在后续版本补齐。")
                        .font(.footnote)
                        .foregroundColor(.secondary)
                }
            }
            .navigationTitle("设置")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("完成") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
    }
}
