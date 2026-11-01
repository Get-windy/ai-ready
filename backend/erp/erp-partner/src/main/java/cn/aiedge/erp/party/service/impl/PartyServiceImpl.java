package cn.aiedge.erp.party.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.erp.party.dto.PartyContactRow;
import cn.aiedge.erp.party.entity.Party;
import cn.aiedge.erp.party.entity.PartyAttachment;
import cn.aiedge.erp.party.entity.PartyContact;
import cn.aiedge.erp.party.entity.PartyCustomerGrade;
import cn.aiedge.erp.party.entity.PartyLogisticsGrade;
import cn.aiedge.erp.party.entity.PartySupplierGrade;
import cn.aiedge.erp.party.mapper.PartyAttachmentMapper;
import cn.aiedge.erp.party.mapper.PartyContactMapper;
import cn.aiedge.erp.party.mapper.PartyCustomerGradeMapper;
import cn.aiedge.erp.party.mapper.PartyLogisticsGradeMapper;
import cn.aiedge.erp.party.mapper.PartyMapper;
import cn.aiedge.erp.party.mapper.PartyQueryParam;
import cn.aiedge.erp.party.mapper.PartySupplierGradeMapper;
import cn.aiedge.erp.party.service.IPartyCategoryService;
import cn.aiedge.erp.party.service.PartyMirrorWriter;
import cn.aiedge.erp.party.service.PartyService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
@Transactional(rollbackFor = Exception.class)
public class PartyServiceImpl extends ServiceImpl<PartyMapper, Party> implements PartyService {

    /** 双写：把 `biz_party` 的写入同步到 `party` / `party_tenant`（阶段 3 并存期，失败不阻断建档） */
    @Autowired
    private PartyMirrorWriter partyMirrorWriter;

    @Autowired
    private IPartyCategoryService partyCategoryService;

    // ── 删除时的级联目标（见 removeParty） ──
    @Autowired
    private PartyContactMapper partyContactMapper;
    @Autowired
    private PartyAttachmentMapper partyAttachmentMapper;
    @Autowired
    private PartyCustomerGradeMapper partyCustomerGradeMapper;
    @Autowired
    private PartySupplierGradeMapper partySupplierGradeMapper;
    @Autowired
    private PartyLogisticsGradeMapper partyLogisticsGradeMapper;

    /**
     * 按分类过滤往来单位：展开成「该分类 + 全部后代分类」再 IN。
     *
     * <p>⚠️ 不能用 {@code eq}：源系统的客户/供应商**全部挂在最末级分类**上，
     * 精确匹配会让父分类点开为空（实测点「餐饮客户」0 条、「炸鸡小吃」307 条）。</p>
     */
    private void applyCategoryFilter(LambdaQueryWrapper<Party> wrapper, Long categoryId) {
        if (categoryId == null) {
            return;
        }
        List<Long> ids = partyCategoryService.listSelfAndDescendantIds(categoryId);
        if (ids.isEmpty()) {
            // 分类不存在：保持旧语义（等价于查不到），也避免 IN () 的语法错误
            wrapper.eq(Party::getCategoryId, categoryId);
        } else {
            wrapper.in(Party::getCategoryId, ids);
        }
    }

    // ══════════════════════ 双写覆盖（阶段 3 · 方案 §3.3 方案 B 第 2 步） ══════════════════════
    //
    // 为什么**覆盖在这里**而不是改 N 个 controller：本类的写入天然是"所有走 service 的写"的汇聚点
    // （实测调用点：save / updateById / updateBatchById / saveBatch / removeById / removeByIds），
    // 覆盖一处即可全覆盖，改动面最小。⚠️ 直接调 `PartyMapper` 的写**绕不过**这里
    // （现存 4 处，都是积分/会员字段，属 C 组、不进 party ⇒ 当前无影响）。

    /**
     * 写后**回读整行**再镜像。
     *
     * <p>⚠️ 绝不能拿入参实体去镜像：`updateById` 在本仓大量用于**部分更新**
     * （例如 `updatePartyStatus` 只 set id + status），而镜像语句是"整行覆盖"，
     * 拿部分实体去写会把 `party.party_name` 之类**擦成 NULL**。
     * 回读一次库拿到的才是"这一行现在长什么样"。</p>
     */
    private void mirrorAfterWrite(Long id) {
        if (id == null) {
            return;
        }
        Party fresh = getById(id);
        if (fresh != null) {
            partyMirrorWriter.onWrite(fresh);
        }
    }

