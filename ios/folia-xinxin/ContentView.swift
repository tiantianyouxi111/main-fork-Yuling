import UIKit

final class LibraryViewController: UIViewController {

    private let model: AppModel
    private let backgroundView = GradientView(colors: [Theme.pageTop, Theme.pageBottom],
                                              start: CGPoint(x: 0.5, y: 0),
                                              end: CGPoint(x: 0.5, y: 1))
    private let tableView = UITableView(frame: .zero, style: .plain)
    private let emptyView = EmptyLibraryView()
    private let countHeaderView = LibraryCountHeaderView()
    private var addItem: UIBarButtonItem?
    private var lastHeaderWidth: CGFloat = 0

    private lazy var nowPlayingBar: NowPlayingBar = {
        return NowPlayingBar(model: model) { [weak self] in
            self?.openNowPlaying()
        }
    }()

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

        navigationItem.title = "音乐库"
        navigationItem.largeTitleDisplayMode = .always

        let settingsItem = UIBarButtonItem(title: "设置", style: .plain, target: self, action: #selector(openSettings))
        settingsItem.accessibilityLabel = "设置"
        let addItem = UIBarButtonItem(barButtonSystemItem: .add, target: self, action: #selector(openImporter))
        addItem.accessibilityLabel = "导入音乐"
        navigationItem.leftBarButtonItem = settingsItem
        navigationItem.rightBarButtonItem = addItem
        self.addItem = addItem

        tableView.translatesAutoresizingMaskIntoConstraints = false
        tableView.dataSource = self
        tableView.delegate = self
        tableView.register(TrackCell.self, forCellReuseIdentifier: TrackCell.reuseIdentifier)
        tableView.backgroundColor = .clear
        tableView.separatorStyle = .none
        tableView.rowHeight = 68
        tableView.tableFooterView = UIView(frame: .zero)
        tableView.contentInset = UIEdgeInsets(top: 0, left: 0, bottom: 12, right: 0)
        countHeaderView.frame = CGRect(x: 0, y: 0, width: view.bounds.width, height: 38)
        countHeaderView.autoresizingMask = [.flexibleWidth]
        tableView.tableHeaderView = countHeaderView
        view.addSubview(tableView)
        NSLayoutConstraint.activate([
            tableView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            tableView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            tableView.topAnchor.constraint(equalTo: view.topAnchor),
            tableView.bottomAnchor.constraint(equalTo: view.bottomAnchor)
        ])

        emptyView.onImport = { [weak self] in
            self?.openImporter()
        }
        view.addSubview(emptyView)
        NSLayoutConstraint.activate([
            emptyView.leadingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.leadingAnchor),
            emptyView.trailingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.trailingAnchor),
            emptyView.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            emptyView.bottomAnchor.constraint(equalTo: view.bottomAnchor)
        ])

        let bar = nowPlayingBar
        view.addSubview(bar)
        NSLayoutConstraint.activate([
            bar.leadingAnchor.constraint(equalTo: view.leadingAnchor, constant: 14),
            bar.trailingAnchor.constraint(equalTo: view.trailingAnchor, constant: -14),
            bar.bottomAnchor.constraint(equalTo: view.safeAreaLayoutGuide.bottomAnchor, constant: -8),
            bar.heightAnchor.constraint(equalToConstant: 62)
        ])
        bar.isHidden = true

        NotificationCenter.default.addObserver(self,
                                               selector: #selector(modelDidChange),
                                               name: .appModelDidChange,
                                               object: model)
        NotificationCenter.default.addObserver(self,
                                               selector: #selector(modelDidReportError(_:)),
                                               name: .appModelError,
                                               object: model)

        reload()
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        reload()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        let width = tableView.bounds.width
        if width > 0 && abs(width - lastHeaderWidth) > 0.5 {
            lastHeaderWidth = width
            countHeaderView.frame = CGRect(x: 0, y: 0, width: width, height: 38)
            tableView.tableHeaderView = countHeaderView
        }
    }

    // MARK: - State

    @objc private func modelDidChange() {
        reload()
    }

    private func reload() {
        let isEmpty = model.tracks.isEmpty
        emptyView.isHidden = !isEmpty
        tableView.isHidden = isEmpty

        tableView.reloadData()
        countHeaderView.setCount(model.tracks.count)
        emptyView.setImporting(model.isImporting)
        addItem?.isEnabled = !model.isImporting

        let hasTrack = model.currentTrack != nil
        nowPlayingBar.isHidden = !hasTrack
        if hasTrack {
            nowPlayingBar.reload()
        }

        let bottomInset: CGFloat = hasTrack ? 86 : 12
        tableView.contentInset = UIEdgeInsets(top: 0, left: 0, bottom: bottomInset, right: 0)
        tableView.scrollIndicatorInsets = tableView.contentInset
    }

    @objc private func modelDidReportError(_ notification: Notification) {
        guard let message = notification.userInfo?["message"] as? String, !message.isEmpty else { return }
        model.clearError()
        var presenter: UIViewController = self
        while let next = presenter.presentedViewController, !next.isBeingDismissed {
            if next is UIAlertController { return }
            presenter = next
        }
        guard presenter.view.window != nil else { return }
        let alert = UIAlertController(title: "提示", message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "好的", style: .cancel, handler: nil))
        presenter.present(alert, animated: true, completion: nil)
    }

    // MARK: - Actions

    @objc private func openSettings() {
        let controller = SettingsViewController()
        let navigation = UINavigationController(rootViewController: controller)
        navigation.applyFoliaStyle()
        navigation.modalPresentationStyle = .pageSheet
        present(navigation, animated: true, completion: nil)
    }

    @objc private func openNowPlaying() {
        guard model.currentTrack != nil else { return }
        let controller = NowPlayingViewController(model: model)
        let navigation = UINavigationController(rootViewController: controller)
        navigation.applyFoliaStyle()
        navigation.modalPresentationStyle = .pageSheet
        present(navigation, animated: true, completion: nil)
    }

    @objc private func openImporter() {
        guard !model.isImporting else { return }
        // UIDocumentPickerViewController with UTI strings works on iOS 12; UTType is iOS 14+.
        let picker = UIDocumentPickerViewController(documentTypes: ["public.audio", "org.xiph.flac"], in: .import)
        picker.delegate = self
        picker.allowsMultipleSelection = true
        present(picker, animated: true, completion: nil)
    }
}

