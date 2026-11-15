package cn.aiedge.erp.expense.model;

import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.TenantId;
import org.hibernate.annotations.UpdateTimestamp;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/**
 * 基础实体类
 */
@Data
@MappedSuperclass
public abstract class BaseEntity {
    
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;
    
    @Column(name = "created_by", length = 50)
    private String createdBy;
    
    @CreationTimestamp
    @Column(name = "created_at")
    private LocalDateTime createdAt;
    
    @Column(name = "updated_by", length = 50)
    private String updatedBy;
    
    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
    
    @Column(name = "deleted", nullable = false)
    private Boolean deleted = false;
    
    @Column(name = "version", nullable = false)
    @Version
    private Integer version = 0;
    
    /**
     * 租户标识（Hibernate 多租户判别列）。
     *
     * <p>本模块走 JPA，不经过 MyBatis 的租户拦截器；{@link TenantId} 让 Hibernate 对
     * 每条 JPQL/派生查询自动追加 {@code tenant_id = ?}，写入时自动盖章，
     * 从而与 MyBatis 侧的隔离口径对齐。它是只读列：租户由
     * {@code JpaTenantConfig} 的 resolver 决定，业务代码不得自行改写。</p>
     */
    @TenantId
    @Column(name = "tenant_id", length = 50, updatable = false)
    private String tenantId;
    
    @Column(name = "remark", length = 500)
    private String remark;
    
    /**
     * 逻辑删除标记
     */
    public void markAsDeleted() {
        this.deleted = true;
    }
    
    /**
     * 恢复删除
     */
    public void restore() {
        this.deleted = false;
    }
    
    /**
     * 是否已删除
     */
    public boolean isDeleted() {
        return Boolean.TRUE.equals(deleted);
    }
}