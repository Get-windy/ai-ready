package cn.aiedge.crosstenant.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 商品检测报告/资质（{@code product_certificate}）。
 *
 * <p>拥有方登记，可按商品（可选批次）共享给合作伙伴；读取仍受
 * {@code tenant_link.share_certificates} 与商品范围约束。</p>
 */
@Data
@TableName("product_certificate")
public class ProductCertificate implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long tenantId;

    private Long productId;

    private String batchNo;

    /** INSPECTION 检测报告 / QUALIFICATION 资质 / OTHER */
    private String certType;

    private String title;

    private String issuer;

    private String fileUrl;

    private LocalDate issueDate;

    private LocalDate expiryDate;

    private Boolean shareToPartners;

    @TableLogic
    private Integer deleted;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
