package cn.aiedge.erp.printing.dto.v2;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 模板导入统计。
 *
 * <p>口径：
 * <ul>
 *   <li>imported：新建成功的条数（含因重名而改名后新建的）；</li>
 *   <li>renamed：imported 中因冲突改名的那部分（子集）；</li>
 *   <li>updated：strategy=overwrite 覆盖的条数；</li>
 *   <li>skipped：strategy=skip 因重名跳过的条数。</li>
 * </ul>
 */
@Data
public class PrintTemplateImportResult {

    private int total;

    private int imported;

    private int updated;

    private int skipped;

    private int renamed;

    /** 逐条处理说明（跳过/改名的原因等），便于前端提示 */
    private List<String> messages = new ArrayList<>();
}
