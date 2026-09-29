package cn.aiedge.dict.service.impl;

import cn.aiedge.base.config.GlobalExceptionHandler;
import cn.aiedge.base.vo.Result;
import cn.aiedge.cache.service.CacheService;
import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.dict.dto.DictItemDTO;
import cn.aiedge.dict.dto.DictTypeDTO;
import cn.aiedge.dict.mapper.DictItemMapper;
import cn.aiedge.dict.mapper.DictTypeMapper;
import cn.aiedge.dict.model.DictItem;
import cn.aiedge.dict.model.DictType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 字典模块业务错误的「异常类型 → HTTP 响应」契约测试（Mockito，不起 Spring、不连库）。
 *
 * <p><b>为什么必须有它</b>：字典模块原先一律抛裸 {@code RuntimeException}，而全局异常处理
 * （{@link GlobalExceptionHandler}）只对 {@code BusinessException} 透出真实 message，
 * 裸 RuntimeException 落到兜底分支 ⇒ 前端只会看到 500「系统异常，请稍后重试」，
 * 「编码重复 / 内置字典不可删 / 还有字典项不可删」等可自处置原因全部丢失。
 * 这里同时盯住两件事：抛出的必须是 {@link BusinessException}（带上正确错误码），
 * 且经全局异常处理器后 HTTP 状态与 message 都能原样到达调用方。</p>
 *
 * @author AI-Ready Team
 * @since 0.3.32
 */
class DictBusinessExceptionContractTest {

    private DictTypeMapper dictTypeMapper;
    private DictItemMapper dictItemMapper;
    private CacheService cacheService;
    private DictTypeServiceImpl dictTypeService;
    private DictItemServiceImpl dictItemService;
    private GlobalExceptionHandler handler;

    @BeforeEach
    void setUp() {
        dictTypeMapper = Mockito.mock(DictTypeMapper.class);
        dictItemMapper = Mockito.mock(DictItemMapper.class);
        cacheService = Mockito.mock(CacheService.class);
        dictItemService = new DictItemServiceImpl(dictItemMapper, dictTypeMapper, cacheService);
        dictTypeService = new DictTypeServiceImpl(dictTypeMapper, dictItemService, cacheService);

        // 直接用生产用的全局异常处理器做断言：证明异常能真的走到「带真实 message 的 4xx」
        handler = new GlobalExceptionHandler();
        ReflectionTestUtils.setField(handler, "request", new MockHttpServletRequest());
    }

    // ── 字典类型 ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("删除有字典项的类型：400 + 「请先删除字典项」，不再是 500 系统异常")
    void deleteTypeWithItemsIsBadRequest() {
        givenType(1L, "SYS_TEST", "N");
        when(dictItemService.countByDictType(1L)).thenReturn(2);

        expectHttp(HttpStatus.BAD_REQUEST,
            "该字典类型下还有字典项，请先删除字典项",
            () -> dictTypeService.delete(1L));
    }

    @Test
    @DisplayName("删除有子类型的类型：400 + 「请先删除子字典类型」")
    void deleteTypeWithChildrenIsBadRequest() {
        givenType(1L, "SYS_TEST", "N");
        when(dictTypeMapper.selectCount(any())).thenReturn(1L);

        expectHttp(HttpStatus.BAD_REQUEST,
            "该字典类型下还有子字典类型，请先删除子字典类型",
            () -> dictTypeService.delete(1L));
    }

    @Test
    @DisplayName("删除内置字典：400 + 业务白话，不再是 500")
    void deleteBuiltInTypeIsBadRequest() {
        givenType(1L, "SYS_BUILTIN", "Y");

        expectHttp(HttpStatus.BAD_REQUEST, "内置字典类型不能删除",
            () -> dictTypeService.delete(1L));
    }

    @Test
    @DisplayName("删除不存在的类型：404 + 「字典类型不存在」")
    void deleteMissingTypeIsNotFound() {
        when(dictTypeMapper.selectById(404L)).thenReturn(null);

        expectHttp(HttpStatus.NOT_FOUND, "字典类型不存在",
            () -> dictTypeService.delete(404L));
    }

    @Test
    @DisplayName("新增重复编码的类型：400 + 「编码已存在」")
    void createDuplicateCodeIsBadRequest() {
        when(dictTypeMapper.selectByDictCode(anyString(), any())).thenReturn(new DictType());
        DictTypeDTO dto = new DictTypeDTO();
        dto.setDictCode("SYS_DUP");

        expectHttp(HttpStatus.BAD_REQUEST, "字典类型编码已存在: SYS_DUP",
            () -> dictTypeService.create(dto));
    }

