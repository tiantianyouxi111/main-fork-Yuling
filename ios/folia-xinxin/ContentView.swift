import SwiftUI
import UniformTypeIdentifiers

struct ContentView: View {
    @EnvironmentObject private var model: AppModel
    @State private var showImporter = false
    @State private var showSettings = false
    @State private var showNowPlaying = false

    var body: some View {
        NavigationStack {
            ZStack {
                LibraryBackground().ignoresSafeArea()
                if model.tracks.isEmpty {
                    EmptyLibraryView(isImporting: model.isImporting) { showImporter = true }
                } else {
                    TrackList()
                }
            }
            .navigationTitle("音乐库")
            .navigationBarTitleDisplayMode(.large)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button { showSettings = true } label: {
                        Image(systemName: "gearshape")
                    }
                    .accessibilityLabel("设置")
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button { showImporter = true } label: {
                        if model.isImporting {
                            ProgressView()
                        } else {
                            Image(systemName: "plus.circle.fill")
                        }
                    }
                    .accessibilityLabel("导入音乐")
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if model.currentTrack != nil {
                    NowPlayingBar(onExpand: { showNowPlaying = true })
                        .padding(.horizontal, 14)
                        .padding(.top, 6)
                        .padding(.bottom, 8)
                }
            }
        }
        .tint(Color.accentColor)
        .fileImporter(isPresented: $showImporter, allowedContentTypes: [.audio], allowsMultipleSelection: true) { result in
            switch result {
            case .success(let urls):
                model.importTracks(from: urls)
            case .failure(let error):
                model.errorMessage = "选择文件失败：\(error.localizedDescription)"
            }
        }
        .sheet(isPresented: $showSettings) {
            SettingsView()
        }
        .sheet(isPresented: $showNowPlaying) {
            NowPlayingView()
        }
        .alert("提示", isPresented: Binding(
            get: { model.errorMessage != nil },
            set: { if !$0 { model.clearError() } }
        )) {
            Button("好的", role: .cancel) { model.clearError() }
        } message: {
            Text(model.errorMessage ?? "")
        }
    }
}

struct LibraryBackground: View {
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        LinearGradient(
            colors: colorScheme == .dark
                ? [Color(red: 0.07, green: 0.11, blue: 0.18), Color(red: 0.04, green: 0.06, blue: 0.10)]
                : [Color(red: 0.91, green: 0.96, blue: 1.0), Color(red: 0.97, green: 0.98, blue: 1.0)],
            startPoint: .top,
            endPoint: .bottom
        )
    }
}

struct EmptyLibraryView: View {
    let isImporting: Bool
    let onImport: () -> Void

    var body: some View {
        VStack(spacing: 18) {
            ZStack {
                RoundedRectangle(cornerRadius: 30, style: .continuous)
                    .fill(LinearGradient(
                        colors: [Color.accentColor, Color(red: 0.38, green: 0.79, blue: 0.96)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    ))
                    .frame(width: 104, height: 104)
                    .shadow(color: Color.accentColor.opacity(0.28), radius: 18, x: 0, y: 10)
                Image(systemName: "music.note")
                    .font(.system(size: 44, weight: .semibold))
                    .foregroundColor(.white)
            }
            .padding(.bottom, 4)

            Text("还没有本地音乐")
                .font(.title3.weight(.semibold))

            Text("从“文件”里导入 MP3、M4A、FLAC、WAV 等音频，\n就可以离线听歌。")
                .font(.subheadline)
                .foregroundColor(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 28)

            Button(action: onImport) {
                HStack(spacing: 8) {
                    if isImporting {
                        ProgressView().tint(.white)
                    } else {
                        Image(systemName: "plus")
                    }
                    Text(isImporting ? "正在导入…" : "导入音乐")
                        .fontWeight(.semibold)
                }
                .padding(.horizontal, 24)
                .padding(.vertical, 13)
                .background(Color.accentColor, in: Capsule())
                .foregroundColor(.white)
            }
            .disabled(isImporting)
            .padding(.top, 4)
        }
        .padding(.bottom, 80)
    }
}

struct TrackList: View {
    @EnvironmentObject private var model: AppModel

    var body: some View {
        List {
            Section {
                ForEach(model.tracks) { track in
                    Button {
                        model.play(track)
                    } label: {
                        TrackRow(
                            track: track,
                            isCurrent: model.currentTrack?.id == track.id,
                            isPlaying: model.isPlaying
                        )
                    }
                    .buttonStyle(.plain)
                }
                .onDelete(perform: model.delete)
            } header: {
                Text("\(model.tracks.count) 首歌曲")
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
    }
}

struct TrackRow: View {
    let track: Track
    let isCurrent: Bool
    let isPlaying: Bool

    var body: some View {
        HStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(LinearGradient(
                        colors: [Color.accentColor.opacity(0.92), Color(red: 0.45, green: 0.79, blue: 0.96)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    ))
                Image(systemName: isCurrent && isPlaying ? "waveform" : "music.note")
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundColor(.white)
            }
            .frame(width: 46, height: 46)

            VStack(alignment: .leading, spacing: 3) {
                Text(track.title)
                    .font(.system(size: 16, weight: isCurrent ? .semibold : .medium))
                    .foregroundColor(isCurrent ? .accentColor : .primary)
                    .lineLimit(1)
                Text(track.artist)
                    .font(.caption)
                    .foregroundColor(.secondary)
                    .lineLimit(1)
            }
            Spacer(minLength: 8)
            Text(track.formattedDuration)
                .font(.caption.monospacedDigit())
                .foregroundColor(.secondary)
        }
        .padding(.vertical, 4)
    }
}
