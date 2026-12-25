import UIKit

enum Theme {
    static let accent = UIColor(red: 0.173, green: 0.510, blue: 0.843, alpha: 1.0)
    static let accentLight = UIColor(red: 0.38, green: 0.79, blue: 0.96, alpha: 1.0)
    static let pageTop = UIColor(red: 0.91, green: 0.96, blue: 1.0, alpha: 1.0)
    static let pageBottom = UIColor(red: 0.97, green: 0.98, blue: 1.0, alpha: 1.0)
    static let primaryText = UIColor(red: 0.07, green: 0.09, blue: 0.13, alpha: 1.0)
    static let secondaryText = UIColor(red: 0.42, green: 0.46, blue: 0.53, alpha: 1.0)
    static let groupedBackground = UIColor(red: 0.95, green: 0.97, blue: 0.99, alpha: 1.0)
    static let separator = UIColor(red: 0.86, green: 0.90, blue: 0.95, alpha: 1.0)
}

/// CAGradientLayer-backed view. Available since iOS 10 through UIGraphicsImageRenderer-free Core Animation APIs.
final class GradientView: UIView {
    override class var layerClass: AnyClass { CAGradientLayer.self }

    var gradientLayer: CAGradientLayer {
        return layer as! CAGradientLayer
    }

    init(colors: [UIColor],
         cornerRadius: CGFloat = 0,
         start: CGPoint = CGPoint(x: 0, y: 0),
         end: CGPoint = CGPoint(x: 1, y: 1)) {
        super.init(frame: .zero)
        translatesAutoresizingMaskIntoConstraints = false
        gradientLayer.colors = colors.map { $0.cgColor }
        gradientLayer.startPoint = start
        gradientLayer.endPoint = end
        layer.cornerRadius = cornerRadius
        layer.masksToBounds = cornerRadius > 0
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }
}

extension UINavigationController {
    /// Transparent navigation bar with the blue accent used across the app.
    func applyFoliaStyle() {
        let bar = navigationBar
        bar.setBackgroundImage(UIImage(), for: .default)
        bar.shadowImage = UIImage()
        bar.isTranslucent = true
        bar.tintColor = Theme.accent
        bar.titleTextAttributes = [
            .foregroundColor: Theme.primaryText,
            .font: UIFont.systemFont(ofSize: 17, weight: .semibold)
        ]
        if #available(iOS 11.0, *) {
            bar.largeTitleTextAttributes = [
                .foregroundColor: Theme.primaryText,
                .font: UIFont.systemFont(ofSize: 34, weight: .bold)
            ]
        }
    }
}

