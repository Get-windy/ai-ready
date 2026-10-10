package cn.aiedge.org.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.org.dto.SysAccountingBookVO;
import cn.aiedge.org.entity.SysAccountingBook;
import cn.aiedge.org.entity.SysOrg;
import cn.aiedge.org.mapper.SysAccountingBookMapper;
import cn.aiedge.org.service.SysOrgService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * {@link SysAccountingBookServiceImpl} 纯 Mockito 单测（B7-3）。
 *
 * <p>用内存 {@code Map} 当"数据库"，让 insert / updateById / selectById / count* 走真实读写路径；
 * 断言的是服务端行为，而不是"我告诉 mock 返回什么它就返回什么"。</p>
 *
 * <p>钉死三条红线：</p>
 * <ol>
 *   <li>当前阶段一个租户**只允许启用 1 个账套**；</li>
 *   <li>账套必须绑在「公司(法人)」节点上（非 COMPANY ⇒ 明确报错）；</li>
 *   <li>一个法人至多一本账。</li>
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
class SysAccountingBookServiceImplTest {

    private static final long LEGAL_A = 101L;
    private static final long LEGAL_B = 201L;
    private static final long BRANCH = 102L;

    @Mock
    private SysAccountingBookMapper bookMapper;
    @Mock
    private SysOrgService sysOrgService;

    private SysAccountingBookServiceImpl service;

    /** 内存表：sys_accounting_book。 */
    private final Map<Long, SysAccountingBook> store = new LinkedHashMap<>();
    private long seq = 0L;

    @BeforeEach
    void setUp() {
        service = new SysAccountingBookServiceImpl(sysOrgService);
        ReflectionTestUtils.setField(service, "baseMapper", bookMapper);

        lenient().when(bookMapper.insert(any(SysAccountingBook.class))).thenAnswer(inv -> {
            SysAccountingBook b = inv.getArgument(0);
            if (b.getId() == null) {
                b.setId(++seq);
            }
            store.put(b.getId(), b);
            return 1;
        });
        lenient().when(bookMapper.updateById(any(SysAccountingBook.class))).thenAnswer(inv -> {
            SysAccountingBook b = inv.getArgument(0);
            store.put(b.getId(), b);
            return 1;
        });
        lenient().when(bookMapper.selectById(anyLong())).thenAnswer(inv -> {
            Object id = inv.getArgument(0);
            return id == null ? null : store.get(((Number) id).longValue());
        });
        lenient().when(bookMapper.deleteById(anyLong())).thenAnswer(inv -> {
            store.remove(((Number) inv.getArgument(0)).longValue());
            return 1;
        });
        lenient().when(bookMapper.countByCodeExcluding(anyString(), any())).thenAnswer(inv -> {
            String code = inv.getArgument(0);
            Long exclude = inv.getArgument(1);
            return store.values().stream()
                    .filter(b -> Objects.equals(b.getCode(), code))
                    .filter(b -> exclude == null || !exclude.equals(b.getId()))
                    .count();
        });
        lenient().when(bookMapper.countEnabledExcluding(any())).thenAnswer(inv -> {
            Long exclude = inv.getArgument(0);
            return store.values().stream()
                    .filter(b -> Integer.valueOf(1).equals(b.getStatus()))
                    .filter(b -> exclude == null || !exclude.equals(b.getId()))
                    .count();
        });
        lenient().when(bookMapper.countByOrgExcluding(anyLong(), any())).thenAnswer(inv -> {
            Long orgId = ((Number) inv.getArgument(0)).longValue();
            Long exclude = inv.getArgument(1);
            return store.values().stream()
                    .filter(b -> orgId.equals(b.getOrgId()))
                    .filter(b -> exclude == null || !exclude.equals(b.getId()))
                    .count();
        });

        // 法人组织（COMPANY + is_legal_entity=1）与非法人组织（分公司）
        lenient().when(sysOrgService.getById(anyLong())).thenAnswer(inv -> {
            Long id = ((Number) inv.getArgument(0)).longValue();
            if (id == LEGAL_A || id == LEGAL_B) {
                return org(id, "COMPANY", 1, "法人" + id);
            }
            if (id == BRANCH) {
                return org(id, "BRANCH", 0, "分公司");
            }
            return null;
        });
    }

    private static SysOrg org(Long id, String type, int isLegal, String name) {
        SysOrg o = new SysOrg();
        o.setId(id);
        o.setOrgType(type);
        o.setIsLegalEntity(isLegal);
        o.setName(name);
        return o;
    }