// MARK: - Table view

extension LibraryViewController: UITableViewDataSource, UITableViewDelegate {
    func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        return model.tracks.count
    }

    func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let cell = tableView.dequeueReusableCell(withIdentifier: TrackCell.reuseIdentifier, for: indexPath) as! TrackCell
        let track = model.tracks[indexPath.row]
        cell.configure(track: track,
                       isCurrent: model.currentTrack?.id == track.id,
                       isPlaying: model.isPlaying)
        return cell
    }

    func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        guard model.tracks.indices.contains(indexPath.row) else { return }
        model.play(model.tracks[indexPath.row])
    }

    func tableView(_ tableView: UITableView,
                   trailingSwipeActionsConfigurationForRowAt indexPath: IndexPath) -> UISwipeActionsConfiguration? {
        guard model.tracks.indices.contains(indexPath.row) else { return nil }
        let track = model.tracks[indexPath.row]
        let action = UIContextualAction(style: .destructive, title: "删除") { [weak self] _, _, completion in
            DispatchQueue.main.async {
                self?.model.delete(track)
                completion(true)
            }
        }
        let configuration = UISwipeActionsConfiguration(actions: [action])
        configuration.performsFirstActionWithFullSwipe = true
        return configuration
    }
}

// MARK: - Document picker

extension LibraryViewController: UIDocumentPickerDelegate {
    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        model.importTracks(from: urls)
    }

    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
        // No-op: user cancelled the file picker.
    }
}

// MARK: - Empty state

final class EmptyLibraryView: UIView {
    var onImport: (() -> Void)?

    private let artworkView = ArtworkView(cornerRadius: 30, iconSize: 46)
    private let titleLabel = UILabel()
    private let subtitleLabel = UILabel()
    private let importButton = UIButton(type: .system)

