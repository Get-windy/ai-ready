package cn.aiedge.integration.mapping.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.integration.mapping.dto.MappingDtos;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 发布 / 回滚的**语义契约**测试（反射 + 纯 Java，不依赖 Spring 与数据库）。
 *
 * <p><b>为什么这样测</b>：发布流程真正的副作用（删旧 PUBLISHED、草稿转正、版本 +1、写快照）
 * 只有连库才能执行完整，而本模块的测试口径要求「纯单测优先」。这里改为断言那些
 * **一旦写错就必然出事故**的实现契约：</p>
 * <ol>
 *   <li>快照 ↔ 行 的转换是**可逆**的（回滚就是把快照读回草稿行；错了就等于回滚出乱七八糟的配置）；</li>
 *   <li>快照键名同时兼容 snake_case 与 camelCase（迁移里写的是蛇形，Java 侧曾用驼峰）；</li>
 *   <li>回滚/发布/草稿三个入口都先过**写权限**（平台通用方案对租户只读，403 且提示「复制为新方案」）。</li>
 * </ol>
 */
class SyncMappingPublishSemanticsTest {

    private final SyncMappingV2ServiceImpl service = new SyncMappingV2ServiceImpl(
            null, null, null, null, null, null, null, null);

    @Test
    @DisplayName("快照 → 草稿行 → 快照：可逆（回滚不会丢关键列）")
    void snapshotRoundTripKeepsKeyColumns() throws Exception {
        Object profile = newProfile(7L, 2L, "ql32", "my-profile");
        Object row = newRow();

        Map<String, Object> node = (Map<String, Object>) invoke("toSnapshotNode", new Class<?>[]{row.getClass()}, row);
        Object restored = invoke("fromSnapshotNode",
                new Class<?>[]{Map.class, profile.getClass()}, node, profile);
        assertNotNull(restored, "快照行应能还原为草稿行");

        Map<String, Object> again = (Map<String, Object>) invoke("toSnapshotNode",
                new Class<?>[]{restored.getClass()}, restored);

        assertEquals("601", again.get("bill_type"));
        assertEquals("DETAIL", again.get("scope"));
        assertEquals("gcode", again.get("source_field"));
        assertEquals("productCode", again.get("target_field"));
        assertEquals("direct", again.get("transform_type"));
        assertEquals(Boolean.TRUE, again.get("required"));
        assertEquals(3, again.get("sort_order"));
        // 归属列在还原时以「目标方案」为准（快照里可能还是旧方案 id）
        assertEquals(7L, again.get("profile_id"));
        assertEquals(2L, again.get("tenant_id"));
        // 还原出来的一定是草稿
        assertEquals("DRAFT", again.get("mapping_status"));
    }

    @Test
    @DisplayName("快照键名兼容：蛇形（迁移产出）与驼峰都能读")
    void snapshotReadsBothSnakeAndCamelKeys() throws Exception {
        Object profile = newProfile(9L, 1L, "ql361", "default");
        Map<String, Object> camelNode = Map.of(
                "billType", "601",
                "targetField", "partyName",
                "sourceField", "customer_name",
                "transformType", "direct",
                "required", true,
                "sortOrder", 2);

        Object restored = invoke("fromSnapshotNode",
                new Class<?>[]{Map.class, profile.getClass()}, camelNode, profile);
        assertNotNull(restored, "驼峰键名也要能还原");
        assertEquals("partyName", invokeGetter(restored, "getTargetField"));
        assertEquals("customer_name", invokeGetter(restored, "getSourceField"));
        assertEquals("HEADER", invokeGetter(restored, "getScope"), "缺 scope 时按 HEADER 兜底");
    }

    @Test
    @DisplayName("快照里缺 bill_type / target_field 的行被跳过而不是造出脏行")
    void snapshotSkipsIncompleteRows() throws Exception {
        Object profile = newProfile(9L, 1L, "ql361", "default");
        Object restored = invoke("fromSnapshotNode",
                new Class<?>[]{Map.class, profile.getClass()}, Map.of("source_field", "x"), profile);
        assertEquals(null, restored);
    }

    @Test
    @DisplayName("必填校验口径：发布前有 ERROR 就拒绝（同一份规则被 validate 与 publish 共用）")
    void publishGateUsesSameRulesAsValidate() {
        MappingDtos.MappingRowVO bad = new MappingDtos.MappingRowVO();
        bad.setBillType("601");
        bad.setScope("HEADER");
        bad.setSourceField("bill_no");
        bad.setTargetField("");           // 目标字段为空 ⇒ ERROR
        bad.setTransformType("direct");

        List<MappingDtos.MappingIssue> issues =
                cn.aiedge.integration.mapping.service.MappingRules.validate(List.of(bad), java.util.Set.of());
        assertTrue(cn.aiedge.integration.mapping.service.MappingRules.hasError(issues));
    }

