import Foundation
import AVFoundation
import CoreMedia

struct Track: Identifiable, Codable, Hashable {
    let id: UUID
    var fileName: String
    var title: String
    var artist: String
    var duration: Double
    var addedAt: Date
    var relativePath: String

    var formattedDuration: String {
        duration > 0 ? formatTime(duration) : "--:--"
    }
}

func formatTime(_ seconds: Double) -> String {
    let total = max(0, Int(seconds.rounded()))
    return String(format: "%d:%02d", total / 60, total % 60)
}

enum LibraryStore {
    static var documentsDirectory: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
    }

    static var musicDirectory: URL {
        let dir = documentsDirectory.appendingPathComponent("Music", isDirectory: true)
        if !FileManager.default.fileExists(atPath: dir.path) {
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        }
        return dir
    }

    static var supportDirectory: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        let dir = base.appendingPathComponent("folia", isDirectory: true)
        if !FileManager.default.fileExists(atPath: dir.path) {
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        }
        return dir
    }

    static var libraryURL: URL {
        supportDirectory.appendingPathComponent("library.json")
    }

    static func fileURL(for track: Track) -> URL {
        musicDirectory.appendingPathComponent(track.relativePath)
    }

    static func copyIntoLibrary(from source: URL) throws -> URL {
        let dir = musicDirectory
        let fileName = source.lastPathComponent
        let base = (fileName as NSString).deletingPathExtension
        let ext = (fileName as NSString).pathExtension
        var destination = dir.appendingPathComponent(fileName)
        var index = 2
        while FileManager.default.fileExists(atPath: destination.path) {
            let candidate = ext.isEmpty ? "\(base) \(index)" : "\(base) \(index).\(ext)"
            destination = dir.appendingPathComponent(candidate)
            index += 1
        }
        try FileManager.default.copyItem(at: source, to: destination)
        return destination
    }

    /// Reads basic file metadata synchronously. Called on a background queue during import.
    static func metadata(for url: URL) -> Track {
        var title = url.deletingPathExtension().lastPathComponent
        var artist = "未知歌手"
        var seconds = 0.0
        let asset = AVURLAsset(url: url)
        for item in asset.commonMetadata {
            guard let key = item.commonKey else { continue }
            if key == .commonKeyTitle, let value = item.stringValue, !value.isEmpty {
                title = value
            } else if key == .commonKeyArtist, let value = item.stringValue, !value.isEmpty {
                artist = value
            }
        }
        let assetDuration = CMTimeGetSeconds(asset.duration)
        if assetDuration.isFinite && assetDuration > 0 {
            seconds = assetDuration
        }
        return Track(
            id: UUID(),
            fileName: url.lastPathComponent,
            title: title,
            artist: artist,
            duration: seconds,
            addedAt: Date(),
            relativePath: url.lastPathComponent
        )
    }

    static func load() -> [Track] {
        guard let data = try? Data(contentsOf: libraryURL) else { return [] }
        guard let decoded = try? JSONDecoder().decode([Track].self, from: data) else { return [] }
        return decoded.filter { FileManager.default.fileExists(atPath: fileURL(for: $0).path) }
    }

    static func save(_ tracks: [Track]) {
        guard let data = try? JSONEncoder().encode(tracks) else { return }
        try? data.write(to: libraryURL, options: .atomic)
    }
}
