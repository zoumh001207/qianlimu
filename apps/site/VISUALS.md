# 官网视觉资源

官网、PC 和手机保留[千里目的原标志](../desktop/resources/brand/qianlimu.svg)。官网首屏、账号中心和快速连接面板共用雪山画面与深蓝遮罩。设备码、状态和操作由界面实时绘制，不能烘焙进底图。

[交互体验资源](experience/art)沿用已确认的设计稿。天空用于在线体验的外层背景，海岛和雪山用于设备封面，高铁、家人和咖啡馆用于场景介绍。桌面端的插画在[公共品牌资源](../desktop/resources/brand)，手机端使用同一组图。真实远程画面只在用户开启保存预览且缩略图存在时显示。

[官网使用教程](pages/guide.html)使用[桌面软件渲染测试画面](../../docs/images/qianlimu-workspace-lan.png)，宽 1156、高 746，地址与设备均为测试数据。三个相对定位框分别对应本机地址、远程地址和发起连接按钮。更新截图后运行 `npm run test:website` 检查三步定位。

## 当前字体和图标

交互体验通过 `build.mjs` 打包 Manrope、Noto Sans SC 字体子集、Lucide 线性图标和 Font Awesome 品牌图标。[随站点分发的许可](experience/bundle/orbit-license.txt)同时收入独立离线文件。品牌图标保留 Fonticons 署名和 CC BY 4.0 许可。网页只从本站加载脚本、字体与图片。

## 早期插画与字体记录

[原版蓝色山水画](../desktop/resources/brand/panorama.webp)及其轻量版本 [scroll.webp](assets/scroll.webp)随项目保存。原透明设备图和桥、帆、亭三幅小景放在 [assets](assets)。以下记录对应早期设计，供维护现有资源时查阅。

## 字体维护

