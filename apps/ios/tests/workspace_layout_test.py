"""在 Swift 可用的环境验证各屏幕的首页与会话布局。"""

from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


@unittest.skipUnless(shutil.which("swiftc") or (sys.platform == "darwin" and shutil.which("xcrun")),
                     "需要 Swift 编译器")
class WorkspaceLayoutTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        temporary = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temporary.cleanup)
        root = Path(temporary.name)
        harness = root / "main.swift"
        harness.write_text(r"""
import Foundation
#if canImport(CoreGraphics)
import CoreGraphics
#endif

switch CommandLine.arguments[1] {
case "home":
    let widths: [CGFloat] = [320, 360, 390, 412, 768]
    precondition(MobileLayout.inset == 18)
    precondition(widths.map { MobileLayout.coverHeight($0).rounded() } == [115, 122, 133, 140, 205])
    precondition(MobileLayout.homeMaximumWidth == 1200 && MobileLayout.twoColumnBreakpoint == 760)
case "portrait":
    for size in [CGSize(width: 320, height: 568), CGSize(width: 390, height: 844),
                 CGSize(width: 412, height: 915), CGSize(width: 430, height: 932)] {
        for inset: CGFloat in [0, 44, 59] {
            let surface = CGRect(origin: .zero, size: size)
            let controls = CGRect(x: 0, y: inset, width: size.width, height: size.height - inset - 34)
            let videoHeight = size.width * 9 / 16
            let video = CGRect(x: 0, y: (size.height - videoHeight) / 2, width: size.width, height: videoHeight)
            let layout = PortraitSessionLayout(surface: surface, controls: controls, video: video)!
            let localTop = video.minY - layout.lift - controls.minY
            precondition(localTop == 73 && layout.videoHeight == video.height)
            precondition(layout.pointerArea.height == controls.height - 84)
            precondition(layout.pointerArea.width == controls.width)
            precondition(layout.pointerArea.height - localTop - layout.videoHeight >= 116)
        }
    }
case "fallback":
    func available(_ w: CGFloat, _ h: CGFloat, _ videoHeight: CGFloat) -> Bool {
        let bounds = CGRect(x: 0, y: 0, width: w, height: h)
        let video = CGRect(x: 0, y: (h - videoHeight) / 2, width: w, height: videoHeight)
        return PortraitSessionLayout(surface: bounds, controls: bounds, video: video) != nil
    }
    precondition(!available(844, 390, 390))
    precondition(!available(390, 844, 838))
    precondition(!available(270, 844, 152))
    precondition(!available(390, 490, 218))
    precondition(available(390, 491, 218))
    precondition(!available(390, 844, 0))
default:
    fatalError("未知的尺寸用例")
}
""", encoding="utf-8")
        source = Path(__file__).resolve().parents[1] / "CrossDeskMobile/WorkspaceLayout.swift"
        cls.binary = root / ("layout.exe" if sys.platform == "win32" else "layout")
        compiler = ["xcrun", "swiftc"] if sys.platform == "darwin" else ["swiftc"]
        subprocess.run([*compiler, str(source), str(harness), "-o", str(cls.binary)], check=True)

    def test_home_metrics(self):
        subprocess.run([str(self.binary), "home"], check=True)

    def test_portrait_safe_area_and_pointer(self):
        subprocess.run([str(self.binary), "portrait"], check=True)

    def test_landscape_and_compact_fallback(self):
        subprocess.run([str(self.binary), "fallback"], check=True)


if __name__ == "__main__":
    unittest.main()
