import UIKit

final class SettingsViewController: UIViewController {

    private struct Row {
        let title: String
        let detail: String?
        let isNote: Bool
    }

    private struct Section {
        let title: String
        let rows: [Row]
        let footer: String?
    }

    private let sections: [Section] = [
        Section(title: "关于",
                rows: [
                    Row(title: "应用", detail: "folia-xinxin", isNote: false),
                    Row(title: "版本", detail: "0.5.78 (194)", isNote: false),
                    Row(title: "形态", detail: "iOS 本地播放 MVP · 支持 iOS 12+", isNote: false)
                ],
                footer: nil),
        Section(title: "播放",
                rows: [
                    Row(title: "后台与锁屏播放", detail: "已启用", isNote: false)
                ],
                footer: "已启用后台音频与锁屏控制：锁屏/控制中心可播放、暂停、切换上下曲和拖动进度。"),
        Section(title: "说明",
                rows: [
                    Row(title: "当前版本先完成本地音乐导入、播放、后台控制与基础播放页；网易云/QQ/酷狗在线源、逐字歌词和液态玻璃界面会在后续版本补齐。",
                        detail: nil,
                        isNote: true)
                ],
                footer: nil)
    ]

    private let tableView = UITableView(frame: .zero, style: .grouped)

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = Theme.groupedBackground

        navigationItem.title = "设置"
        navigationItem.largeTitleDisplayMode = .never
        let doneItem = UIBarButtonItem(title: "完成", style: .plain, target: self, action: #selector(doneTapped))
        navigationItem.rightBarButtonItem = doneItem

        tableView.translatesAutoresizingMaskIntoConstraints = false
        tableView.dataSource = self
        tableView.delegate = self
        tableView.backgroundColor = Theme.groupedBackground
        tableView.separatorColor = Theme.separator
        tableView.rowHeight = UITableView.automaticDimension
        tableView.estimatedRowHeight = 48
        tableView.tableFooterView = UIView(frame: .zero)
        view.addSubview(tableView)
        NSLayoutConstraint.activate([
            tableView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            tableView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            tableView.topAnchor.constraint(equalTo: view.topAnchor),
            tableView.bottomAnchor.constraint(equalTo: view.bottomAnchor)
        ])
    }

    @objc private func doneTapped() {
        dismiss(animated: true, completion: nil)
    }
}

extension SettingsViewController: UITableViewDataSource, UITableViewDelegate {
    func numberOfSections(in tableView: UITableView) -> Int {
        return sections.count
    }

    func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        return sections[section].rows.count
    }

    func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        return sections[section].title
    }

    func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        return sections[section].footer
    }

    func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let reuseIdentifier = "SettingsCell"
        let cell = tableView.dequeueReusableCell(withIdentifier: reuseIdentifier)
            ?? UITableViewCell(style: .value1, reuseIdentifier: reuseIdentifier)
        let row = sections[indexPath.section].rows[indexPath.row]
        cell.selectionStyle = .none
        cell.accessoryType = .none
        cell.backgroundColor = .white
        cell.textLabel?.text = row.title
        cell.textLabel?.textColor = row.isNote ? Theme.secondaryText : Theme.primaryText
        cell.textLabel?.font = row.isNote
            ? UIFont.systemFont(ofSize: 13, weight: .regular)
            : UIFont.systemFont(ofSize: 15, weight: .regular)
        cell.textLabel?.numberOfLines = row.isNote ? 0 : 1
        cell.detailTextLabel?.text = row.detail
        cell.detailTextLabel?.textColor = Theme.secondaryText
        cell.detailTextLabel?.font = UIFont.systemFont(ofSize: 15, weight: .regular)
        cell.detailTextLabel?.numberOfLines = 1
        return cell
    }

    func tableView(_ tableView: UITableView, willDisplayFooterView view: UIView, forSection section: Int) {
        guard let footerView = view as? UITableViewHeaderFooterView else { return }
        footerView.contentView.backgroundColor = .clear
        footerView.textLabel?.font = UIFont.systemFont(ofSize: 13, weight: .regular)
        footerView.textLabel?.textColor = Theme.secondaryText
        footerView.textLabel?.numberOfLines = 0
    }
}