    private static SysAccountingBookVO request(Long orgId, Integer status) {
        SysAccountingBookVO vo = new SysAccountingBookVO();
        vo.setOrgId(orgId);
        vo.setCode("BOOK-" + orgId);
        vo.setName("账套-" + orgId);
        vo.setStatus(status);
        return vo;
    }

    private SysAccountingBook seed(long id, long orgId, int status, String code) {
        SysAccountingBook b = new SysAccountingBook();
        b.setId(id);
        b.setOrgId(orgId);
        b.setStatus(status);
        b.setCode(code);
        b.setName("已存在-" + code);
        store.put(id, b);
        seq = Math.max(seq, id);
        return b;
    }

    // ══════════════════ ② 账套必须绑法人组织 ══════════════════

    @Test
    @DisplayName("账套绑到非 COMPANY（分公司）⇒ 明确报错，不落库")
    void createWithNonCompanyOrgRejected() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.create(request(BRANCH, 0)));
        assertTrue(ex.getMessage().contains("公司(法人)"),
                "非 COMPANY 绑定必须给出「公司(法人)」口径的错误文案，实际：" + ex.getMessage());
        assertTrue(store.isEmpty(), "被拒绝的账套不得落库");
    }

    @Test
    @DisplayName("账套未指定所属法人 ⇒ 报错")
    void createWithoutOrgRejected() {
        assertThrows(BusinessException.class, () -> service.create(request(null, 0)));
        assertTrue(store.isEmpty());
    }

    @Test
    @DisplayName("绑 COMPANY 法人 ⇒ 创建成功；未指定状态默认未启用")
    void createWithCompanySucceedsDisabledByDefault() {
        Long id = service.create(request(LEGAL_A, null));
        assertNotNull(id, "创建应返回新 id");
        SysAccountingBook saved = store.get(id);
        assertEquals(LEGAL_A, saved.getOrgId(), "账套应绑在法人 101 上");
        assertEquals(0, saved.getStatus(), "未显式指定状态应默认未启用（先建结构）");
        assertEquals("01-01", saved.getFiscalYearStart(), "会计年度起始应有默认值");
        assertEquals("CNY", saved.getCurrency(), "币种应有默认值");
    }

    // ══════════════════ ① 只允许启用 1 个账套 ══════════════════

    @Test
    @DisplayName("已有 1 个启用账套时，再新建「启用」账套 ⇒ 报错（只允许 1 个）")
    void createEnabledWhenAnotherEnabledRejected() {
        seed(1L, LEGAL_A, 1, "BOOK-ENABLED");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.create(request(LEGAL_B, 1)));
        assertTrue(ex.getMessage().contains("只允许启用 1 个账套"),
                "第二条启用必须被拒，实际：" + ex.getMessage());
        assertNull(store.get(2L), "被拒绝的启用账套不得落库");
    }

    @Test
    @DisplayName("已有 1 个启用账套时，停用账套再启用 ⇒ 报错（启停路径同口径）")
    void enableSecondBookRejected() {
        seed(1L, LEGAL_A, 1, "BOOK-ENABLED");
        seed(2L, LEGAL_B, 0, "BOOK-DISABLED");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.updateStatus(2L, 1));
        assertTrue(ex.getMessage().contains("只允许启用 1 个账套"),
                "启停路径也必须拦第二条，实际：" + ex.getMessage());
        assertEquals(0, store.get(2L).getStatus(), "被拒绝后状态不得改变");
    }

    @Test
    @DisplayName("没有其他启用账套时，启用成功")
    void enableFirstBookSucceeds() {
        seed(1L, LEGAL_A, 0, "BOOK-ONE");
        service.updateStatus(1L, 1);
        assertEquals(1, store.get(1L).getStatus(), "唯一账套应能启用");
    }

    // ══════════════════ 附：一个法人至多一本账 ══════════════════

    @Test
    @DisplayName("同一法人已有账套（即使未启用）⇒ 再建报错")
    void createSecondBookSameOrgRejected() {
        seed(1L, LEGAL_A, 0, "BOOK-A1");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.create(request(LEGAL_A, 0)));
        assertTrue(ex.getMessage().contains("一个法人至多一本账"),
                "同法人重复建账应被拒，实际：" + ex.getMessage());
        assertEquals(1, store.size(), "不得新增");
    }

    @Test
    @DisplayName("编码重复 ⇒ 报错")
    void createDuplicateCodeRejected() {
        seed(1L, LEGAL_A, 0, "BOOK-101");
        SysAccountingBookVO vo = request(LEGAL_B, 0);
        vo.setCode("BOOK-101");
        BusinessException ex = assertThrows(BusinessException.class, () -> service.create(vo));
        assertTrue(ex.getMessage().contains("账套编码已存在"));
    }
}
