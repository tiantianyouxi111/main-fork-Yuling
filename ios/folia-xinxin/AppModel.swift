import Foundation
import AVFoundation
import MediaPlayer
import UIKit

final class AppModel: NSObject, ObservableObject, AVAudioPlayerDelegate {
    @Published var tracks: [Track] = []
    @Published var currentTrack: Track?
    @Published var isPlaying = false
    @Published var currentTime: Double = 0
    @Published var duration: Double = 0
    @Published var isImporting = false
    @Published var errorMessage: String?

    private var player: AVAudioPlayer?
    private var progressTimer: Timer?

    override init() {
        super.init()
        tracks = LibraryStore.load()
        configureAudioSession()
        configureRemoteCommands()
    }

    deinit {
        progressTimer?.invalidate()
    }

    // MARK: - Audio session / remote controls

    private func configureAudioSession() {
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playback, mode: .default, options: [.allowAirPlay, .allowBluetoothA2DP])
            try session.setActive(true)
        } catch {
            // Simulator or restricted audio environments may reject this; playback still works when allowed.
        }
    }

    private func configureRemoteCommands() {
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.isEnabled = true
        center.pauseCommand.isEnabled = true
        center.togglePlayPauseCommand.isEnabled = true
        center.nextTrackCommand.isEnabled = true
        center.previousTrackCommand.isEnabled = true
        center.changePlaybackPositionCommand.isEnabled = true

        _ = center.playCommand.addTarget { [weak self] _ in
            DispatchQueue.main.async { self?.resume() }
            return .success
        }
        _ = center.pauseCommand.addTarget { [weak self] _ in
            DispatchQueue.main.async { self?.pause() }
            return .success
        }
        _ = center.togglePlayPauseCommand.addTarget { [weak self] _ in
            DispatchQueue.main.async { self?.togglePlayPause() }
            return .success
        }
        _ = center.nextTrackCommand.addTarget { [weak self] _ in
            DispatchQueue.main.async { self?.next() }
            return .success
        }
        _ = center.previousTrackCommand.addTarget { [weak self] _ in
            DispatchQueue.main.async { self?.previous() }
            return .success
        }
        _ = center.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let positionEvent = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            let position = positionEvent.positionTime
            DispatchQueue.main.async { self?.seek(to: position) }
            return .success
        }
        UIApplication.shared.beginReceivingRemoteControlEvents()
    }

    // MARK: - Library

    func importTracks(from urls: [URL]) {
        guard !urls.isEmpty else { return }
        isImporting = true
        errorMessage = nil
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            var added: [Track] = []
            var firstError: String?
            for url in urls {
                let scoped = url.startAccessingSecurityScopedResource()
                defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                do {
                    let destination = try LibraryStore.copyIntoLibrary(from: url)
                    added.append(LibraryStore.metadata(for: destination))
                } catch {
                    if firstError == nil {
                        firstError = "导入 \(url.lastPathComponent) 失败：\(error.localizedDescription)"
                    }
                }
            }
            DispatchQueue.main.async {
                guard let self = self else { return }
                if !added.isEmpty {
                    self.tracks.insert(contentsOf: added, at: 0)
                    LibraryStore.save(self.tracks)
                }
                self.isImporting = false
                if let firstError = firstError {
                    self.errorMessage = firstError
                }
            }
        }
    }

    func delete(at offsets: IndexSet) {
        for index in offsets.sorted(by: >) {
            guard tracks.indices.contains(index) else { continue }
            delete(tracks[index])
        }
    }

    func delete(_ track: Track) {
        if currentTrack?.id == track.id {
            stopPlayback()
            currentTrack = nil
            currentTime = 0
            duration = 0
        }
        try? FileManager.default.removeItem(at: LibraryStore.fileURL(for: track))
        tracks.removeAll { $0.id == track.id }
        LibraryStore.save(tracks)
    }

    func clearError() {
        errorMessage = nil
    }

    // MARK: - Playback

    func play(_ track: Track) {
        let url = LibraryStore.fileURL(for: track)
        guard FileManager.default.fileExists(atPath: url.path) else {
            errorMessage = "找不到音频文件：\(track.fileName)"
            return
        }
        do {
            try? AVAudioSession.sharedInstance().setActive(true)
            let newPlayer = try AVAudioPlayer(contentsOf: url)
            newPlayer.delegate = self
            newPlayer.prepareToPlay()
            newPlayer.play()
            player = newPlayer
            currentTrack = track
            currentTime = 0
            duration = newPlayer.duration > 0 ? newPlayer.duration : track.duration
            isPlaying = true
            startTimer()
            updateNowPlaying()
        } catch {
            errorMessage = "无法播放 \(track.title)：\(error.localizedDescription)"
        }
    }

    func resume() {
        guard let player = player else {
            if let track = currentTrack ?? tracks.first {
                play(track)
            }
            return
        }
        try? AVAudioSession.sharedInstance().setActive(true)
        if player.play() {
            isPlaying = true
            startTimer()
            updateNowPlaying()
        }
    }

    func pause() {
        player?.pause()
        isPlaying = false
        stopTimer()
        updateNowPlaying()
    }

    func togglePlayPause() {
        if player == nil {
            if let track = currentTrack ?? tracks.first {
                play(track)
            }
            return
        }
        if isPlaying {
            pause()
        } else {
            resume()
        }
    }

    func stopPlayback() {
        player?.stop()
        player?.delegate = nil
        player = nil
        isPlaying = false
        stopTimer()
        updateNowPlaying()
    }

    func next() {
        guard !tracks.isEmpty else { return }
        guard let current = currentTrack,
              let index = tracks.firstIndex(where: { $0.id == current.id }) else {
            play(tracks[0])
            return
        }
        play(tracks[(index + 1) % tracks.count])
    }

    func previous() {
        guard !tracks.isEmpty else { return }
        if currentTime > 3 {
            seek(to: 0)
            return
        }
        guard let current = currentTrack,
              let index = tracks.firstIndex(where: { $0.id == current.id }) else {
            play(tracks[0])
            return
        }
        let previousIndex = (index - 1 + tracks.count) % tracks.count
        play(tracks[previousIndex])
    }

    func seek(to time: Double) {
        guard let player = player else { return }
        let upper = max(duration, player.duration, 0)
        let clamped = min(max(time, 0), upper)
        player.currentTime = clamped
        currentTime = clamped
        updateNowPlaying()
    }

    private func startTimer() {
        stopTimer()
        let timer = Timer(timeInterval: 0.25, target: self, selector: #selector(tick), userInfo: nil, repeats: true)
        RunLoop.main.add(timer, forMode: .common)
        progressTimer = timer
    }

    private func stopTimer() {
        progressTimer?.invalidate()
        progressTimer = nil
    }

    @objc private func tick() {
        guard let player = player else { return }
        currentTime = player.currentTime
        if player.duration > 0 {
            duration = player.duration
        }
    }

    func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        guard flag else {
            isPlaying = false
            stopTimer()
            updateNowPlaying()
            return
        }
        guard let current = currentTrack,
              let index = tracks.firstIndex(where: { $0.id == current.id }) else {
            isPlaying = false
            stopTimer()
            updateNowPlaying()
            return
        }
        if tracks.count == 1 {
            self.player?.currentTime = 0
            self.player?.play()
            self.isPlaying = true
            startTimer()
            updateNowPlaying()
            return
        }
        play(tracks[(index + 1) % tracks.count])
    }

    private func updateNowPlaying() {
        guard let track = currentTrack else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: track.title,
            MPMediaItemPropertyArtist: track.artist,
            MPMediaItemPropertyAlbumTitle: "folia-xinxin",
            MPMediaItemPropertyPlaybackDuration: duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: currentTime,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? 1.0 : 0.0
        ]
        info[MPMediaItemPropertyPlaybackDuration] = duration
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }
}
