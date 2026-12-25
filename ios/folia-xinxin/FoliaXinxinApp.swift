import UIKit

/// UIKit app lifecycle (no SceneDelegate / SwiftUI App) so iOS 12 is supported.
@main
final class AppDelegate: UIResponder, UIApplicationDelegate {
    var window: UIWindow?
    private let model = AppModel()

    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        let window = UIWindow(frame: UIScreen.main.bounds)
        let library = LibraryViewController(model: model)
        let navigation = UINavigationController(rootViewController: library)
        navigation.applyFoliaStyle()
        navigation.navigationBar.prefersLargeTitles = true
        window.rootViewController = navigation
        self.window = window
        window.makeKeyAndVisible()
        return true
    }
}