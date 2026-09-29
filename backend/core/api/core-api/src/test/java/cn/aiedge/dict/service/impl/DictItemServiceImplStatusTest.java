package cn.aiedge.dict.service.impl;

import cn.aiedge.cache.service.CacheService;
import cn.aiedge.dict.dto.DictItemDTO;
import cn.aiedge.dict.mapper.DictItemMapper;
import cn.aiedge.dict.mapper.DictTypeMapper;
import cn.aiedge.dict.model.DictItem;
import cn.aiedge.dict.model.DictType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 字典项写入路径的 status 大小写测试（Mockito，不启动 Spring、不连库）。
 *
 * <p><b>为什么必须有它</b>：缺陷的成因是「写入用小写、读取按大写」，落库之后
 * 接口依然返回成功，只是再也读不出来 —— 没有异常、没有日志。这里直接盯住
 * <b>落库瞬间的 status 值</b>：无论调用方不传、传 {@code "enabled"} 还是传 {@code "ENABLED"}，
 * 递给 mapper.insert / updateById 的实体都必须是文档口径的大写。</p>
 *
 * @author AI-Ready Team
 * @since 0.3.31
 */
class DictItemServiceImplStatusTest {

    private static final Long TYPE_ID = 90001L;

    private DictItemMapper dictItemMapper;
    private DictTypeMapper dictTypeMapper;
    private CacheService cacheService;
    private DictItemServiceImpl service;

    @BeforeEach
    void setUp() {
        dictItemMapper = Mockito.mock(DictItemMapper.class);
        dictTypeMapper = Mockito.mock(DictTypeMapper.class);
        cacheService = Mockito.mock(CacheService.class);
        service = new DictItemServiceImpl(dictItemMapper, dictTypeMapper, cacheService);

        DictType dictType = new DictType();
        dictType.setId(TYPE_ID);
        dictType.setDictCode("E2E_STATUS_CASE");
        when(dictTypeMapper.selectById(TYPE_ID)).thenReturn(dictType);
        when(dictTypeMapper.selectByDictCode(anyString(), anyLong())).thenReturn(dictType);
        when(dictItemMapper.selectByDictCodeAndValue(anyString(), anyString(), anyLong())).thenReturn(null);
    }

    @Test
    @DisplayName("新增字典项：未传 status 时落库为 ENABLED（大写）")
    void createDefaultsToUpperCaseEnabled() {
        service.create(newItem(null));

        assertThat(insertedStatuses()).containsExactly("ENABLED");
    }

    @Test
    @DisplayName("新增字典项：调用方传小写 enabled / disabled 时落库统一为大写")
    void createNormalizesLowerCaseStatus() {
        service.create(newItem("enabled"));
        service.create(newItem("disabled"));

        assertThat(insertedStatuses()).containsExactly("ENABLED", "DISABLED");
    }

    @Test
    @DisplayName("修改字典项状态：传小写 enabled 时落库为大写 ENABLED")
    void updateStatusNormalizesLowerCase() {
        givenExistingItem("DISABLED");

        service.updateStatus(1L, "enabled");

        assertThat(updatedStatus()).isEqualTo("ENABLED");
    }

    @Test
    @DisplayName("编辑字典项：DTO 带小写 status 时落库统一为大写")
    void updateNormalizesLowerCaseStatus() {
        givenExistingItem("DISABLED");

        DictItemDTO dto = newItem("enabled");
        dto.setId(1L);
        service.update(dto);

        assertThat(updatedStatus()).isEqualTo("ENABLED");
    }

    private void givenExistingItem(String status) {
        DictItem exist = new DictItem();
        exist.setId(1L);
        exist.setDictTypeId(TYPE_ID);
        exist.setItemValue("K1");
        exist.setStatus(status);
        when(dictItemMapper.selectById(1L)).thenReturn(exist);
    }

    private DictItemDTO newItem(String status) {
        DictItemDTO dto = new DictItemDTO();
        dto.setDictTypeId(TYPE_ID);
        dto.setItemValue("K1");
        dto.setItemText("测试项");
        dto.setSortOrder(1);
        dto.setStatus(status);
        return dto;
    }

    /** 捕获所有 insert 实体的 status（含顺序）。 */
    private java.util.List<String> insertedStatuses() {
        ArgumentCaptor<DictItem> captor = ArgumentCaptor.forClass(DictItem.class);
        Mockito.verify(dictItemMapper, Mockito.atLeastOnce()).insert(captor.capture());
        return captor.getAllValues().stream().map(DictItem::getStatus).collect(java.util.stream.Collectors.toList());
    }

    /** 捕获最后一次 updateById 实体的 status。 */
    private String updatedStatus() {
        ArgumentCaptor<DictItem> captor = ArgumentCaptor.forClass(DictItem.class);
        Mockito.verify(dictItemMapper, Mockito.atLeastOnce()).updateById(captor.capture());
        return captor.getValue().getStatus();
    }
}