    /** id 可能是 String（本仓雪花 id 一律字符串）也可能是 Long，统一转一下；转不了返回 null（不镜像）。 */
    private static Long parseIdSafe(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.valueOf(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public boolean save(Party entity) {
        boolean ok = super.save(entity);
        if (ok) {
            mirrorAfterWrite(entity.getId());
        }
        return ok;
    }

    @Override
    public boolean updateById(Party entity) {
        boolean ok = super.updateById(entity);
        if (ok) {
            mirrorAfterWrite(entity.getId());
        }
        return ok;
    }

    @Override
    public boolean updateBatchById(Collection<Party> entityList) {
        boolean ok = super.updateBatchById(entityList);
        if (ok && entityList != null) {
            entityList.stream().map(Party::getId).forEach(this::mirrorAfterWrite);
        }
        return ok;
    }

    @Override
    public boolean saveBatch(Collection<Party> entityList) {
        boolean ok = super.saveBatch(entityList);
        if (ok && entityList != null) {
            entityList.stream().map(Party::getId).forEach(this::mirrorAfterWrite);
        }
        return ok;
    }

    @Override
    public boolean saveBatch(Collection<Party> entityList, int batchSize) {
        boolean ok = super.saveBatch(entityList, batchSize);
        if (ok && entityList != null) {
            entityList.stream().map(Party::getId).forEach(this::mirrorAfterWrite);
        }
        return ok;
    }

    @Override
    public boolean removeById(Serializable id) {
        boolean ok = super.removeById(id);
        if (ok) {
            partyMirrorWriter.onDelete(parseIdSafe(id));
        }
        return ok;
    }

    @Override
    public boolean removeByIds(Collection<?> list) {
        boolean ok = super.removeByIds(list);
        if (ok && list != null) {
            list.stream().map(PartyServiceImpl::parseIdSafe).forEach(partyMirrorWriter::onDelete);
        }
        return ok;
    }

    // ⚠️ 已知盲区：`update(Wrapper)`（无实体、只有条件）无法从入参知道"动了哪些行" ⇒ 不镜像。
    //    现存调用点 1 处；对账脚本（tools/sync-party-from-biz-party.cjs）能兜住这类漂移。

    @Override
    public Party getByPartyCode(String partyCode) {
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Party::getPartyCode, partyCode);
        wrapper.eq(Party::getDeleted, 0);
        return this.baseMapper.selectOne(wrapper);
    }

    @Override
    public List<Party> listByPartyType(Integer partyType) {
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Party::getPartyType, partyType);
        wrapper.eq(Party::getDeleted, 0);
        wrapper.orderByAsc(Party::getCreateTime).orderByAsc(Party::getId);
        return this.baseMapper.selectList(wrapper);
    }

