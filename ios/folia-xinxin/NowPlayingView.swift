import UIKit

final class NowPlayingViewController: UIViewController {

    private let model: AppModel
    private let backgroundView = GradientView(colors: [Theme.pageTop, Theme.pageBottom],
                                              start: CGPoint(x: 0.5, y: 0),
                                              end: CGPoint(x: 0.5, y: 1))
    private let scrollView = UIScrollView()
    private let contentStack = UIStackView()
    private let artworkView = ArtworkView(cornerRadius: 36, iconSize: 88)
    private let infoStack = UIStackView()
    private let titleLabel = UILabel()
    private let artistLabel = UILabel()
    private let slider = UISlider()
    private let timeRow = UIStackView()
    private let currentTimeLabel = UILabel()
    private let durationLabel = UILabel()
    private let transportStack = UIStackView()
    private let previousButton = UIButton(type: .system)
    private let playButton = UIButton(type: .custom)
    private let nextButton = UIButton(type: .system)
    private let emptyLabel = UILabel()

    init(model: AppModel) {
        self.model = model
        super.init(nibName: nil, bundle: nil)
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        NotificationCenter.default.removeObserver(self)
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = Theme.pageTop

        view.addSubview(backgroundView)
        NSLayoutConstraint.activate([
            backgroundView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            backgroundView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            backgroundView.topAnchor.constraint(equalTo: view.topAnchor),
            backgroundView.bottomAnchor.constraint(equalTo: view.bottomAnchor)
        ])

        navigationItem.title = "正在播放"
        navigationItem.largeTitleDisplayMode = .never
        let doneItem = UIBarButtonItem(title: "完成", style: .plain, target: self, action: #selector(doneTapped))
        navigationItem.rightBarButtonItem = doneItem

        scrollView.translatesAutoresizingMaskIntoConstraints = false
        scrollView.alwaysBounceVertical = true
        scrollView.showsVerticalScrollIndicator = false
        view.addSubview(scrollView)
        NSLayoutConstraint.activate([
            scrollView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            scrollView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            scrollView.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            scrollView.bottomAnchor.constraint(equalTo: view.bottomAnchor)
        ])

        artworkView.setIcon(IconFactory.musicNote(size: 88))
        artworkView.enableShadow(opacity: 0.28, radius: 26, offset: CGSize(width: 0, height: 16))

        titleLabel.textAlignment = .center
        titleLabel.numberOfLines = 2
        titleLabel.lineBreakMode = .byTruncatingTail
        titleLabel.font = UIFont.systemFont(ofSize: 22, weight: .bold)
        titleLabel.textColor = Theme.primaryText

        artistLabel.textAlignment = .center
        artistLabel.numberOfLines = 1
        artistLabel.lineBreakMode = .byTruncatingTail
        artistLabel.font = UIFont.systemFont(ofSize: 15, weight: .regular)
        artistLabel.textColor = Theme.secondaryText

        infoStack.translatesAutoresizingMaskIntoConstraints = false
        infoStack.axis = .vertical
        infoStack.alignment = .center
        infoStack.spacing = 6
        infoStack.addArrangedSubview(titleLabel)
        infoStack.addArrangedSubview(artistLabel)

        slider.translatesAutoresizingMaskIntoConstraints = false
        slider.minimumTrackTintColor = Theme.accent
        slider.maximumTrackTintColor = Theme.separator
        slider.thumbTintColor = Theme.accent
        slider.addTarget(self, action: #selector(sliderChanged), for: .valueChanged)

        let timeFont = UIFont.monospacedDigitSystemFont(ofSize: 13, weight: .regular)
        currentTimeLabel.font = timeFont
        currentTimeLabel.textColor = Theme.secondaryText
        currentTimeLabel.text = "0:00"
        currentTimeLabel.setContentHuggingPriority(.required, for: .horizontal)
        currentTimeLabel.setContentCompressionResistancePriority(.required, for: .horizontal)
        durationLabel.font = timeFont
        durationLabel.textColor = Theme.secondaryText
        durationLabel.text = "0:00"
        durationLabel.textAlignment = .right
        durationLabel.setContentHuggingPriority(.required, for: .horizontal)
        durationLabel.setContentCompressionResistancePriority(.required, for: .horizontal)
        let spacer = UIView()
        spacer.setContentHuggingPriority(.defaultLow, for: .horizontal)
        spacer.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        timeRow.translatesAutoresizingMaskIntoConstraints = false
        timeRow.axis = .horizontal
        timeRow.alignment = .center
        timeRow.spacing = 8
        timeRow.addArrangedSubview(currentTimeLabel)
        timeRow.addArrangedSubview(spacer)
        timeRow.addArrangedSubview(durationLabel)

        previousButton.translatesAutoresizingMaskIntoConstraints = false
        previousButton.tintColor = Theme.accent
        previousButton.imageView?.contentMode = .scaleAspectFit
        previousButton.setImage(IconFactory.previous(size: 26), for: .normal)
        previousButton.addTarget(self, action: #selector(previousTapped), for: .touchUpInside)

        playButton.translatesAutoresizingMaskIntoConstraints = false
        playButton.backgroundColor = Theme.accent
        playButton.layer.cornerRadius = 36
        playButton.tintColor = .white
        playButton.imageView?.contentMode = .scaleAspectFit
        playButton.setImage(IconFactory.play(size: 32), for: .normal)
        playButton.addTarget(self, action: #selector(playTapped), for: .touchUpInside)

        nextButton.translatesAutoresizingMaskIntoConstraints = false
        nextButton.tintColor = Theme.accent
        nextButton.imageView?.contentMode = .scaleAspectFit
        nextButton.setImage(IconFactory.next(size: 26), for: .normal)
        nextButton.addTarget(self, action: #selector(nextTapped), for: .touchUpInside)

        transportStack.translatesAutoresizingMaskIntoConstraints = false
        transportStack.axis = .horizontal
        transportStack.alignment = .center
        transportStack.spacing = 34
        transportStack.addArrangedSubview(previousButton)
        transportStack.addArrangedSubview(playButton)
        transportStack.addArrangedSubview(nextButton)

        contentStack.translatesAutoresizingMaskIntoConstraints = false
        contentStack.axis = .vertical
        contentStack.alignment = .center
        contentStack.spacing = 16
        contentStack.addArrangedSubview(artworkView)
        contentStack.addArrangedSubview(infoStack)
        contentStack.addArrangedSubview(slider)
        contentStack.addArrangedSubview(timeRow)
        contentStack.addArrangedSubview(transportStack)
        contentStack.setCustomSpacing(18, after: artworkView)
        contentStack.setCustomSpacing(14, after: infoStack)
        contentStack.setCustomSpacing(4, after: slider)
        contentStack.setCustomSpacing(14, after: timeRow)
        scrollView.addSubview(contentStack)

        NSLayoutConstraint.activate([
            contentStack.topAnchor.constraint(equalTo: scrollView.contentLayoutGuide.topAnchor, constant: 16),
            contentStack.bottomAnchor.constraint(equalTo: scrollView.contentLayoutGuide.bottomAnchor, constant: -26),
            contentStack.leadingAnchor.constraint(equalTo: scrollView.frameLayoutGuide.leadingAnchor, constant: 24),
            contentStack.trailingAnchor.constraint(equalTo: scrollView.frameLayoutGuide.trailingAnchor, constant: -24),

            slider.widthAnchor.constraint(equalTo: contentStack.widthAnchor),
            timeRow.widthAnchor.constraint(equalTo: contentStack.widthAnchor),

            previousButton.widthAnchor.constraint(equalToConstant: 44),
            previousButton.heightAnchor.constraint(equalToConstant: 48),
            playButton.widthAnchor.constraint(equalToConstant: 72),
            playButton.heightAnchor.constraint(equalToConstant: 72),
            nextButton.widthAnchor.constraint(equalToConstant: 44),
            nextButton.heightAnchor.constraint(equalToConstant: 48)
        ])

        let preferredWidth = artworkView.widthAnchor.constraint(equalTo: view.widthAnchor, constant: -68)
        preferredWidth.priority = UILayoutPriority(999)
        NSLayoutConstraint.activate([
            artworkView.widthAnchor.constraint(lessThanOrEqualToConstant: 260),
            artworkView.heightAnchor.constraint(equalTo: artworkView.widthAnchor),
            preferredWidth
        ])

        emptyLabel.translatesAutoresizingMaskIntoConstraints = false
        emptyLabel.text = "暂无播放"
        emptyLabel.font = UIFont.systemFont(ofSize: 15, weight: .regular)
        emptyLabel.textColor = Theme.secondaryText
        emptyLabel.isHidden = true
        view.addSubview(emptyLabel)
        NSLayoutConstraint.activate([
            emptyLabel.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            emptyLabel.centerYAnchor.constraint(equalTo: view.safeAreaLayoutGuide.centerYAnchor)
        ])

        NotificationCenter.default.addObserver(self,
                                               selector: #selector(modelDidChange(_:)),
                                               name: .appModelDidChange,
                                               object: model)
        NotificationCenter.default.addObserver(self,
                                               selector: #selector(progressDidChange(_:)),
                                               name: .appModelProgressDidChange,
                                               object: model)

        reload()
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        reload()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        let width = max(100, view.bounds.width - 48)
        if abs(titleLabel.preferredMaxLayoutWidth - width) > 0.5 {
            titleLabel.preferredMaxLayoutWidth = width
            titleLabel.invalidateIntrinsicContentSize()
            view.setNeedsLayout()
        }
    }

    // MARK: - State

    @objc private func modelDidChange(_ notification: Notification) {
        reload()
    }

    @objc private func progressDidChange(_ notification: Notification) {
        updateProgress()
    }

    private func reload() {
        guard let track = model.currentTrack else {
            contentStack.isHidden = true
            emptyLabel.isHidden = false
            return
        }
        contentStack.isHidden = false
        emptyLabel.isHidden = true

        titleLabel.text = track.title
        artistLabel.text = track.artist
        updateProgress()
        let playing = model.isPlaying
        playButton.setImage(playing ? IconFactory.pause(size: 30) : IconFactory.play(size: 32), for: .normal)
        artworkView.setIcon(playing ? IconFactory.waveform(size: 88) : IconFactory.musicNote(size: 88))
        playButton.accessibilityLabel = playing ? "暂停" : "播放"
        previousButton.accessibilityLabel = "上一首"
        nextButton.accessibilityLabel = "下一首"
    }

    private func updateProgress() {
        guard model.currentTrack != nil else { return }
        let maxDuration = max(model.duration, 0.01)
        if abs(slider.maximumValue - Float(maxDuration)) > 0.001 {
            slider.maximumValue = Float(maxDuration)
        }
        if !slider.isTracking {
            slider.value = Float(min(max(model.currentTime, 0), maxDuration))
        }
        currentTimeLabel.text = formatTime(model.currentTime)
        durationLabel.text = formatTime(model.duration)
    }

    // MARK: - Actions

    @objc private func sliderChanged() {
        let value = Double(slider.value)
        currentTimeLabel.text = formatTime(value)
        model.seek(to: value)
    }

    @objc private func previousTapped() {
        model.previous()
    }

    @objc private func playTapped() {
        model.togglePlayPause()
    }

    @objc private func nextTapped() {
        model.next()
    }

    @objc private func doneTapped() {
        dismiss(animated: true, completion: nil)
    }
}