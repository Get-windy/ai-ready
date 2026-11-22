package cn.aiedge.erp.printing.engine;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import lombok.extern.slf4j.Slf4j;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.EnumMap;
import java.util.Map;

/**
 * 条码/二维码渲染：把字段值编码成 PNG，返回 base64 data URI 供打印 HTML 内嵌。
 *
 * 打印页由服务端产出 HTML，若只输出「[条码]」占位文字，扫码枪无法识别；
 * 这里直接生成码图，浏览器打印（iframe + window.print）与 Electron 静默打印都能直接用，
 * 不需要客户端具备编码能力。
 */
@Slf4j
public final class BarcodeImageRenderer {

    private BarcodeImageRenderer() {
    }

    /**
     * 生成码图的 data URI；值为空或不符合该码制校验规则时返回 null，
     * 由调用方降级为占位符，避免一张单据因一个字段打不出来而整页报错。
     */
    public static String toDataUri(String value, String formatName, int widthPx, int heightPx) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        String text = value.trim();
        BarcodeFormat format = resolveFormat(formatName);
        // 严格码制先做位数/校验位校验。ZXing 对部分非法输入会「修正」后生成一个合法但错误的码，
        // 扫码枪能扫、但和单据上的数字对不上 —— 生产环境宁可退化成占位文字。
        if (!isValidStrictCode(text, format)) {
            log.warn("条码内容不符合码制校验，已退化为占位文字：format={}, value={}", format, text);
            return null;
        }
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            // 留白 1 个模块：太大会让码在窄字段里被压扁，太小扫码枪识别率下降
            hints.put(EncodeHintType.MARGIN, 1);
            BitMatrix matrix = new MultiFormatWriter()
                    .encode(text, format, widthPx, heightPx, hints);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(toPng(matrix));
        } catch (Exception e) {
            log.warn("条码/二维码编码失败：format={}, value={}", formatName, value, e);
            return null;
        }
    }

    /** EAN13/EAN8/UPCA：只接受「数据位」或「数据位 + 正确校验位」的纯数字。 */
    private static boolean isValidStrictCode(String value, BarcodeFormat format) {
        if (format == BarcodeFormat.EAN_13) {
            return isValidEan(value, 13);
        }
        if (format == BarcodeFormat.EAN_8) {
            return isValidEan(value, 8);
        }
        if (format == BarcodeFormat.UPC_A) {
            return isValidEan(value, 12);
        }
        return true;
    }

    private static boolean isValidEan(String value, int fullLength) {
        if (!value.matches("\\d+")) {
            return false;
        }
        if (value.length() != fullLength && value.length() != fullLength - 1) {
            return false;
        }
        if (value.length() == fullLength - 1) {
            return true; // 只给数据位，交给 ZXing 补校验位
        }
        int dataLength = fullLength - 1;
        int sum = 0;
        for (int i = dataLength - 1; i >= 0; i--) {
            int digit = value.charAt(i) - '0';
            int weight = ((dataLength - 1 - i) % 2 == 0) ? 3 : 1;
            sum += digit * weight;
        }
        int expected = (10 - sum % 10) % 10;
        return expected == (value.charAt(fullLength - 1) - '0');
    }

    /** 模板里的码制名称统一成 zxing 枚举；命名习惯差异（CODE128 / CODE_128 / code-128）都兼容。 */
    private static BarcodeFormat resolveFormat(String formatName) {
        String key = formatName == null ? "" : formatName.trim().toUpperCase().replace("-", "_");
        switch (key) {
            case "CODE39":
            case "CODE_39":
                return BarcodeFormat.CODE_39;
            case "CODE93":
            case "CODE_93":
                return BarcodeFormat.CODE_93;
            case "EAN13":
            case "EAN_13":
                return BarcodeFormat.EAN_13;
            case "EAN8":
            case "EAN_8":
                return BarcodeFormat.EAN_8;
            case "ITF":
            case "ITF14":
            case "ITF_14":
                return BarcodeFormat.ITF;
            case "UPCA":
            case "UPC_A":
                return BarcodeFormat.UPC_A;
            case "QRCODE":
            case "QR_CODE":
            case "QR":
                return BarcodeFormat.QR_CODE;
            case "PDF417":
                return BarcodeFormat.PDF_417;
            case "DATA_MATRIX":
                return BarcodeFormat.DATA_MATRIX;
            case "CODE128":
            case "CODE_128":
            default:
                return BarcodeFormat.CODE_128;
        }
    }

    private static byte[] toPng(BitMatrix matrix) throws Exception {
        int width = matrix.getWidth();
        int height = matrix.getHeight();
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < width; x++) {
            for (int y = 0; y < height; y++) {
                image.setRGB(x, y, matrix.get(x, y) ? 0x000000 : 0xFFFFFF);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
