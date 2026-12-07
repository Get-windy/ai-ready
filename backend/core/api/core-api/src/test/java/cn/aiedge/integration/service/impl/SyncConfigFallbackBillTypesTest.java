package cn.aiedge.integration.service.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Java 兜底单据类型清单与引擎 SOURCE_REGISTRY 的一致性测试。
 *
 * <p>背景（2026-12-07 用户实报）：外链同步配置里勾选了引擎已支持的
 * {@code 508 采购费用分摊 / 715 借出 / 733 组装}，但保存前校验用的是 Java 的
 * {@code FALLBACK_SOURCES}，这份清单漏了这三个编码，于是保存时始终报
 * 「未知的单据类型编码」，前端只显示笼统的「配置校验未通过」，
 * 看起来像是密码改不了，实际与密码无关。</p>
 *
 * <p>真源是同步引擎的 {@code adapters/sources/__init__.py}。这里锁住本次补齐的
 * 三个编码，同时确认已停用的 905 不会被重新放进可选项。</p>
 */
class SyncConfigFallbackBillTypesTest {

    @Test
    @DisplayName("ql361 兜底清单必须包含引擎已支持的 508 / 715 / 733")
    @SuppressWarnings("unchecked")
    void ql361FallbackIncludesEngineSupportedCodes() throws Exception {
        Method method = SyncConfigServiceImpl.class
                .getDeclaredMethod("knownBillTypeCodes", String.class);
        method.setAccessible(true);
        Set<String> codes = (Set<String>) method.invoke(null, "ql361");

        assertTrue(codes.contains("508"), "508 采购费用分摊单：引擎已支持，兜底清单不能漏");
        assertTrue(codes.contains("715"), "715 借出单：引擎已支持，兜底清单不能漏");
        assertTrue(codes.contains("733"), "733 组装单：引擎已支持，兜底清单不能漏");
        assertFalse(codes.contains("905"), "905 已在 2026-10-18 停用，不应重新出现在可选项");
    }
}
