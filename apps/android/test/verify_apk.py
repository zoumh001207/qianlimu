#!/usr/bin/env python3
"""Check the shipped native ABI, ELF load alignment and APK zip alignment."""
from pathlib import Path
import argparse
import json
import re
import struct
import subprocess
import zipfile


def verify_package_version(badging, version_name, version_code, *, preview=False):
    package = next((line for line in badging.splitlines() if line.startswith('package: ')), '')
    attributes = dict(re.findall(r"(\w+)='([^']*)'", package))
    expected = {'name': 'cn.qianlimu.mobile', 'versionName': version_name, 'versionCode': str(version_code)}
    # 默认校验原有的正式包名和中英文名称。预览版必须显式选择，不能根据文件名推断。
    lines = badging.splitlines()
    labels = ("application-label:'QianLiMu'", "application-label-zh-Hans:'千里目远程桌面'")
    if preview:
        expected['name'] += '.preview'
        if not version_name.endswith('-preview') or 'application-debuggable' in lines:
            raise ValueError('预览版需带 -preview 版本后缀，且不能开启应用调试')
        labels = ("application-label:'QianLiMu Preview'", "application-label-zh:'千里目预览版'",
                  "application-label-zh-Hant:'千里目預覽版'")
    for label in labels:
        if label not in lines:
            raise ValueError(f'缺少千里目应用名称 {label}')
    for key, value in expected.items():
        if attributes.get(key) != value:
            raise ValueError(f'Unexpected APK {key}: expected {value!r}, got {attributes.get(key)!r}')


def verify(path):
    with zipfile.ZipFile(path) as archive, open(path, 'rb') as raw:
        libraries = [i for i in archive.infolist() if i.filename.endswith('.so')]
        if [i.filename for i in libraries] != ['lib/arm64-v8a/libcrossdesk_android.so']:
            raise ValueError('APK must contain exactly the arm64 native controller library')
        library = libraries[0]
        data = archive.read(library)
        if data[:6] != b'\x7fELF\x02\x01' or struct.unpack_from('<H', data, 18)[0] != 183:
            raise ValueError('Native library is not little-endian ELF64 AArch64')
        offset = struct.unpack_from('<Q', data, 32)[0]
        size, count = struct.unpack_from('<HH', data, 54)
        segments = [struct.unpack_from('<IIQQQQQQ', data, offset + i * size) for i in range(count)]
        loads = [s for s in segments if s[0] == 1]
        if not loads or any(s[7] < 16384 or (s[2] - s[3]) % 16384 for s in loads):
            raise ValueError('ELF PT_LOAD segments must be aligned to at least 16 KB')
        if library.compress_type != zipfile.ZIP_STORED:
            raise ValueError('Native library must be stored uncompressed')
        raw.seek(library.header_offset + 26)
        name, extra = struct.unpack('<HH', raw.read(4))
        if (library.header_offset + 30 + name + extra) % 16384:
            raise ValueError('APK native library entry is not 16 KB aligned')
        if archive.read('assets/PRIVACY.md') != (Path(__file__).resolve().parents[3] / 'PRIVACY.md').read_bytes():
            raise ValueError('Missing or outdated bundled privacy policy')
        source = json.loads(archive.read('assets/SourceMetadata.json'))
        if source['schemaVersion'] != 1 or len(source['revision']) != 40:
            raise ValueError('Missing source revision')
        for document in source['buildDocuments']:
            if not archive.read('assets/'+document['asset']):
                raise ValueError('Missing source build instructions')
    print(f'PASS: {Path(path).name}: arm64, 16 KB ELF/ZIP alignment, privacy policy and source metadata')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path)
    parser.add_argument('--aapt2', type=Path)
    parser.add_argument('--version-name')
    parser.add_argument('--version-code', type=int)
    parser.add_argument('--preview', action='store_true', help='检查可与正式版同时安装的本地预览版')
    args = parser.parse_args()
    if args.preview or any(value is not None for value in (args.aapt2, args.version_name, args.version_code)):
        if any(value is None for value in (args.aapt2, args.version_name, args.version_code)):
            parser.error('--aapt2, --version-name and --version-code must be supplied together')
        badging = subprocess.check_output([str(args.aapt2), 'dump', 'badging', str(args.apk)], text=True)
        verify_package_version(badging, args.version_name, args.version_code, preview=args.preview)
        print(f'PASS: {args.apk.name}: versionName={args.version_name}, versionCode={args.version_code}')
    verify(args.apk)
