package cn.aiedge.org.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.org.dto.SysAccountingBookVO;
import cn.aiedge.org.entity.SysAccountingBook;
import cn.aiedge.org.entity.SysOrg;
import cn.aiedge.org.mapper.SysAccountingBookMapper;
import cn.aiedge.org.model.OrgType;
import cn.aiedge.org.service.SysAccountingBookService;
import cn.aiedge.org.service.SysOrgService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 账套服务实现（B7-3）。
 *
 * <p><b>三条硬校验</b>：</p>
 * <ol>
 *   <li>账套绑定的组织必须是 {@code orgType = COMPANY} 且 {@code is_legal_entity = 1} 的法人节点；</li>
 *   <li>当前阶段一个租户**只允许启用 1 个账套**（启用前查其他启用账套数）；</li>
 *   <li>一个法人至多一本账（新建 / 改绑时查同法人账套数）。</li>
 * </ol>
 *
 * <p>新建账套未显式指定状态时默认**未启用**（对齐「其余先建结构、置为未启用」的口径）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SysAccountingBookServiceImpl extends ServiceImpl<SysAccountingBookMapper, SysAccountingBook>
        implements SysAccountingBookService {

    /** 启用。 */
    private static final int STATUS_ENABLED = 1;

    /** 未启用。 */
    private static final int STATUS_DISABLED = 0;

    private static final String DEFAULT_FISCAL_YEAR_START = "01-01";
    private static final String DEFAULT_CURRENCY = "CNY";

    private final SysOrgService sysOrgService;

    // ────────────────────────── 查询 ──────────────────────────

    @Override
    public List<SysAccountingBookVO> listBooks(Integer status) {
        LambdaQueryWrapper<SysAccountingBook> wrapper = new LambdaQueryWrapper<>();
        if (status != null) {
            wrapper.eq(SysAccountingBook::getStatus, status);
        }
        wrapper.orderByDesc(SysAccountingBook::getStatus).orderByAsc(SysAccountingBook::getId);
        return this.list(wrapper).stream().map(this::toVO).collect(Collectors.toList());
    }

    @Override
    public SysAccountingBookVO getDetail(Long id) {
        SysAccountingBook book = this.getById(id);
        if (book == null) {
            throw BusinessException.notFound("账套不存在");
        }
        return toVO(book);
    }

    // ────────────────────────── 写入 ──────────────────────────

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long create(SysAccountingBookVO request) {
        String code = requireText(request.getCode(), "账套编码不能为空");
        String name = requireText(request.getName(), "账套名称不能为空");
        if (countByCode(code, null) > 0) {
            throw BusinessException.badRequest("账套编码已存在：" + code);
        }
        SysOrg legal = requireLegalEntityOrg(request.getOrgId());
        if (countByOrg(legal.getId(), null) > 0) {
            throw BusinessException.badRequest("该法人已存在账套，一个法人至多一本账：" + legal.getName());
        }

        int status = request.getStatus() == null ? STATUS_DISABLED : request.getStatus();
        if (isEnabled(status)) {
            assertNoOtherEnabled(null);
        }

        SysAccountingBook book = new SysAccountingBook();
        book.setCode(code);
        book.setName(name);
        book.setOrgId(legal.getId());
        book.setFiscalYearStart(defaultIfBlank(request.getFiscalYearStart(), DEFAULT_FISCAL_YEAR_START));
        book.setCurrency(defaultIfBlank(request.getCurrency(), DEFAULT_CURRENCY));
        book.setChartOfAccounts(request.getChartOfAccounts());
        book.setStatus(status);
        book.setRemark(request.getRemark());
        this.save(book);
        log.info("创建账套成功: id={}, code={}, orgId={}, status={}", book.getId(), code, book.getOrgId(), status);
        return book.getId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void update(Long id, SysAccountingBookVO request) {
        SysAccountingBook book = this.getById(id);
        if (book == null) {
            throw BusinessException.notFound("账套不存在");
        }
        if (StringUtils.hasText(request.getCode())) {
            String code = request.getCode().trim();
            if (countByCode(code, id) > 0) {
                throw BusinessException.badRequest("账套编码已存在：" + code);
            }
            book.setCode(code);
        }
        if (StringUtils.hasText(request.getName())) {
            book.setName(request.getName().trim());
        }
        if (request.getOrgId() != null && !request.getOrgId().equals(book.getOrgId())) {
            SysOrg legal = requireLegalEntityOrg(request.getOrgId());
            if (countByOrg(legal.getId(), id) > 0) {
                throw BusinessException.badRequest("该法人已存在账套，一个法人至多一本账：" + legal.getName());
            }
            book.setOrgId(legal.getId());
        }
        if (request.getFiscalYearStart() != null) {
            book.setFiscalYearStart(request.getFiscalYearStart());
        }
        if (request.getCurrency() != null) {
            book.setCurrency(request.getCurrency());
        }
        if (request.getChartOfAccounts() != null) {
            book.setChartOfAccounts(request.getChartOfAccounts());
        }
        book.setRemark(request.getRemark());
        if (request.getStatus() != null) {
            if (isEnabled(request.getStatus())) {
                assertNoOtherEnabled(id);
            }
            book.setStatus(request.getStatus());
        }
        this.updateById(book);
        log.info("更新账套成功: id={}, status={}", id, book.getStatus());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateStatus(Long id, Integer status) {
        SysAccountingBook book = this.getById(id);
        if (book == null) {
            throw BusinessException.notFound("账套不存在");
        }
        if (status == null) {
            throw BusinessException.badRequest("状态不能为空");
        }
        if (isEnabled(status)) {
            assertNoOtherEnabled(id);
        }
        book.setStatus(status);
        this.updateById(book);
        log.info("账套启停: id={}, status={}", id, status);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        SysAccountingBook book = this.getById(id);
        if (book == null) {
            throw BusinessException.notFound("账套不存在");
        }
        this.removeById(id);
        log.info("删除账套成功: id={}", id);
    }

    // ────────────────────────── 校验与转换 ──────────────────────────

    /**
     * 账套必须绑在「公司(法人)」节点上：{@code orgType = COMPANY} 且 {@code is_legal_entity = 1}。
     * 非 COMPANY（分公司 / 门店 / 仓库 / 部门）一律拒绝 —— 账套是法人级的核算主体。
     */
    private SysOrg requireLegalEntityOrg(Long orgId) {
        if (orgId == null) {
            throw BusinessException.badRequest("请选择账套所属法人");
        }
        SysOrg org = sysOrgService.getById(orgId);
        if (org == null) {
            throw BusinessException.badRequest("所属法人组织不存在：" + orgId);
        }
        boolean isCompany = OrgType.COMPANY.name().equals(org.getOrgType());
        boolean isLegal = Integer.valueOf(1).equals(org.getIsLegalEntity());
        if (!isCompany || !isLegal) {
            throw BusinessException.badRequest("账套必须绑定在「公司(法人)」类型的组织上：" + org.getName());
        }
        return org;
    }

    /** 当前阶段只允许 1 个启用账套：存在其他启用账套则拒绝。 */
    private void assertNoOtherEnabled(Long excludeId) {
        Long enabled = baseMapper.countEnabledExcluding(excludeId);
        if (enabled != null && enabled > 0) {
            throw BusinessException.badRequest("当前阶段一个租户只允许启用 1 个账套，请先停用其他账套");
        }
    }

    private long countByCode(String code, Long excludeId) {
        Long n = baseMapper.countByCodeExcluding(code, excludeId);
        return n == null ? 0L : n;
    }

    private long countByOrg(Long orgId, Long excludeId) {
        Long n = baseMapper.countByOrgExcluding(orgId, excludeId);
        return n == null ? 0L : n;
    }

    private boolean isEnabled(Integer status) {
        return Integer.valueOf(STATUS_ENABLED).equals(status);
    }

    private String requireText(String value, String message) {
        if (!StringUtils.hasText(value)) {
            throw BusinessException.badRequest(message);
        }
        return value.trim();
    }

    private String defaultIfBlank(String value, String fallback) {
        return StringUtils.hasText(value) ? value.trim() : fallback;
    }

    private SysAccountingBookVO toVO(SysAccountingBook book) {
        SysAccountingBookVO vo = new SysAccountingBookVO();
        BeanUtils.copyProperties(book, vo);
        if (book.getOrgId() != null) {
            SysOrg org = sysOrgService.getById(book.getOrgId());
            if (org != null) {
                vo.setOrgName(org.getName());
            }
        }
        return vo;
    }
}