    @Override
    public List<Party> listByCategoryId(Long categoryId) {
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Party::getDeleted, 0);
        applyCategoryFilter(wrapper, categoryId);
        wrapper.orderByAsc(Party::getCreateTime).orderByAsc(Party::getId);
        return this.baseMapper.selectList(wrapper);
    }

    @Override
    public boolean checkPartyCodeExists(String partyCode) {
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Party::getPartyCode, partyCode);
        wrapper.eq(Party::getDeleted, 0);
        return this.baseMapper.selectCount(wrapper) > 0;
    }

    @Override
    public boolean checkPartyCodeExists(String partyCode, Long excludeId) {
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Party::getPartyCode, partyCode);
        wrapper.eq(Party::getDeleted, 0);
        wrapper.ne(Party::getId, excludeId);
        return this.baseMapper.selectCount(wrapper) > 0;
    }

    @Override
    public boolean updatePartyStatus(Long partyId, Integer status) {
        Party party = this.getById(partyId);
        if (party == null) {
            return false;
        }
        party.setStatus(status);
        return this.updateById(party);
    }

    @Override
    public List<Party> listByPartyLevel(String partyLevel) {
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Party::getPartyLevel, partyLevel);
        wrapper.eq(Party::getDeleted, 0);
        wrapper.orderByAsc(Party::getCreateTime).orderByAsc(Party::getId);
        return this.baseMapper.selectList(wrapper);
    }

    @Override
    public List<Party> listByStatus(Integer status) {
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Party::getStatus, status);
        wrapper.eq(Party::getDeleted, 0);
        wrapper.orderByAsc(Party::getCreateTime).orderByAsc(Party::getId);
        return this.baseMapper.selectList(wrapper);
    }

    @Override
    public Party getPartyDetailById(Long partyId) {
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Party::getId, partyId);
        wrapper.eq(Party::getDeleted, 0);
        return this.baseMapper.selectOne(wrapper);
    }

    @Override
    public boolean hasTransactions(Long partyId) {
        return partyId != null && this.baseMapper.hasTransactions(partyId);
    }

    /**
     * 往来单位的唯一删除入口。三处 Controller（`/api/erp/party`、`/api/erp/md/customer`、
     * `/api/supplier`）全部改为调用本方法，语义见接口 javadoc。
     *
     * <p>⚠️ 供应商扩展行 `biz_party_supplier_ext` 的级联**不在这里**：该表由
     * `erp-supplier-portal` 拥有，而本模块不依赖它（模块各管自己的扩展表）。
     * `/api/supplier` 的调用方在本方法返回后再软删自己那张扩展行。</p>
     */
    @Override
    public void removeParty(Long partyId, String role) {
        if (partyId == null) {
            throw BusinessException.badRequest("往来单位 ID 不能为空");
        }
        Party party = getById(partyId);
        if (party == null) {
            throw BusinessException.notFound("往来单位不存在或已被删除");
        }

        String targetRole = StringUtils.hasText(role) ? role.trim().toUpperCase(Locale.ROOT) : null;
        List<String> current = splitRoles(party.getRoles());
        if (targetRole != null && !current.isEmpty() && !current.contains(targetRole)) {
            throw BusinessException.badRequest("该往来单位不具备「" + targetRole + "」身份，不能按该身份删除");
        }

        // ① 有业务单据引用 ⇒ 拒绝（主数据只能停用，不能删）
        //    错误文案带上编码+名称：批量删除时前端只弹一条消息，不带标识就没法定位是哪一个
        if (hasTransactions(partyId)) {
            String who = (party.getPartyCode() == null ? "" : party.getPartyCode() + " ")
                    + (party.getPartyName() == null ? "" : party.getPartyName());
            throw BusinessException.badRequest(
                    "往来单位「" + who.trim() + "」已被业务单据引用，不能删除；请改用「停用」");
        }

        List<String> kept = new ArrayList<>();
        for (String r : current) {
            if (!r.equals(targetRole)) {
                kept.add(r);
            }
        }

        if (targetRole != null && !kept.isEmpty()) {
            // ② 多身份：只摘掉这一重身份，主体保留（否则客户/供应商/物流身份会一起消失）
            party.setRoles(String.join(",", kept));
            updateById(party);
        } else {
            // ③ 仅剩这一重身份（或未指定身份）：软删主体 + 级联单位级附属
            //    注：`removeById` 已被本类覆写，会一并处理 `party` / `party_tenant` 镜像的删除
            removeById(partyId);
            cascadeSubjectChildren(partyId);
        }

        if (targetRole != null) {
            cascadeRoleChildren(partyId, targetRole);
        }
    }

    /** 逗号分隔的多身份 → 列表（去空白项） */
    private static List<String> splitRoles(String roles) {
        List<String> out = new ArrayList<>();
        if (!StringUtils.hasText(roles)) {
            return out;
        }
        for (String r : roles.split(",")) {
            String t = r.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    /**
     * 单位级附属：主体不存在就没有意义的从属数据，**只在整体软删时**级联。
     *
     * <p>注意 `biz_party_contact` 是「单位 × 联系人」的**关联行**（联系人是独立实体，
     * 可挂多个单位）⇒ 这里只软删关联行，**不删联系人本体**。</p>
     */
    private void cascadeSubjectChildren(Long partyId) {
        partyContactMapper.delete(new LambdaQueryWrapper<PartyContact>()
                .eq(PartyContact::getPartyId, partyId));
        partyAttachmentMapper.delete(new LambdaQueryWrapper<PartyAttachment>()
                .eq(PartyAttachment::getPartnerId, partyId));
    }

    /**
     * 身份级附属：摘掉某一重身份时，把只属于该身份的关联一并软删。
     * （供应商扩展行由 `erp-supplier-portal` 自己处理，见 {@link #removeParty} 的说明。）
     */
    private void cascadeRoleChildren(Long partyId, String role) {
        switch (role) {
            case PartyService.ROLE_CUSTOMER -> partyCustomerGradeMapper.delete(
                    new LambdaQueryWrapper<PartyCustomerGrade>().eq(PartyCustomerGrade::getPartyId, partyId));
            case PartyService.ROLE_SUPPLIER -> partySupplierGradeMapper.delete(
                    new LambdaQueryWrapper<PartySupplierGrade>().eq(PartySupplierGrade::getPartyId, partyId));
            case PartyService.ROLE_LOGISTICS -> partyLogisticsGradeMapper.delete(
                    new LambdaQueryWrapper<PartyLogisticsGrade>().eq(PartyLogisticsGrade::getPartyId, partyId));
            default -> {
                // 未识别身份：无身份级附属需要级联
            }
        }
    }

    @Override
    public IPage<Party> getPartyPage(String keyword, Integer partyType, Integer status,
                                     Long categoryId, String settleType, String region,
                                     String handler, String address,
                                     LocalDate createTimeStart, LocalDate createTimeEnd,
                                     LocalDate lastTradeStart, LocalDate lastTradeEnd,
                                     Integer pageNum, Integer pageSize) {
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Party::getDeleted, 0);

        if (StringUtils.hasText(keyword)) {
            // 基础资料占位「请输入物流公司名称/编号/备注」→ 编号/名称/简称/助记码/电话/备注 模糊匹配
            wrapper.and(w -> w.like(Party::getPartyCode, keyword)
                    .or().like(Party::getPartyName, keyword)
                    .or().like(Party::getShortName, keyword)
                    .or().like(Party::getMnemonicCode, keyword)
                    .or().like(Party::getPhone, keyword)
                    .or().like(Party::getRemark, keyword));
        }
        if (partyType != null) {
            wrapper.eq(Party::getPartyType, partyType);
        }
        if (status != null) {
            wrapper.eq(Party::getStatus, status);
        }
        applyCategoryFilter(wrapper, categoryId);
        if (StringUtils.hasText(settleType)) {
            wrapper.eq(Party::getSettlementType, "挂账".equals(settleType) ? 1 : 0);
        }
        if (createTimeStart != null) {
            wrapper.ge(Party::getCreateTime, createTimeStart.atStartOfDay());
        }
        if (createTimeEnd != null) {
            wrapper.le(Party::getCreateTime, createTimeEnd.plusDays(1).atStartOfDay());
        }

        wrapper.orderByDesc(Party::getCreateTime).orderByDesc(Party::getId);
        return this.page(new Page<>(pageNum != null ? pageNum : 1, pageSize != null ? pageSize : 20), wrapper);
    }

    /** 往来单位类型 → 多重身份标识（与 party_type 一一对应） */
    private static final Map<Integer, String> ROLE_BY_PARTY_TYPE = Map.of(
            1, "CUSTOMER",
            2, "SUPPLIER",
            3, "LOGISTICS",
            4, "OTHER");

    @Override
    public IPage<Party> getPartyPageByRole(String keyword, Integer partyType, Integer status,
                                           Long categoryId, String settleType,
                                           LocalDate createTimeStart, LocalDate createTimeEnd,
                                           Boolean showAsCustomer, Integer pageNum, Integer pageSize) {
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Party::getDeleted, 0);

        if (StringUtils.hasText(keyword)) {
            wrapper.and(w -> w.like(Party::getPartyCode, keyword)
                    .or().like(Party::getPartyName, keyword)
                    .or().like(Party::getShortName, keyword)
                    .or().like(Party::getMnemonicCode, keyword)
                    .or().like(Party::getPhone, keyword)
                    .or().like(Party::getRemark, keyword));
        }
        if (partyType != null) {
            String role = ROLE_BY_PARTY_TYPE.get(partyType);
            if (Boolean.TRUE.equals(showAsCustomer) && role != null) {
                // 合并多重身份：本类型 ∪ roles 中含该身份的单位（对标「显示客户中的供应商」）
                wrapper.and(w -> w.eq(Party::getPartyType, partyType)
                        .or().like(Party::getRoles, role));
            } else {
                wrapper.eq(Party::getPartyType, partyType);
            }
        }
        if (status != null) {
            wrapper.eq(Party::getStatus, status);
        }
        applyCategoryFilter(wrapper, categoryId);
        if (StringUtils.hasText(settleType)) {
            wrapper.eq(Party::getSettlementType, "挂账".equals(settleType) ? 1 : 0);
        }
        if (createTimeStart != null) {
            wrapper.ge(Party::getCreateTime, createTimeStart.atStartOfDay());
        }
        if (createTimeEnd != null) {
            wrapper.le(Party::getCreateTime, createTimeEnd.plusDays(1).atStartOfDay());
        }

        wrapper.orderByAsc(Party::getPartyCode);
        return this.page(new Page<>(pageNum != null ? pageNum : 1, pageSize != null ? pageSize : 20), wrapper);
    }

    @Override
    public IPage<Party> getCustomerPage(PartyQueryParam query, Integer pageNum, Integer pageSize) {
        PartyQueryParam q = query != null ? query : new PartyQueryParam();
        return this.baseMapper.selectCustomerPage(
                new Page<>(pageNum != null ? pageNum : 1, pageSize != null ? pageSize : 20), q);
    }

    @Override
    public IPage<Party> getMemberPage(PartyQueryParam query, Integer pageNum, Integer pageSize) {
        PartyQueryParam q = query != null ? query : new PartyQueryParam();
        return this.baseMapper.selectMemberPage(
                new Page<>(pageNum != null ? pageNum : 1, pageSize != null ? pageSize : 20), q);
    }

    @Override
    public IPage<PartyContactRow> getContactPage(PartyQueryParam query, Integer pageNum, Integer pageSize) {
        PartyQueryParam q = query != null ? query : new PartyQueryParam();
        return this.baseMapper.selectContactPage(
                new Page<>(pageNum != null ? pageNum : 1, pageSize != null ? pageSize : 20), q);
    }

    @Override
    public List<Party> search(String keyword, Integer partyType) {
        PartyQueryParam query = new PartyQueryParam();
        query.setKeyword(keyword);
        query.setPartyType(partyType);
        return search(query);
    }

    @Override
    public List<Party> search(PartyQueryParam query) {
        PartyQueryParam q = query != null ? query : new PartyQueryParam();
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Party::getDeleted, 0);
        wrapper.eq(Party::getStatus, 1);
        if (q.getPartyType() != null) {
            wrapper.eq(Party::getPartyType, q.getPartyType());
        }
        if (StringUtils.hasText(q.getKeyword())) {
            wrapper.and(w -> w.like(Party::getPartyCode, q.getKeyword())
                    .or().like(Party::getPartyName, q.getKeyword())
                    .or().like(Party::getShortName, q.getKeyword())
                    .or().like(Party::getPhone, q.getKeyword()));
        }
        applyDataScopeFilter(wrapper, q);
        wrapper.orderByDesc(Party::getCreateTime).orderByDesc(Party::getId);
        wrapper.last("LIMIT 50");
        return this.baseMapper.selectList(wrapper);
    }

    @Override
    public List<Party> getPartyList(Integer partyType, Integer status, Integer pageSize) {
        PartyQueryParam query = new PartyQueryParam();
        query.setPartyType(partyType);
        query.setStatus(status);
        query.setPageSize(pageSize);
        return getPartyList(query);
    }

    @Override
    public List<Party> getPartyList(PartyQueryParam query) {
        PartyQueryParam q = query != null ? query : new PartyQueryParam();
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Party::getDeleted, 0);
        if (q.getPartyType() != null) {
            wrapper.eq(Party::getPartyType, q.getPartyType());
        }
        if (q.getStatus() != null) {
            wrapper.eq(Party::getStatus, q.getStatus());
        } else {
            wrapper.eq(Party::getStatus, 1);
        }
        applyDataScopeFilter(wrapper, q);
        wrapper.orderByDesc(Party::getCreateTime).orderByDesc(Party::getId);
        if (q.getPageSize() != null && q.getPageSize() > 0) {
            wrapper.last("LIMIT " + q.getPageSize());
        }
        return this.baseMapper.selectList(wrapper);
    }

    /**
     * 在 LambdaQueryWrapper 上追加对象级数据权限（往来单位 / 区域 / 客户级别）。
     * <p>仅供 /list、/search 这类不走 XML 的查询使用；XML 查询由各自的 &lt;if&gt; 块处理。
     * 口径与 XML 一致：ids 为 null = 未配置不限制；非 null 但为空 = 配置存在但无有效 id
     * ⇒ 必须查不到数据，不能退化成不限制。</p>
     */
    private void applyDataScopeFilter(LambdaQueryWrapper<Party> wrapper, PartyQueryParam q) {
        if (q == null) {
            return;
        }
        List<Long> ids = q.getIds();
        if (ids != null) {
            if (ids.isEmpty()) {
                wrapper.apply("1 = 0");
            } else {
                wrapper.in(Party::getId, ids);
            }
        }
        // biz_party.region / party_level 存的是名称，授权对象是 id ⇒ 子查询换算名称
        appendNameScope(wrapper, Party::getRegion, "erp_customer_region", "region_name", q.getRegionIds());
        appendNameScope(wrapper, Party::getPartyLevel, "biz_customer_grade", "grade_name", q.getGradeIds());
    }

    /** 名称列的子查询过滤：id 集合已由 Controller 转成数值，直接内联不会引入注入面。 */
    private void appendNameScope(LambdaQueryWrapper<Party> wrapper,
                                 com.baomidou.mybatisplus.core.toolkit.support.SFunction<Party, ?> column,
                                 String table, String nameColumn, List<Long> scopeIds) {
        if (scopeIds == null) {
            return;
        }
        if (scopeIds.isEmpty()) {
            wrapper.apply("1 = 0");
            return;
        }
        String in = scopeIds.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        wrapper.inSql(column, "SELECT " + nameColumn + " FROM " + table
                + " WHERE id IN (" + in + ") AND deleted = 0");
    }

    @Override
    public Integer getNextSeq(String prefix) {
        LambdaQueryWrapper<Party> wrapper = new LambdaQueryWrapper<>();
        wrapper.likeRight(Party::getPartyCode, prefix);
        wrapper.eq(Party::getDeleted, 0);
        wrapper.orderByDesc(Party::getId);
        wrapper.last("LIMIT 500");
        List<Party> candidates = this.baseMapper.selectList(wrapper);

        // 编号有两种形态：
        //   1) 前缀 + 序号（如 GYS494557）——历史形态，序号全局递增
        //   2) 前缀-YYYYMMDD-序号（如 WLDW-20260911-001）——前端 generateCode 形态，序号按日重置
        // 旧实现只按「前缀后的整串」parseInt，形态 2 必然解析失败而恒返回 1，导致编号重复。
        String today = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        Pattern datedPattern = Pattern.compile("^" + Pattern.quote(prefix) + "-(\\d{8})-(\\d+)$");
        Pattern plainPattern = Pattern.compile("^" + Pattern.quote(prefix) + "(\\d+)$");
        int max = 0;
        for (Party p : candidates) {
            String code = p.getPartyCode();
            if (code == null) continue;
            Matcher dated = datedPattern.matcher(code);
            if (dated.matches()) {
                if (today.equals(dated.group(1))) {
                    max = Math.max(max, parseIntSafe(dated.group(2)));
                }
                continue;
            }
            Matcher plain = plainPattern.matcher(code);
            if (plain.matches()) {
                max = Math.max(max, parseIntSafe(plain.group(1)));
            }
        }
        return max + 1;
    }

    private int parseIntSafe(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
