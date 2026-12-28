package cn.qianlimu.account;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

final class AvatarImage {
    private AvatarImage() {}

    private static Problem invalid() {
        return new Problem(400, "invalid_avatar", "请选择内置头像或 96 × 96 的 JPEG 图片");
    }

    static String normalize(String value) {
        if (value == null || value.isEmpty() || value.matches("avatar-[1-6]")) return value;
        if (value.length() > 16_000) throw invalid();
        try {
            byte[] bytes = Base64.getDecoder().decode(value);
            if (bytes.length < 4 || bytes[0] != (byte) 0xff || bytes[1] != (byte) 0xd8
                    || bytes[bytes.length - 2] != (byte) 0xff || bytes[bytes.length - 1] != (byte) 0xd9)
                throw invalid();
            var reader = ImageIO.getImageReadersByFormatName("JPEG").next();
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                reader.setInput(input, true, true);
                // 解码前核对尺寸。只保留像素，丢弃原文件中可能含定位信息的元数据和附加内容。
                if (reader.getWidth(0) != 96 || reader.getHeight(0) != 96) throw invalid();
                var image = reader.read(0);
                var rgb = new BufferedImage(96, 96, BufferedImage.TYPE_INT_RGB);
                rgb.setRGB(0, 0, 96, 96, image.getRGB(0, 0, 96, 96, null, 0, 96), 0, 96);
                // 旧桌面端最多接收 8 KiB 资料，须给名称和其他字段留出空间。
                for (float quality : new float[]{0.88f, 0.72f, 0.5f, 0.32f}) {
                    byte[] jpeg = encode(rgb, quality);
                    if (jpeg.length <= 5400) return Base64.getEncoder().encodeToString(jpeg);
                }
                throw invalid();
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException e) {
            throw invalid();
        }
    }

    private static byte[] encode(BufferedImage image, float quality) throws IOException {
        var buffer = new ByteArrayOutputStream();
        var writer = ImageIO.getImageWritersByFormatName("JPEG").next();
        try (var out = new MemoryCacheImageOutputStream(buffer)) {
            writer.setOutput(out);
            var options = writer.getDefaultWriteParam();
            options.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            options.setCompressionQuality(quality);
            writer.write(null, new IIOImage(image, null, null), options);
        } finally {
            writer.dispose();
        }
        return buffer.toByteArray();
    }
}
