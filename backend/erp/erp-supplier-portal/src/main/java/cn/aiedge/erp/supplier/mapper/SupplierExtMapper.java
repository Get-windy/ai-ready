package cn.aiedge.erp.supplier.mapper;

import cn.aiedge.erp.supplier.model.entity.SupplierExtEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 供应商专有属性扩展 Mapper（{@code biz_party_supplier_ext}，1:1 于 {@code biz_party}）。
 *
 * <p>租户维度的普通表：有 {@code tenant_id} 且不在 {@code IGNORE_TENANT_TABLES} 内
 * ⇒ 租户拦截器自动过滤/盖章，不需要 {@code @InterceptorIgnore}。
 */
@Mapper
public interface SupplierExtMapper extends BaseMapper<SupplierExtEntity> {
}