- 首屏书法字采用 [Ma Shan Zheng](https://fonts.google.com/specimen/Ma+Shan+Zheng) 400，文件为 [brush.woff2](assets/brush.woff2)，保留[许可证和版权原文](assets/brush-license.txt)。
- 标识与正文标题采用 [Noto Serif SC](https://fonts.google.com/noto/specimen/Noto+Serif+SC) 700，文件为 [serif.woff2](assets/serif.woff2)，保留[许可证和版权原文](assets/serif-license.txt)。
- 字体来自 Google Fonts 的指定字形子集。只在准备素材时获取。部署包包含字体与许可证，浏览时不向第三方请求字体。调整标题文字时核对所需字形，必要时用公开标题更新子集和许可文件，确认 WOFF2 格式后再构建。系统字体作为回退。

## 插画生成原文

以下记录每次生成的完整提示词。此文档仅在项目内保存，构建器不会发布它。

### 初稿浅绛山水背景

这份提示词对应早期方案。最终上线的蓝色版改用项目原画。

```text
Use case: stylized-concept. Repaint the reference landscape into an original, refined Chinese handscroll background in muted celadon, gray-jade, and soft ink wash. Target dimensions 2400 × 1000 (ultrawide panoramic ~2.4:1). This is a pure continuous landscape artwork to sit BEHIND a full-bleed website hero with live HTML. Output the painting alone. NO devices, NO type, NO text, NO seal marks, NO logos, NO symbols, NO UI.
Art direction: exquisite restrained contemporary Song dynasty inspired shanshui, 大面积留白，浅绛青绿水墨，云烟远岫，宣纸肌理。Soft unbleached warm white rice-paper sky with an extremely fine irregular natural fiber texture, luminous nearly-white lake mist, subtle gradients of finely stippled and dry-brushed turquoise gray ink, celadon layers of misty distant hills dissolving into white space, fog pooling in deep valleys. Controlled painterly marks and tactile dry brush. A few tiny brushed elegant birds flying toward the far hills in the sky, and the most delicate specks of orange-gold on the edge of a distant ridge. No oversized sun.
Composition is crucial. The upper 25% across entire canvas is essentially empty pale ivory paper sky, light enough to put dark text on. The left 45% middle is also very open nearly white pale mist for typography. Real detail concentrated along the VERY BOTTOM and the extreme outer corners. At the far right edge layered graceful jade mountain ranges, with a dark ink-teal outcrop and delicate antique pine tree entering at far right lower corner. At the extreme bottom LEFT corner draw a beautiful short cropped rocky outcrop with finely detailed silhouetted slender pines, not too tall, fading to mist toward the middle. Along the bottom is open silvery water with a few ripples. At 42% across, 84% down the image place one tiny, elegant but discernible traditional skiff with a single small burnt amber sail reflecting in the water. Center and midright stay airy and pale behind a product to be added later. Highest contrast only at left and right bottom edges. Unlike the source, no saturated cobalt blue, no kitschy gold lines, no flat vector layers, no hard horizon, no loud digital gradients, no texture overlays, no paper borders. This is understated, ethereal, luxuriously crafted, serene and very wide.
```

### 电脑与手机同屏示意

[duet.webp](assets/duet.webp) · [duet-small.webp](assets/duet-small.webp)

```text
Use case: product-mockup. Create one immaculate studio product render with TRUE transparent background, for the right 650 × 415 slot of the Chinese remote desktop website QianLiMu. Wide horizontal 3:2 canvas, as high resolution as possible. The reference image is the project's own brand wallpaper. Use the reference's mist, lake, tiny boat, peaks, and traditional pavilion as the full desktop wallpaper on BOTH displays, reinterpreted in richly luminous verdigris, peacock teal, dark ink blue, blue-green mineral pigment, warm ivory cloud and a restrained apricot sunrise. Each device should show the exact same gorgeous scene to express mirroring. No words, numbers, labels, UI, glyphs or logos anywhere. No lettering. Just one very small white standard mouse-pointer arrow with dark edge floating on both displays in the same position over a darker ridge.
Main subject: one large, precision engineered, physical open laptop and one smaller real Android smartphone in LANDSCAPE orientation propped in front of the lower RIGHT of the laptop screen with its bottom edge very slightly below the laptop base. The phone extends slightly out to right of the laptop. Front three-quarter viewpoint very close to straight on, our view slightly above, laptop subtly turned toward the left so we see a little of keyboard and palm rest but mainly the screen. Beautiful graphite aluminum, fine dark keyboard with sensible key shapes, slightly rounded corners, very slim premium black bezel NO notch, discreet rim highlights, slender silver front edge and proper hinge. Phone with slim rounded black border, very small punch hole camera. Arrange so laptop display dominates and both screens are very clear and readable, smartphone width 38% of laptop width. They should feel like an expensive true premium tech campaign packshot, not illustration. Distinct glass and precision metal reflections, no mockup rectangles. Devices fill canvas with just 3-5% clear space. Whole objects visible, nothing cropped. Well grounded by only a subtle contact shadow. Everything OUTSIDE the devices is transparent, including between screen and keyboard where applicable. No other objects, no background floor, no tabletop, no ambient graphics, no floating elements, no cables, no human, no icons outside devices, no text or personal information, no watermarks.
```

### 局域网直连

[bridge.webp](assets/bridge.webp)

```text
Create one standalone, miniature Chinese landscape painting vignette on a genuinely transparent background. Website editorial spot illustration, square 1:1, to be legible at 90x90px. Use the reference painting only for its colors and watercolor technique. An elegant rounded fan painting with a visually clear single pale ancient stone arch bridge joining two small pine-covered shores over aquamarine water, a lone tiny deep vermilion maple in the distance, one distant misty jade peak and two reflected ink strokes below the bridge. Highly legible bridge shape centered in front. The silhouette of the entire painting is nearly round like a round silk fan, natural fine edges softly dissolving to transparency. No handle or border. Premium restrained Song-style shanshui illustration for a modern Chinese brand. Strong deep petrol-green details, jade, moss, watercolor washes and a small warm accent. White sky is transparent. Strength and clarity appropriate for a tiny icon. Fill 90 percent of the frame. No background outside the medallion, NO typography, writing, seals, frames, mockup or devices.
```

### 跨网络协助

[sail.webp](assets/sail.webp)

```text
Create one tiny, standalone round fan shanshui landscape painting vignette on a genuinely transparent background. Website editorial spot illustration, square 1:1, legible at 90x90px. Use the reference painting only for its colors and watercolor technique. The focal point is a graceful traditional Chinese wooden sailing junk boat with one magnificent big filled burnt-orange sail, tilting to the right, sailing between misty green karst mountain peaks. A few delicately painted dark teal ripples and fine indigo water reflections under the boat. Two tiny distant black swallows. Distinct clear modern composition. The silhouette of the entire artwork is nearly round like an antique round silk fan, natural fine edges softly dissolving to transparency. No handle or border. Premium, elegant, restrained Song-style shanshui illustration for a modern Chinese brand. Strong deep petrol-green details, jade, moss, translucent watercolor washes, with one vivid warm copper sail. White sky is transparent. Strength and clarity appropriate to a tiny icon. Fill 90 percent of the frame. No background outside the medallion. NO typography, writing, seal marks, frames, mockup, devices or other boats.
```

### 按需授权

[lookout.webp](assets/lookout.webp)

```text
Create one tiny, standalone Chinese landscape painting vignette on a genuinely transparent background. Website editorial spot illustration, square 1:1 for 90x90px. Use the reference painting only for its colors and watercolor technique. The centerpiece is a beautiful traditional Chinese lookout pavilion with sweeping upward-curled dark green tiled eaves and subtle cinnabar red columns on the summit of a blue-green rocky crag emerging from rolling mist, with a beautiful windswept ink pine to one side and a small warm pale golden moon peeking out behind distant mountain ranges. Simple and clear silhouette. The entire little artwork forms a nearly round shape like a round silk fan with feathered edges softly dissolving to transparency. No handle or border. Premium restrained Song-style shanshui illustration for a modern Chinese brand. Strong deep petrol-green details, jade, moss, watercolor washes and a tiny warm accent. White sky is transparent. Strength and clarity appropriate to a tiny icon. Fill 90 percent of the frame. No background outside the medallion. NO typography, writing, seal marks, frame, mockup, devices or people.
```
