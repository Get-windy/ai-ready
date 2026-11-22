package cn.aiedge.erp.printing.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@DisplayName("条码渲染校验")
class BarcodeImageRendererTest {

    @Test
    @DisplayName("EAN13 校验位正确才生成码图")
    void testEan13CheckDigit() {
        assertNotNull(BarcodeImageRenderer.toDataUri("6901234567892", "EAN13", 300, 100));
        assertNull(BarcodeImageRenderer.toDataUri("6901234567890", "EAN13", 300, 100),
                "校验位错误必须拒绝，不能生成合法但错误的码");
        assertNull(BarcodeImageRenderer.toDataUri("69012345678", "EAN13", 300, 100),
                "位数不足必须拒绝");
    }

    @Test
    @DisplayName("CODE128 不套用 EAN 校验")
    void testCode128() {
        assertNotNull(BarcodeImageRenderer.toDataUri("SO-2026-0001", "CODE128", 300, 100));
    }
}
