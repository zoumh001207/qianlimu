import Foundation
#if canImport(CoreGraphics)
import CoreGraphics
#endif

// 首页以逻辑点计算尺寸，屏幕安全区域由外层容器提供。
enum MobileLayout {
    static let twoColumnBreakpoint: CGFloat = 760
    static let homeMaximumWidth: CGFloat = 1200
    static let readableMaximumWidth: CGFloat = 720

    static let inset: CGFloat = 18
    static func coverHeight(_ width: CGFloat) -> CGFloat { min(205, max(115, width * 0.34)) }
}

// 竖屏完整显示远程画面时，将上下留白分别用于会话信息和触控板。
struct PortraitSessionLayout {
    static let header: CGFloat = 73
    static let tools: CGFloat = 84
    let lift: CGFloat
    let videoHeight: CGFloat
    let pointerArea: CGSize

    init?(surface: CGRect, controls: CGRect, video: CGRect) {
        let top = controls.minY - surface.minY + Self.header
        let shift = video.minY - top
        guard !surface.isEmpty, !video.isEmpty, !controls.isEmpty,
              controls.width >= 280, controls.height > controls.width,
              shift >= 0, controls.height - Self.header - video.height >= 200 else { return nil }
        self.lift = shift
        self.videoHeight = video.height
        pointerArea = CGSize(width: controls.width, height: controls.height - Self.tools)
    }
}