/// Vector icons drawn with UIKit so the app does not rely on SF Symbols (iOS 13+).
enum IconFactory {
    private static func templateImage(size: CGSize, draw: (CGContext) -> Void) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = UIScreen.main.scale
        format.opaque = false
        let image = UIGraphicsImageRenderer(size: size, format: format).image { rendererContext in
            draw(rendererContext.cgContext)
        }
        return image.withRenderingMode(.alwaysTemplate)
    }

    static func play(size: CGFloat) -> UIImage {
        return templateImage(size: CGSize(width: size, height: size)) { _ in
            let path = UIBezierPath()
            let w = size
            let h = size
            path.move(to: CGPoint(x: w * 0.30, y: h * 0.17))
            path.addLine(to: CGPoint(x: w * 0.83, y: h * 0.50))
            path.addLine(to: CGPoint(x: w * 0.30, y: h * 0.83))
            path.close()
            path.lineJoinStyle = .round
            path.lineWidth = w * 0.06
            UIColor.black.setFill()
            UIColor.black.setStroke()
            path.fill()
            path.stroke()
        }
    }

    static func pause(size: CGFloat) -> UIImage {
        return templateImage(size: CGSize(width: size, height: size)) { _ in
            UIColor.black.setFill()
            let barWidth = size * 0.22
            let barHeight = size * 0.62
            let y = size * 0.19
            let left = UIBezierPath(roundedRect: CGRect(x: size * 0.20, y: y, width: barWidth, height: barHeight),
                                    cornerRadius: barWidth * 0.35)
            let right = UIBezierPath(roundedRect: CGRect(x: size - size * 0.20 - barWidth, y: y, width: barWidth, height: barHeight),
                                     cornerRadius: barWidth * 0.35)
            left.fill()
            right.fill()
        }
    }

    static func next(size: CGFloat) -> UIImage {
        return templateImage(size: CGSize(width: size, height: size)) { _ in
            UIColor.black.setFill()
            let triangle = UIBezierPath()
            triangle.move(to: CGPoint(x: size * 0.16, y: size * 0.20))
            triangle.addLine(to: CGPoint(x: size * 0.60, y: size * 0.50))
            triangle.addLine(to: CGPoint(x: size * 0.16, y: size * 0.80))
            triangle.close()
            triangle.fill()
            let bar = UIBezierPath(roundedRect: CGRect(x: size * 0.68, y: size * 0.20, width: size * 0.14, height: size * 0.60),
                                    cornerRadius: size * 0.05)
            bar.fill()
        }
    }

    static func previous(size: CGFloat) -> UIImage {
        return templateImage(size: CGSize(width: size, height: size)) { context in
            context.translateBy(x: size, y: 0)
            context.scaleBy(x: -1, y: 1)
            UIColor.black.setFill()
            let triangle = UIBezierPath()
            triangle.move(to: CGPoint(x: size * 0.16, y: size * 0.20))
            triangle.addLine(to: CGPoint(x: size * 0.60, y: size * 0.50))
            triangle.addLine(to: CGPoint(x: size * 0.16, y: size * 0.80))
            triangle.close()
            triangle.fill()
            let bar = UIBezierPath(roundedRect: CGRect(x: size * 0.68, y: size * 0.20, width: size * 0.14, height: size * 0.60),
                                    cornerRadius: size * 0.05)
            bar.fill()
        }
    }

    static func musicNote(size: CGFloat) -> UIImage {
        let rect = CGRect(x: 0, y: 0, width: size, height: size)
        let format = UIGraphicsImageRendererFormat()
        format.scale = UIScreen.main.scale
        format.opaque = false
        let image = UIGraphicsImageRenderer(size: rect.size, format: format).image { _ in
            let paragraph = NSMutableParagraphStyle()
            paragraph.alignment = .center
            let attributes: [NSAttributedString.Key: Any] = [
                .font: UIFont.systemFont(ofSize: size * 0.82, weight: .semibold),
                .foregroundColor: UIColor.black,
                .paragraphStyle: paragraph
            ]
            let string = NSAttributedString(string: "♪", attributes: attributes)
            let textSize = string.size()
            string.draw(at: CGPoint(x: (size - textSize.width) / 2,
                                    y: (size - textSize.height) / 2 - size * 0.02))
        }
        return image.withRenderingMode(.alwaysTemplate)
    }

    static func waveform(size: CGFloat) -> UIImage {
        return templateImage(size: CGSize(width: size, height: size)) { _ in
            UIColor.black.setFill()
            let heights: [CGFloat] = [0.34, 0.58, 0.88, 0.66, 0.40]
            let barWidth = size * 0.10
            let gap = size * 0.08
            let totalWidth = CGFloat(heights.count) * barWidth + CGFloat(heights.count - 1) * gap
            var x = (size - totalWidth) / 2
            for factor in heights {
                let height = size * factor
                let rect = CGRect(x: x, y: (size - height) / 2, width: barWidth, height: height)
                UIBezierPath(roundedRect: rect, cornerRadius: barWidth / 2).fill()
                x += barWidth + gap
            }
        }
    }
}

/// Rounded gradient artwork tile with a template icon. The outer view owns the shadow,
/// while the inner gradient view clips its corners.
final class ArtworkView: UIView {
    private let gradientView: GradientView
    private let iconView = UIImageView()
    private let cornerRadiusValue: CGFloat
    private var iconWidthConstraint: NSLayoutConstraint!
    private var iconHeightConstraint: NSLayoutConstraint!

    init(cornerRadius: CGFloat, iconSize: CGFloat, colors: [UIColor] = [Theme.accent, Theme.accentLight]) {
        cornerRadiusValue = cornerRadius
        gradientView = GradientView(colors: colors, cornerRadius: cornerRadius)
        super.init(frame: .zero)
        translatesAutoresizingMaskIntoConstraints = false

        addSubview(gradientView)
        NSLayoutConstraint.activate([
            gradientView.leadingAnchor.constraint(equalTo: leadingAnchor),
            gradientView.trailingAnchor.constraint(equalTo: trailingAnchor),
            gradientView.topAnchor.constraint(equalTo: topAnchor),
            gradientView.bottomAnchor.constraint(equalTo: bottomAnchor)
        ])

        iconView.translatesAutoresizingMaskIntoConstraints = false
        iconView.contentMode = .scaleAspectFit
        iconView.tintColor = .white
        iconView.isUserInteractionEnabled = false
        addSubview(iconView)
        iconWidthConstraint = iconView.widthAnchor.constraint(equalToConstant: iconSize)
        iconHeightConstraint = iconView.heightAnchor.constraint(equalToConstant: iconSize)
        NSLayoutConstraint.activate([
            iconView.centerXAnchor.constraint(equalTo: centerXAnchor),
            iconView.centerYAnchor.constraint(equalTo: centerYAnchor),
            iconWidthConstraint,
            iconHeightConstraint
        ])
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func setIcon(_ image: UIImage) {
        iconView.image = image
    }

    func enableShadow(opacity: Float, radius: CGFloat, offset: CGSize) {
        layer.shadowColor = Theme.accent.cgColor
        layer.shadowOpacity = opacity
        layer.shadowRadius = radius
        layer.shadowOffset = offset
        setNeedsLayout()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        if layer.shadowOpacity > 0 {
            layer.shadowPath = UIBezierPath(roundedRect: bounds, cornerRadius: cornerRadiusValue).cgPath
        }
    }
}