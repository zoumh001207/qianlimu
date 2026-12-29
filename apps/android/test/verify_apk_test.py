"""单独验证官网包和预览包的身份，避免两者在打包时混用。"""
import unittest
from verify_apk import verify_package_version


class PackageIdentityTest(unittest.TestCase):
    release = """package: name='cn.qianlimu.mobile' versionCode='16' versionName='1.7.16'
application-label:'QianLiMu'
application-label-zh-Hans:'千里目远程桌面'
"""
    preview = """package: name='cn.qianlimu.mobile.preview' versionCode='16' versionName='1.7.16-preview'
application-label:'QianLiMu Preview'
application-label-zh:'千里目预览版'
application-label-zh-Hant:'千里目預覽版'
"""

    def test_release_remains_the_default(self):
        verify_package_version(self.release, '1.7.16', 16)
        with self.assertRaises(ValueError):
            verify_package_version(self.preview, '1.7.16-preview', 16)

    def test_preview_must_be_distinct_and_non_debuggable(self):
        verify_package_version(self.preview, '1.7.16-preview', 16, preview=True)
        for invalid in (self.release, self.preview.replace('.mobile.preview', '.mobile'),
                        self.preview.replace('預覽版', ''), self.preview.replace('预览版', ''),
                        self.preview.replace('QianLiMu Preview', 'QianLiMu'),
                        self.preview + 'application-debuggable\n'):
            with self.subTest(badging=invalid), self.assertRaises(ValueError):
                verify_package_version(invalid, '1.7.16-preview', 16, preview=True)

    def test_preview_needs_its_suffix_and_correct_version(self):
        with self.assertRaises(ValueError):
            verify_package_version(self.preview.replace('-preview', ''), '1.7.16', 16, preview=True)
        with self.assertRaises(ValueError):
            verify_package_version(self.preview, '1.7.16-preview', 17, preview=True)


if __name__ == '__main__':
    unittest.main()
