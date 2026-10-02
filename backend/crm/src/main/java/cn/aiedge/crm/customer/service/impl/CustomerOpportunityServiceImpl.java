package cn.aiedge.crm.customer.service.impl;

import cn.aiedge.common.exception.BusinessException;
import cn.aiedge.common.serial.BizNumberGeneratorService;
import cn.aiedge.crm.customer.entity.CustomerOpportunity;
import cn.aiedge.crm.customer.mapper.CustomerOpportunityMapper;
import cn.aiedge.crm.customer.service.CustomerOpportunityService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class CustomerOpportunityServiceImpl extends ServiceImpl<CustomerOpportunityMapper, CustomerOpportunity> implements CustomerOpportunityService {

    /** 系统统一号段服务（biz_number_sequence，行锁 + 按日重置） */
    private final BizNumberGeneratorService bizNumberGeneratorService;

    /** 商机阶段值域：1 初步接触 → 5 成交（与 getStageDesc 一一对应） */
    private static final int STAGE_MIN = 1;
    private static final int STAGE_MAX = 5;

    @Override
    public CustomerOpportunity getByOpportunityCode(String opportunityCode) {
        LambdaQueryWrapper<CustomerOpportunity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(CustomerOpportunity::getOpportunityCode, opportunityCode);
        wrapper.eq(CustomerOpportunity::getDeleted, 0);
        return baseMapper.selectOne(wrapper);
    }

    @Override
    public Page<CustomerOpportunity> pageList(String keyword, Long customerId, Integer opportunityStage,
                                                Integer status, Long salesPersonId, int pageNum, int pageSize) {
        LambdaQueryWrapper<CustomerOpportunity> wrapper = buildQueryWrapper(keyword, customerId, opportunityStage, status, salesPersonId);
        wrapper.orderByDesc(CustomerOpportunity::getCreatedAt);
        return baseMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
    }

    @Override
    public List<CustomerOpportunity> exportList(String keyword, Long customerId, Integer opportunityStage,
                                                  Integer status, Long salesPersonId) {
        LambdaQueryWrapper<CustomerOpportunity> wrapper = buildQueryWrapper(keyword, customerId, opportunityStage, status, salesPersonId);
        wrapper.orderByDesc(CustomerOpportunity::getCreatedAt);
        return baseMapper.selectList(wrapper);
    }

    /**
     * 构建公共查询条件
     */
    private LambdaQueryWrapper<CustomerOpportunity> buildQueryWrapper(String keyword, Long customerId,
                                                                       Integer opportunityStage, Integer status,
                                                                       Long salesPersonId) {
        LambdaQueryWrapper<CustomerOpportunity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(CustomerOpportunity::getDeleted, 0);

        if (keyword != null && !keyword.isEmpty()) {
            wrapper.and(w -> w.like(CustomerOpportunity::getOpportunityName, keyword)
                    .or().like(CustomerOpportunity::getCustomerName, keyword));
        }

        if (customerId != null) {
            wrapper.eq(CustomerOpportunity::getCustomerId, customerId);
        }

        if (opportunityStage != null) {
            wrapper.eq(CustomerOpportunity::getOpportunityStage, opportunityStage);
        }

        if (status != null) {
            wrapper.eq(CustomerOpportunity::getStatus, status);
        }

        if (salesPersonId != null) {
            wrapper.eq(CustomerOpportunity::getSalesPersonId, salesPersonId);
        }
        return wrapper;
    }

    @Override
    public List<CustomerOpportunity> listByCustomerId(Long customerId) {
        LambdaQueryWrapper<CustomerOpportunity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(CustomerOpportunity::getDeleted, 0);
        wrapper.eq(CustomerOpportunity::getCustomerId, customerId);
        wrapper.orderByDesc(CustomerOpportunity::getCreatedAt);
        return baseMapper.selectList(wrapper);
    }

    @Override
    public List<CustomerOpportunity> listBySalesPersonId(Long salesPersonId) {
        LambdaQueryWrapper<CustomerOpportunity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(CustomerOpportunity::getDeleted, 0);
        wrapper.eq(CustomerOpportunity::getSalesPersonId, salesPersonId);
        wrapper.orderByDesc(CustomerOpportunity::getCreatedAt);
        return baseMapper.selectList(wrapper);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CustomerOpportunity advanceStage(Long opportunityId) {
        CustomerOpportunity opportunity = baseMapper.selectById(opportunityId);
        if (opportunity == null || opportunity.getDeleted() == 1) {
            throw BusinessException.notFound("商机不存在: " + opportunityId);
        }
        
        int currentStage = opportunity.getOpportunityStage();
        if (currentStage >= 5) {
            throw BusinessException.badRequest("商机已处于最终阶段");
        }
        // ⚠️ 审计 11 模块 P1：终态（已赢单 2 / 已输单 3）不能再推进阶段 ——
        //    「推进」会把 stage 一路加上去，等于把一笔已经结算的商机重新拉回进行中。
        if (opportunity.getStatus() != null && (opportunity.getStatus() == 2 || opportunity.getStatus() == 3)) {
            throw BusinessException.badRequest("商机已是终态（赢单/输单），不能再推进阶段");
        }

        int nextStage = currentStage + 1;
        opportunity.setOpportunityStage(nextStage);
        opportunity.setOpportunityStageDesc(getStageDesc(nextStage));
        
        int probability = getProbabilityByStage(nextStage);
        opportunity.setProbability(probability);
        
        baseMapper.updateById(opportunity);
        log.info("商机阶段推进: {} -> {}", opportunity.getOpportunityCode(), nextStage);
        return opportunity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CustomerOpportunity updateStage(Long opportunityId, Integer stage) {
        if (stage == null || stage < STAGE_MIN || stage > STAGE_MAX) {
            throw BusinessException.badRequest("商机阶段取值非法，应为 " + STAGE_MIN + "-" + STAGE_MAX + "：" + stage);
        }
        CustomerOpportunity opportunity = baseMapper.selectById(opportunityId);
        if (opportunity == null || (opportunity.getDeleted() != null && opportunity.getDeleted() == 1)) {
            throw BusinessException.notFound("商机不存在: " + opportunityId);
        }

        // ⚠️ 审计 11 模块 P1：原实现不看当前状态就能把商机拖来拖去 ——
        //    已赢单(status=2)的商机可被拖回未成交阶段（顺带把赢单痕迹 actualCloseDate 清掉），
        //    已输单(status=3)的也能被"复活"。赢单/输单是**已经进了业绩口径**的终态，
        //    要改判应当新建商机，而不是原地改写历史。
        Integer currentStatus = opportunity.getStatus();
        if (currentStatus != null && currentStatus == 3) {
            throw BusinessException.badRequest("已输单的商机不能再调整阶段");
        }
        if (currentStatus != null && currentStatus == 2 && stage != STAGE_MAX) {
            throw BusinessException.badRequest("已赢单的商机不能回退阶段；如需重开请新建商机");
        }

        opportunity.setOpportunityStage(stage);
        opportunity.setOpportunityStageDesc(getStageDesc(stage));
        opportunity.setProbability(getProbabilityByStage(stage));

        // 拖到「成交」阶段时按赢单口径收口；拖回未成交阶段则清掉赢单痕迹
        if (stage == STAGE_MAX) {
            opportunity.setStatus(2);
            opportunity.setStatusDesc("赢单");
            if (opportunity.getActualCloseDate() == null) {
                opportunity.setActualCloseDate(LocalDate.now());
            }
        } else if (opportunity.getStatus() != null && opportunity.getStatus() == 2) {
            opportunity.setStatus(1);
            opportunity.setStatusDesc("进行中");
            opportunity.setActualCloseDate(null);
        }

        baseMapper.updateById(opportunity);
        log.info("商机阶段更新: {} -> {}", opportunity.getOpportunityCode(), stage);
        return opportunity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CustomerOpportunity winOpportunity(Long opportunityId, BigDecimal actualAmount) {
        CustomerOpportunity opportunity = baseMapper.selectById(opportunityId);
        if (opportunity == null || opportunity.getDeleted() == 1) {
            throw BusinessException.notFound("商机不存在: " + opportunityId);
        }
        
        // 已输单的商机不能再改判赢单（与 loseOpportunity 里"已赢单不能改判输单"对称）
        if (opportunity.getStatus() != null && opportunity.getStatus() == 3) {
            throw BusinessException.badRequest("已输单的商机不能改判为赢单；如需重开请新建商机");
        }
        opportunity.setOpportunityStage(5);
        opportunity.setOpportunityStageDesc("成交");
        opportunity.setStatus(2);
        opportunity.setStatusDesc("赢单");
        opportunity.setActualAmount(actualAmount);
        opportunity.setActualCloseDate(LocalDate.now());
        opportunity.setProbability(100);
        
        baseMapper.updateById(opportunity);
        log.info("商机赢单: {}, 金额: {}", opportunity.getOpportunityCode(), actualAmount);
        return opportunity;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CustomerOpportunity loseOpportunity(Long opportunityId, String loseReason) {
        CustomerOpportunity opportunity = baseMapper.selectById(opportunityId);
        if (opportunity == null || opportunity.getDeleted() == 1) {
            throw BusinessException.notFound("商机不存在: " + opportunityId);
        }
        
        // ⚠️ 审计 11 模块 P1：已赢单的商机不能再被判输 —— 赢单已经产生实际成交金额与业绩统计，
        //    原地改判会让"这个月的成交额"事后变小，且没有任何冲销痕迹。
        if (opportunity.getStatus() != null && opportunity.getStatus() == 2) {
            throw BusinessException.badRequest("已赢单的商机不能改判为输单");
        }
        opportunity.setStatus(3);
        opportunity.setStatusDesc("输单");
        opportunity.setLoseReason(loseReason);
        opportunity.setActualCloseDate(LocalDate.now());
        opportunity.setProbability(0);
        
        baseMapper.updateById(opportunity);
        log.info("商机输单: {}, 原因: {}", opportunity.getOpportunityCode(), loseReason);
        return opportunity;
    }

    @Override
    public Map<String, Object> getOpportunityStatistics(Long salesPersonId) {
        LambdaQueryWrapper<CustomerOpportunity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(CustomerOpportunity::getDeleted, 0);
        if (salesPersonId != null) {
            wrapper.eq(CustomerOpportunity::getSalesPersonId, salesPersonId);
        }
        
        List<CustomerOpportunity> opportunities = baseMapper.selectList(wrapper);
        
        BigDecimal totalEstimated = BigDecimal.ZERO;
        BigDecimal totalActual = BigDecimal.ZERO;
        int totalCount = opportunities.size();
        int winCount = 0;
        int loseCount = 0;
        int activeCount = 0;
        
        for (CustomerOpportunity opp : opportunities) {
            totalEstimated = totalEstimated.add(opp.getEstimatedAmount() != null ? opp.getEstimatedAmount() : BigDecimal.ZERO);
            if (opp.getActualAmount() != null) {
                totalActual = totalActual.add(opp.getActualAmount());
            }
            
            if (opp.getStatus() == 2) {
                winCount++;
            } else if (opp.getStatus() == 3) {
                loseCount++;
            } else {
                activeCount++;
            }
        }
        
        // 分母是「已赢 + 已输」，与 totalCount 无关：一条已结商机都没有时分母为 0。
        // 原写法只判 totalCount > 0 ⇒ 除零 ArithmeticException 被兜底成 500（2026-09-23 真机实测）
        int closedCount = winCount + loseCount;
        BigDecimal winRate = closedCount > 0
                ? BigDecimal.valueOf(winCount * 100).divide(BigDecimal.valueOf(closedCount), 2, BigDecimal.ROUND_HALF_UP)
                : BigDecimal.ZERO;
        
        Map<String, Object> statistics = new HashMap<>();
        statistics.put("totalCount", totalCount);
        statistics.put("winCount", winCount);
        statistics.put("loseCount", loseCount);
        statistics.put("activeCount", activeCount);
        statistics.put("totalEstimated", totalEstimated);
        statistics.put("totalActual", totalActual);
        statistics.put("winRate", winRate);
        
        return statistics;
    }

    @Override
    public String generateOpportunityCode() {
        // 走系统统一号段（biz_number_sequence + SELECT FOR UPDATE），不再「查最大号 +1」
        return bizNumberGeneratorService.nextNumber("CRM_OPPORTUNITY");
    }

    private String getStageDesc(int stage) {
        switch (stage) {
            case 1: return "初步接触";
            case 2: return "需求确认";
            case 3: return "方案报价";
            case 4: return "商务谈判";
            case 5: return "成交";
            default: return "未知";
        }
    }

    private int getProbabilityByStage(int stage) {
        switch (stage) {
            case 1: return 10;
            case 2: return 30;
            case 3: return 50;
            case 4: return 70;
            case 5: return 100;
            default: return 0;
        }
    }
}