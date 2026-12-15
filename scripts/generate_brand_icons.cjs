// 通过同一份矢量源图生成各平台图标，保留原资源路径以兼容打包和嵌入规则。
'use strict';

const fs = require('node:fs');
const path = require('node:path');
const sharp = require('sharp');

const root = path.resolve(__dirname, '..');
const resources = 'apps/desktop/resources';
const android = 'apps/android/app/src/main/res';
const svg = fs.readFileSync(path.join(root, resources, 'brand/qianlimu.svg'), 'utf8');
const shapes = svg.match(/<path [^>]+\/>/g);
const stops = [...svg.matchAll(/stop-color="(#[A-Fa-f0-9]{6})"/g)].map(stop => stop[1]);
if (!shapes?.length || stops.length !== 3 || !svg.includes('viewBox="0 0 128 128"')) {
    throw new Error('源图须保留三个背景色标、独立图形路径和 128 单位画布');
}
const check = process.argv.includes('--check');
let count = 0;

function emit(file, bytes) {
    const dest = path.join(root, file);
    if (typeof bytes === 'string') {
        // 允许 Git 在 Windows 检出文本资源时使用 CRLF。
        if (fs.existsSync(dest) && fs.readFileSync(dest, 'utf8').replace(/\r\n/g, '\n') === bytes) {
            count++;
            return;
        }
        bytes = Buffer.from(bytes);
    }
    if (check) {
        if (!fs.existsSync(dest) || !fs.readFileSync(dest).equals(bytes)) {
            throw new Error('图标与源文件不一致，需重新生成 ' + file);
        }
    } else {
        fs.mkdirSync(path.dirname(dest), { recursive: true });
        fs.writeFileSync(dest, bytes);
    }
    count++;
}

async function render(size, square = false) {
    // 移动端由系统提供图标蒙版，iOS 图标须移除透明通道。
    const source = square ? svg.replace(/ rx="[^"]+"/, '') : svg;
    const img = sharp(Buffer.from(source), { density: 144 }).resize(size, size);
    return (square ? img.removeAlpha() : img.ensureAlpha()).png({ compressionLevel: 9 }).toBuffer();
}

function windowsIcon(images) {
    // Windows Vista 起可在 ICO 中直接嵌入多个透明 PNG 尺寸。
    const directory = Buffer.alloc(6 + images.length * 16);
    directory.writeUInt16LE(1, 2);
    directory.writeUInt16LE(images.length, 4);
    let offset = directory.length;
    images.forEach(([size, png], index) => {
        const p = 6 + index * 16;
        directory[p] = directory[p + 1] = size === 256 ? 0 : size;
        directory.writeUInt16LE(1, p + 4);
        directory.writeUInt16LE(32, p + 6);
        directory.writeUInt32LE(png.length, p + 8);
        directory.writeUInt32LE(offset, p + 12);
        offset += png.length;
    });
    return Buffer.concat([directory, ...images.map(([, png]) => png)]);
}

function chunk(type, body) {
    const header = Buffer.alloc(8);
    header.write(type, 0, 4, 'ascii');
    header.writeUInt32BE(body.length + 8, 4);
    return Buffer.concat([header, body]);
}

async function main() {
    // 桌面软件渲染器直接读取 PNG，手机和网页复用同一份 WebP 原画。
    const panorama = path.join(root, resources, 'brand/panorama.webp');
    emit(resources + '/brand/panorama.png',
        await sharp(panorama).resize(1380, 460).png({ compressionLevel: 9 }).toBuffer());
    const icons = new Map();
    for (const size of [16, 24, 32, 48, 64, 96, 128, 256, 512, 1024]) {
        icons.set(size, await render(size));
        if (size <= 512) {
            emit(resources + '/linux/crossdesk_' + size + 'x' + size + '.png', icons.get(size));
        }
    }
    emit(resources + '/windows/crossdesk.ico', windowsIcon([...icons].filter(([size]) => size <= 256)));
    const mac = { icp4: 16, icp5: 32, icp6: 64, ic07: 128, ic08: 256, ic09: 512, ic10: 1024,
                  ic11: 32, ic12: 64, ic13: 256, ic14: 512 };
    const frames = Object.entries(mac).map(([name, size]) => chunk(name, icons.get(size)));
    emit(resources + '/macos/crossdesk.icns', chunk('icns', Buffer.concat(frames)));
    // 菜单栏采用单色模板图，保留轮廓内的留白和独立指针。
    const mask = shapes.map(shape => shape.replace(/ fill="[^"]+"/, '')).join('\n  ');
    emit(resources + '/macos/status_item.svg',
        '<svg xmlns="http://www.w3.org/2000/svg" width="18" height="18" viewBox="6 6 116 116">\n  ' +
        mask + '\n</svg>\n');

    const mobile = await render(1024, true);
    emit('apps/ios/CrossDeskMobile/Assets.xcassets/AppIcon.appiconset/CrossDeskAppIcon-1024.png', mobile);
    emit('apps/harmony/AppScope/resources/base/media/app_icon.png', await render(256, true));
    emit('apps/harmony/entry/src/main/resources/base/media/mobile_brand.png', mobile);
    emit(android + '/drawable-nodpi/mobile_brand.png', mobile);
    // 分离前景和背景，避免桌面裁切时在渐变底图中出现方框。
    // 使用与主图相同的路径及填充规则，Android 13 起也可由系统进行单色着色。
    const vectorPaths = shapes.map(shape => {
        const color = shape.match(/fill="(#[A-Fa-f0-9]{6})"/)[1];
        const data = shape.match(/ d="([^"]+)"/)[1];
        const rule = shape.includes('fill-rule="evenodd"') ? ' android:fillType="evenOdd"' : '';
        return '    <path android:fillColor="' + color + '"' + rule + '\n        android:pathData="' + data + '" />';
    });
    emit(android + '/drawable/qianlimu_mark.xml',
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n' +
        '    android:width="108dp" android:height="108dp"\n' +
        '    android:viewportWidth="128" android:viewportHeight="128">\n' +
        vectorPaths.join('\n') + '\n</vector>\n');
    emit(android + '/values/qianlimu_brand.xml',
        '<resources>\n    <color name="qianlimu_launcher">' + stops[1] + '</color>\n</resources>\n');
    emit(android + '/drawable/qianlimu_sky.xml',
        '<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle">\n' +
        '    <gradient android:angle="315" android:startColor="' + stops[0] + '"\n' +
        '        android:centerColor="@color/qianlimu_launcher" android:endColor="' + stops[2] + '" />\n' +
        '</shape>\n');
    const layer = name => '    <' + name + '>\n' +
        '        <inset android:drawable="@drawable/qianlimu_mark" android:inset="17.5%" />\n' +
        '    </' + name + '>\n';
    for (const level of [26, 33]) {
        emit(android + '/mipmap-anydpi-v' + level + '/ic_launcher.xml',
            '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n' +
            '    <background android:drawable="@drawable/qianlimu_sky" />\n' +
            layer('foreground') + (level >= 33 ? layer('monochrome') : '') +
            '</adaptive-icon>\n');
    }
    emit('apps/mcp/ui/assets/crossdesk.png', icons.get(128));
    emit('plugins/crossdesk/logo.png', icons.get(256));
    console.log(check ? '已核验' : '已生成', count, '个千里目品牌资源');
}

main().catch(error => {
    console.error(error.message);
    process.exitCode = 1;
});