    @Test
    @DisplayName("改成已存在的编码：400 + 「编码已存在」")
    void updateDuplicateCodeIsBadRequest() {
        givenType(1L, "SYS_A", "N");
        when(dictTypeMapper.selectByDictCode(anyString(), any())).thenReturn(new DictType());
        DictTypeDTO dto = new DictTypeDTO();
        dto.setId(1L);
        dto.setDictCode("SYS_B");

        expectHttp(HttpStatus.BAD_REQUEST, "字典类型编码已存在: SYS_B",
            () -> dictTypeService.update(dto));
    }

    @Test
    @DisplayName("改状态时类型不存在：404；状态为空：400「状态不能为空」")
    void updateTypeStatusErrors() {
        when(dictTypeMapper.selectById(404L)).thenReturn(null);
        expectHttp(HttpStatus.NOT_FOUND, "字典类型不存在",
            () -> dictTypeService.updateStatus(404L, "ENABLED"));

        givenType(1L, "SYS_A", "N");
        expectHttp(HttpStatus.BAD_REQUEST, "状态不能为空",
            () -> dictTypeService.updateStatus(1L, null));
    }

    // ── 字典项 ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("新增字典项时类型不存在：404 + 「字典类型不存在」")
    void createItemWithMissingTypeIsNotFound() {
        when(dictTypeMapper.selectById(anyLong())).thenReturn(null);
        DictItemDTO dto = new DictItemDTO();
        dto.setDictTypeId(404L);
        dto.setItemValue("V1");

        expectHttp(HttpStatus.NOT_FOUND, "字典类型不存在",
            () -> dictItemService.create(dto));
    }

    @Test
    @DisplayName("新增重复项值的字典项：400 + 「字典项值已存在」")
    void createDuplicateItemValueIsBadRequest() {
        givenType(1L, "SYS_TEST", "N");
        when(dictItemMapper.selectByDictCodeAndValue(anyString(), anyString(), anyLong()))
            .thenReturn(new DictItem());
        DictItemDTO dto = new DictItemDTO();
        dto.setDictTypeId(1L);
        dto.setItemValue("DUP");

        expectHttp(HttpStatus.BAD_REQUEST, "字典项值已存在: DUP",
            () -> dictItemService.create(dto));
    }

    @Test
    @DisplayName("删除有子项的字典项：400 + 「请先删除子字典项」；删除不存在的项：404")
    void deleteItemErrors() {
        DictItem exist = new DictItem();
        exist.setId(1L);
        exist.setDictTypeId(1L);
        when(dictItemMapper.selectById(1L)).thenReturn(exist);
        when(dictItemMapper.selectCount(any())).thenReturn(1L);

        expectHttp(HttpStatus.BAD_REQUEST, "该字典项下还有子字典项，请先删除子字典项",
            () -> dictItemService.delete(1L));

        when(dictItemMapper.selectById(404L)).thenReturn(null);
        expectHttp(HttpStatus.NOT_FOUND, "字典项不存在",
            () -> dictItemService.delete(404L));
    }

    @Test
    @DisplayName("改字典项状态：不存在 404；状态为空 400")
    void updateItemStatusErrors() {
        when(dictItemMapper.selectById(404L)).thenReturn(null);
        expectHttp(HttpStatus.NOT_FOUND, "字典项不存在",
            () -> dictItemService.updateStatus(404L, "ENABLED"));

        DictItem exist = new DictItem();
        exist.setId(1L);
        exist.setDictTypeId(1L);
        when(dictItemMapper.selectById(1L)).thenReturn(exist);
        expectHttp(HttpStatus.BAD_REQUEST, "状态不能为空",
            () -> dictItemService.updateStatus(1L, ""));
    }

    // ── 工具方法 ────────────────────────────────────────────────────────────

    private void givenType(Long id, String code, String builtIn) {
        DictType type = new DictType();
        type.setId(id);
        type.setDictCode(code);
        type.setIsBuiltIn(builtIn);
        when(dictTypeMapper.selectById(id)).thenReturn(type);
    }

    /** 断言：业务方法抛 BusinessException，且经全局异常处理器得到期望的 HTTP 状态与 message。 */
    private void expectHttp(HttpStatus expectedStatus, String expectedMessage, Runnable action) {
        assertThatThrownBy(action::run)
            .isInstanceOf(BusinessException.class)
            .hasMessage(expectedMessage);

        BusinessException thrown = catchBusiness(action);
        ResponseEntity<Result<Void>> response = handler.handleBusinessException(thrown);

        assertThat(response.getStatusCode()).isEqualTo(expectedStatus);
        assertThat(response.getBody()).isInstanceOf(Result.Failure.class);
        Result.Failure<Void> failure = (Result.Failure<Void>) response.getBody();
        assertThat(failure.code()).isEqualTo(expectedStatus.value());
        assertThat(failure.message()).isEqualTo(expectedMessage);
    }

    private BusinessException catchBusiness(Runnable action) {
        try {
            action.run();
        } catch (BusinessException e) {
            return e;
        }
        throw new AssertionError("未抛出 BusinessException");
    }
}
