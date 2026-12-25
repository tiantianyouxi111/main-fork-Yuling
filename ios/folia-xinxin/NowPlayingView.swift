import SwiftUI

struct NowPlayingView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ZStack {
                LibraryBackground().ignoresSafeArea()
                if let track = model.currentTrack {
                    VStack(spacing: 22) {
                        Spacer(minLength: 8)

                        ZStack {
                            RoundedRectangle(cornerRadius: 36, style: .continuous)
                                .fill(LinearGradient(
                                    colors: [Color.accentColor, Color(red: 0.38, green: 0.82, blue: 0.96)],
                                    startPoint: .topLeading,
                                    endPoint: .bottomTrailing
                                ))
                                .aspectRatio(1, contentMode: .fit)
                                .shadow(color: Color.accentColor.opacity(0.28), radius: 26, x: 0, y: 16)
                            Image(systemName: model.isPlaying ? "waveform" : "music.note")
                                .font(.system(size: 88, weight: .semibold))
                                .foregroundColor(.white.opacity(0.92))
                        }
                        .padding(.horizontal, 34)

                        VStack(spacing: 6) {
                            Text(track.title)
                                .font(.title2.weight(.bold))
                                .multilineTextAlignment(.center)
                                .lineLimit(2)
                            Text(track.artist)
                                .font(.subheadline)
                                .foregroundColor(.secondary)
                        }
                        .padding(.horizontal, 24)

                        VStack(spacing: 6) {
                            Slider(
                                value: Binding(
                                    get: { model.currentTime },
                                    set: { model.seek(to: $0) }
                                ),
                                in: 0...max(model.duration, 0.01)
                            )
                            .tint(.accentColor)
                            HStack {
                                Text(formatTime(model.currentTime))
                                Spacer()
                                Text(formatTime(model.duration))
                            }
                            .font(.caption.monospacedDigit())
                            .foregroundColor(.secondary)
                        }
                        .padding(.horizontal, 30)

                        HStack(spacing: 34) {
                            Button {
                                model.previous()
                            } label: {
                                Image(systemName: "backward.fill")
                                    .font(.system(size: 26))
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("上一首")

                            Button {
                                model.togglePlayPause()
                            } label: {
                                Image(systemName: model.isPlaying ? "pause.circle.fill" : "play.circle.fill")
                                    .font(.system(size: 76))
                                    .foregroundColor(.accentColor)
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(model.isPlaying ? "暂停" : "播放")

                            Button {
                                model.next()
                            } label: {
                                Image(systemName: "forward.fill")
                                    .font(.system(size: 26))
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("下一首")
                        }
                        .padding(.top, 4)

                        Spacer()
                    }
                    .padding(.horizontal, 8)
                } else {
                    Text("暂无播放")
                        .foregroundColor(.secondary)
                }
            }
            .navigationTitle("正在播放")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("完成") { dismiss() }
                }
            }
        }
        .presentationDragIndicator(.visible)
    }
}