    override init(frame: CGRect) {
        super.init(frame: frame)
        translatesAutoresizingMaskIntoConstraints = false
        backgroundColor = .clear

        artworkView.setIcon(IconFactory.musicNote(size: 46))
        artworkView.enableShadow(opacity: 0.28, radius: 18, offset: CGSize(width: 0, height: 10))

        titleLabel.text = "还没有本地音乐"
        titleLabel.font = UIFont.systemFont(ofSize: 20, weight: .semibold)
        titleLabel.textColor = Theme.primaryText
        titleLabel.textAlignment = .center
        titleLabel.numberOfLines = 1

        subtitleLabel.text = "从“文件”里导入 MP3、M4A、FLAC、WAV 等音频，\n就可以离线听歌。"
        subtitleLabel.font = UIFont.systemFont(ofSize: 15, weight: .regular)
        subtitleLabel.textColor = Theme.secondaryText
        subtitleLabel.textAlignment = .center
        subtitleLabel.numberOfLines = 0

        importButton.translatesAutoresizingMaskIntoConstraints = false
        importButton.setTitle("导入音乐", for: .normal)
        importButton.setTitleColor(.white, for: .normal)
        importButton.titleLabel?.font = UIFont.systemFont(ofSize: 16, weight: .semibold)
        importButton.backgroundColor = Theme.accent
        importButton.layer.cornerRadius = 24
        importButton.contentEdgeInsets = UIEdgeInsets(top: 13, left: 24, bottom: 13, right: 24)
        importButton.addTarget(self, action: #selector(importTapped), for: .touchUpInside)

        let stack = UIStackView(arrangedSubviews: [artworkView, titleLabel, subtitleLabel, importButton])
        stack.translatesAutoresizingMaskIntoConstraints = false
        stack.axis = .vertical
        stack.alignment = .center
        stack.spacing = 14
        stack.setCustomSpacing(18, after: artworkView)
        stack.setCustomSpacing(20, after: subtitleLabel)
        addSubview(stack)

        NSLayoutConstraint.activate([
            artworkView.widthAnchor.constraint(equalToConstant: 104),
            artworkView.heightAnchor.constraint(equalToConstant: 104),
            importButton.heightAnchor.constraint(equalToConstant: 48),
            subtitleLabel.widthAnchor.constraint(lessThanOrEqualTo: widthAnchor, constant: -56),
            stack.centerXAnchor.constraint(equalTo: centerXAnchor),
            stack.centerYAnchor.constraint(equalTo: centerYAnchor, constant: -28),
            stack.leadingAnchor.constraint(greaterThanOrEqualTo: leadingAnchor, constant: 24),
            stack.trailingAnchor.constraint(lessThanOrEqualTo: trailingAnchor, constant: -24),
            stack.topAnchor.constraint(greaterThanOrEqualTo: topAnchor, constant: 12),
            stack.bottomAnchor.constraint(lessThanOrEqualTo: bottomAnchor, constant: -12)
        ])
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func setImporting(_ importing: Bool) {
        importButton.isEnabled = !importing
        importButton.alpha = importing ? 0.7 : 1.0
        importButton.setTitle(importing ? "正在导入…" : "导入音乐", for: .normal)
    }

    @objc private func importTapped() {
        onImport?()
    }
}

// MARK: - Table header

final class LibraryCountHeaderView: UIView {
    private let label = UILabel()

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        label.font = UIFont.systemFont(ofSize: 13, weight: .medium)
        label.textColor = Theme.secondaryText
        addSubview(label)
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func setCount(_ count: Int) {
        label.text = "\(count) 首歌曲"
        setNeedsLayout()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        label.frame = CGRect(x: 20, y: bounds.height - 26, width: max(0, bounds.width - 40), height: 18)
    }
}

// MARK: - Track cell

final class TrackCell: UITableViewCell {
    static let reuseIdentifier = "TrackCell"

    private let artworkView = ArtworkView(cornerRadius: 12, iconSize: 20)
    private let titleLabel = UILabel()
    private let artistLabel = UILabel()
    private let durationLabel = UILabel()

    override init(style: UITableViewCell.CellStyle, reuseIdentifier: String?) {
        super.init(style: style, reuseIdentifier: reuseIdentifier)
        backgroundColor = .clear
        contentView.backgroundColor = .clear
        selectionStyle = .none

        titleLabel.font = UIFont.systemFont(ofSize: 16, weight: .medium)
        titleLabel.textColor = Theme.primaryText
        titleLabel.lineBreakMode = .byTruncatingTail
        titleLabel.numberOfLines = 1

        artistLabel.font = UIFont.systemFont(ofSize: 13, weight: .regular)
        artistLabel.textColor = Theme.secondaryText
        artistLabel.lineBreakMode = .byTruncatingTail
        artistLabel.numberOfLines = 1

        let textStack = UIStackView(arrangedSubviews: [titleLabel, artistLabel])
        textStack.translatesAutoresizingMaskIntoConstraints = false
        textStack.axis = .vertical
        textStack.alignment = .leading
        textStack.spacing = 3

        durationLabel.translatesAutoresizingMaskIntoConstraints = false
        durationLabel.font = UIFont.monospacedDigitSystemFont(ofSize: 13, weight: .regular)
        durationLabel.textColor = Theme.secondaryText
        durationLabel.textAlignment = .right
        durationLabel.setContentHuggingPriority(.required, for: .horizontal)
        durationLabel.setContentCompressionResistancePriority(.required, for: .horizontal)

        contentView.addSubview(artworkView)
        contentView.addSubview(textStack)
        contentView.addSubview(durationLabel)

        NSLayoutConstraint.activate([
            artworkView.leadingAnchor.constraint(equalTo: contentView.leadingAnchor, constant: 16),
            artworkView.centerYAnchor.constraint(equalTo: contentView.centerYAnchor),
            artworkView.widthAnchor.constraint(equalToConstant: 46),
            artworkView.heightAnchor.constraint(equalToConstant: 46),
            textStack.leadingAnchor.constraint(equalTo: artworkView.trailingAnchor, constant: 12),
            textStack.centerYAnchor.constraint(equalTo: contentView.centerYAnchor),
            textStack.trailingAnchor.constraint(lessThanOrEqualTo: durationLabel.leadingAnchor, constant: -8),
            durationLabel.trailingAnchor.constraint(equalTo: contentView.trailingAnchor, constant: -16),
            durationLabel.centerYAnchor.constraint(equalTo: contentView.centerYAnchor)
        ])
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func configure(track: Track, isCurrent: Bool, isPlaying: Bool) {
        titleLabel.text = track.title
        artistLabel.text = track.artist
        durationLabel.text = track.formattedDuration
        titleLabel.textColor = isCurrent ? Theme.accent : Theme.primaryText
        titleLabel.font = UIFont.systemFont(ofSize: 16, weight: isCurrent ? .semibold : .medium)
        let showWaveform = isCurrent && isPlaying
        artworkView.setIcon(showWaveform ? IconFactory.waveform(size: 20) : IconFactory.musicNote(size: 20))
    }
}