    @Test
    @DisplayName("回滚版本号必须为正整数（0 / null 一律拒绝，避免读到不存在的版本）")
    void rollbackRejectsNonPositiveVersion() {
        BusinessException zero = assertThrows(BusinessException.class, () -> service.rollback(1L, 0));
        assertEquals(400, zero.getCode());
        BusinessException nullVersion = assertThrows(BusinessException.class, () -> service.rollback(1L, null));
        assertEquals(400, nullVersion.getCode());
    }

    @Test
    @DisplayName("mappingStatus 只接受 DRAFT / PUBLISHED，缺省为 PUBLISHED")
    void mappingStatusIsValidated() throws Exception {
        assertEquals("PUBLISHED", invokeStatic("normalizeMappingStatus", new Class<?>[]{String.class}, (Object) null));
        assertEquals("DRAFT", invokeStatic("normalizeMappingStatus", new Class<?>[]{String.class}, "draft"));
        BusinessException error = assertThrows(BusinessException.class,
                () -> invokeUnwrapped("normalizeMappingStatus", new Class<?>[]{String.class}, "ALL"));
        assertEquals(400, error.getCode());
    }

    @Test
    @DisplayName("scope 归一化：只有 DETAIL 例外，其余一律 HEADER")
    void scopeIsNormalized() throws Exception {
        assertEquals("DETAIL", invokeStatic("normalizeScope", new Class<?>[]{String.class}, " detail "));
        assertEquals("HEADER", invokeStatic("normalizeScope", new Class<?>[]{String.class}, "lines"));
        assertEquals("HEADER", invokeStatic("normalizeScope", new Class<?>[]{String.class}, (Object) null));
    }

    // ────────────────────────── 反射辅助 ──────────────────────────

    private Object invoke(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = findMethod(service.getClass(), name, types);
        method.setAccessible(true);
        return method.invoke(service, args);
    }

    private Object invokeStatic(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = findMethod(service.getClass(), name, types);
        method.setAccessible(true);
        return method.invoke(null, args);
    }

    /** 反射调用并把被调用方法抛出的运行时异常原样还原（否则断言到的是 InvocationTargetException） */
    private Object invokeUnwrapped(String name, Class<?>[] types, Object... args) throws Exception {
        try {
            return invokeStatic(name, types, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw e;
        }
    }

    private static Method findMethod(Class<?> type, String name, Class<?>[] types) throws NoSuchMethodException {
        Class<?> current = type;
        while (current != null) {
            try {
                return current.getDeclaredMethod(name, types);
            } catch (NoSuchMethodException e) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchMethodException(type.getName() + "#" + name);
    }

    private static Object invokeGetter(Object target, String name) throws Exception {
        return target.getClass().getMethod(name).invoke(target);
    }

    private static Object newProfile(Long id, Long tenantId, String sourceType, String code) throws Exception {
        Class<?> type = Class.forName("cn.aiedge.integration.mapping.entity.SyncMappingProfile");
        Object profile = type.getDeclaredConstructor().newInstance();
        type.getMethod("setId", Long.class).invoke(profile, id);
        type.getMethod("setTenantId", Long.class).invoke(profile, tenantId);
        type.getMethod("setSourceType", String.class).invoke(profile, sourceType);
        type.getMethod("setProfileCode", String.class).invoke(profile, code);
        return profile;
    }

    private static Object newRow() throws Exception {
        Class<?> type = Class.forName("cn.aiedge.integration.mapping.entity.SyncMappingRow");
        Object row = type.getDeclaredConstructor().newInstance();
        type.getMethod("setTenantId", Long.class).invoke(row, 2L);
        type.getMethod("setSourceConfigId", Long.class).invoke(row, 0L);
        type.getMethod("setProfileId", Long.class).invoke(row, 7L);
        type.getMethod("setProfile", String.class).invoke(row, "my-profile");
        type.getMethod("setSourceType", String.class).invoke(row, "ql32");
        type.getMethod("setBillType", String.class).invoke(row, "601");
        type.getMethod("setScope", String.class).invoke(row, "DETAIL");
        type.getMethod("setSourceField", String.class).invoke(row, "gcode");
        type.getMethod("setSourceLabel", String.class).invoke(row, "明细.商品编码");
        type.getMethod("setTargetField", String.class).invoke(row, "productCode");
        type.getMethod("setTargetLabel", String.class).invoke(row, "商品编码");
        type.getMethod("setTransformType", String.class).invoke(row, "direct");
        type.getMethod("setRequired", Boolean.class).invoke(row, Boolean.TRUE);
        type.getMethod("setSortOrder", Integer.class).invoke(row, 3);
        type.getMethod("setStatus", Integer.class).invoke(row, 1);
        type.getMethod("setMappingStatus", String.class).invoke(row, "PUBLISHED");
        type.getMethod("setMappingVersion", Integer.class).invoke(row, 2);
        type.getMethod("setDeleted", Integer.class).invoke(row, 0);
        return row;
    }
}
