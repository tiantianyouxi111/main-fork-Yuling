import UIKit

/// Compact floating player pinned above the bottom safe area. Uses UIBlurEffect (.extraLight) on iOS 12+.
final class NowPlayingBar: UIView {
    private let model: AppModel
    private let onExpand: () -> Void

    private let blurView = UIVisualEffectView(effect: UIBlurEffect(style: .extraLight))
    private let expandButton = UIButton(type: .custom)
    private let artworkView = ArtworkView(cornerRadius: 11, iconSize: 18)
    private let titleLabel = UILabel()
    private let artistLabel = UILabel()
    private let playButton = UIButton(type: .custom)
    private let nextButton = UIButton(type: .system)

    init(model: AppModel, onExpand: @escaping () -> Void) {
        self.model = model
        self.onExpand = onExpand
        super.init(frame: .zero)
        translatesAutoresizingMaskIntoConstraints = false

        layer.shadowColor = UIColor.black.cgColor
        layer.shadowOpacity = 0.12
        layer.shadowRadius = 16
        layer.shadowOffset = CGSize(width: 0, height: 8)

        blurView.translatesAutoresizingMaskIntoConstraints = false
        blurView.layer.cornerRadius = 24
        blurView.layer.masksToBounds = true
        blurView.layer.borderWidth = 0.8
        blurView.layer.borderColor = UIColor.white.withAlphaComponent(0.55).cgColor
        blurView.contentView.backgroundColor = UIColor.white.withAlphaComponent(0.22)
        addSubview(blurView)
        NSLayoutConstraint.activate([
            blurView.leadingAnchor.constraint(equalTo: leadingAnchor),
            blurView.trailingAnchor.constraint(equalTo: trailingAnchor),
            blurView.topAnchor.constraint(equalTo: topAnchor),
            blurView.bottomAnchor.constraint(equalTo: bottomAnchor)
        ])

        let content = blurView.contentView

        expandButton.translatesAutoresizingMaskIntoConstraints = false
        expandButton.addTarget(self, action: #selector(expandTapped), for: .touchUpInside)
        content.addSubview(expandButton)

        artworkView.isUserInteractionEnabled = false
        expandButton.addSubview(artworkView)

        titleLabel.translatesAutoresizingMaskIntoConstraints = false
        titleLabel.font = UIFont.systemFont(ofSize: 15, weight: .semibold)
        titleLabel.textColor = Theme.primaryText
        titleLabel.numberOfLines = 1
        titleLabel.lineBreakMode = .byTruncatingTail
        titleLabel.isUserInteractionEnabled = false
        expandButton.addSubview(titleLabel)

        artistLabel.translatesAutoresizingMaskIntoConstraints = false
        artistLabel.font = UIFont.systemFont(ofSize: 12, weight: .regular)
        artistLabel.textColor = Theme.secondaryText
        artistLabel.numberOfLines = 1
        artistLabel.lineBreakMode = .byTruncatingTail
        artistLabel.isUserInteractionEnabled = false
        expandButton.addSubview(artistLabel)

        playButton.translatesAutoresizingMaskIntoConstraints = false
        playButton.backgroundColor = Theme.accent.withAlphaComponent(0.14)
        playButton.layer.cornerRadius = 20
        playButton.tintColor = Theme.accent
        playButton.imageView?.contentMode = .scaleAspectFit
        playButton.addTarget(self, action: #selector(playTapped), for: .touchUpInside)
        content.addSubview(playButton)

        nextButton.translatesAutoresizingMaskIntoConstraints = false
        nextButton.tintColor = Theme.primaryText
        nextButton.imageView?.contentMode = .scaleAspectFit
        nextButton.setImage(IconFactory.next(size: 16), for: .normal)
        nextButton.addTarget(self, action: #selector(nextTapped), for: .touchUpInside)
        content.addSubview(nextButton)

        NSLayoutConstraint.activate([
            expandButton.leadingAnchor.constraint(equalTo: content.leadingAnchor),
            expandButton.topAnchor.constraint(equalTo: content.topAnchor),
            expandButton.bottomAnchor.constraint(equalTo: content.bottomAnchor),
            expandButton.trailingAnchor.constraint(equalTo: playButton.leadingAnchor, constant: -4),

            artworkView.leadingAnchor.constraint(equalTo: expandButton.leadingAnchor, constant: 14),
            artworkView.centerYAnchor.constraint(equalTo: expandButton.centerYAnchor),
            artworkView.widthAnchor.constraint(equalToConstant: 42),
            artworkView.heightAnchor.constraint(equalToConstant: 42),

            titleLabel.leadingAnchor.constraint(equalTo: artworkView.trailingAnchor, constant: 10),
            titleLabel.trailingAnchor.constraint(lessThanOrEqualTo: expandButton.trailingAnchor, constant: -6),
            titleLabel.topAnchor.constraint(equalTo: expandButton.centerYAnchor, constant: -18),

            artistLabel.leadingAnchor.constraint(equalTo: titleLabel.leadingAnchor),
            artistLabel.trailingAnchor.constraint(lessThanOrEqualTo: expandButton.trailingAnchor, constant: -6),
            artistLabel.topAnchor.constraint(equalTo: titleLabel.bottomAnchor, constant: 2),

            playButton.widthAnchor.constraint(equalToConstant: 40),
            playButton.heightAnchor.constraint(equalToConstant: 40),
            playButton.centerYAnchor.constraint(equalTo: content.centerYAnchor),
            playButton.trailingAnchor.constraint(equalTo: nextButton.leadingAnchor, constant: -2),

            nextButton.widthAnchor.constraint(equalToConstant: 32),
            nextButton.heightAnchor.constraint(equalToConstant: 44),
            nextButton.trailingAnchor.constraint(equalTo: content.trailingAnchor, constant: -10),
            nextButton.centerYAnchor.constraint(equalTo: content.centerYAnchor)
        ])
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        layer.shadowPath = UIBezierPath(roundedRect: bounds, cornerRadius: 24).cgPath
    }

    func reload() {
        guard let track = model.currentTrack else { return }
        titleLabel.text = track.title
        artistLabel.text = track.artist
        artworkView.setIcon(model.isPlaying ? IconFactory.waveform(size: 18) : IconFactory.musicNote(size: 18))
        playButton.setImage(model.isPlaying ? IconFactory.pause(size: 18) : IconFactory.play(size: 18), for: .normal)
        expandButton.accessibilityLabel = "正在播放：\(track.title)"
        playButton.accessibilityLabel = model.isPlaying ? "暂停" : "播放"
        nextButton.accessibilityLabel = "下一首"
    }

    @objc private func expandTapped() {
        onExpand()
    }

    @objc private func playTapped() {
        model.togglePlayPause()
    }

    @objc private func nextTapped() {
        model.next()
    }
}