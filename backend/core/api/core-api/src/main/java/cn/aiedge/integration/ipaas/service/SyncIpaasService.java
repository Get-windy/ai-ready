package cn.aiedge.integration.ipaas.service;

import cn.aiedge.integration.ipaas.dto.IpaasDtos;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 外链同步 iPaaS 控制台的服务契约（{@code /api/v1/sync-ipaas/**}）。
 *
 * <p><b>平台 / 租户边界</b>（每个方法都按这条实现）：</p>
 * <ul>
 *   <li>运行、步骤、错误队列：**当前租户**（平台超管按切换后的活动租户）；</li>
 *   <li>连接器目录：**全局可见**（平台资产，无租户维度）；</li>
 *   <li>调度列表：只列当前租户自己的配置（配置本身就是租户资产）。</li>
 * </ul>
 */
public interface SyncIpaasService {

    /** ① 看板：今天的运行/成功/失败/记录数 + 错误队列余量 + 最近运行与最近错误。 */
    IpaasDtos.DashboardVO dashboard();

    /** ② 连接器目录（全局）。 */
    List<IpaasDtos.ConnectorVO> connectors();

    /**
     * ③ 运行列表（分页）。
     *
     * @param status  运行状态（非法值按「不过滤」处理）
     * @param from    起始时刻（含），可为空
     * @param to      结束时刻（不含），可为空
     * @param configId 只看该配置
     */
    Map<String, Object> jobs(String status, String from, String to, Long configId,
                             Integer pageNum, Integer pageSize);

    /** ④ 运行详情：运行汇总 + 该运行的步骤明细。 */
    IpaasDtos.JobDetailVO job(String jobId);

    /**
     * ⑤ 手动触发一次同步。
     *
     * <p>配置不属于本租户、凭据未配置、引擎不可用都会抛
     * {@link cn.aiedge.common.exception.BusinessException}（由全局异常处理转成人话），
     * 而不是返回一个「看起来成功」的空 jobId。</p>
     */
    IpaasDtos.TriggerResultVO trigger(IpaasDtos.TriggerRequest request);

    /** ⑥ 错误队列（分页，仅当前租户）。 */
    Map<String, Object> errors(String status, Long configId, String billType,
                               Integer pageNum, Integer pageSize);

    /** ⑦ 重投一条错误（置 pending、next_retry_at=now、清 resolved_at）。返回受影响行数。 */
    int retryError(Long id);

    /** ⑧ 忽略一条错误（置 resolved 并记录 resolved_by）。返回受影响行数。 */
    int ignoreError(Long id);

    /** ⑨ 调度列表（每个配置一行）。 */
    List<IpaasDtos.ScheduleVO> schedules();

    /**
     * ⑩ 最近 N 天趋势（按自然日，含今天；缺失的日期补 0）。
     *
     * @param days 天数，1~90（越界会被夹住）
     */
    List<IpaasDtos.MetricVO> metrics(int days);

    /** ⑪ 引擎健康状态（复用 {@code SyncEngineLauncher}）。 */
    IpaasDtos.HealthVO health();

    /**
     * 日期归一（供 controller / 测试复用）：只取前 10 位按 {@code yyyy-MM-dd} 解析，
     * 因此 {@code 2026-12-05}、{@code 2026-12-05T10:00:00}、{@code 2026-12-05 10:00:00}
     * 都归到同一自然日。
     *
     * @return 解析不了返回 {@code null}（调用方按「不过滤」处理，而不是报 500）
     */
    static LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        String datePart = text.length() >= 10 ? text.substring(0, 10) : text;
        try {
            return LocalDate.parse(datePart);
        } catch (Exception e) {
            return null;
        }
    }
}
