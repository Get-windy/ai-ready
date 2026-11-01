package cn.aiedge.erp.printing.spi;

import java.util.Map;

/**
 * 打印数据装配器（SPI）。
 *
 * 每个「可打印单据」实现一个，由 Spring 收进 {@link PrintDataProviderRegistry}。
 * 打印时后端按 pageCode 找到它，自己从库里把单据头 + 明细组装成**标准打印数据包**。
 *
 * 为什么要有这一层：
 * 早先由页面把整张实体（SaleOrder / SaleOutbound …）交给前端渲染接口，
 * 各页字段名不同 ⇒ 每个页面的模板都得重配一遍 field；
 * 页面想打印也必须自己懂「怎么挑模板、怎么调渲染」。装配器把这两件事都收到后端，
 * 模板面对的永远是同一套标准字段，新页面接入 = 写一个装配器 + 建一个模板，前端零改动。
 *
 * 数据包契约（模板里 field 引用的就是这些键）：
 * <ul>
 *   <li>单据头：平铺键值，如 {@code orderNo / orderDate / customerName / billAmount}</li>
 *   <li>明细：固定键 {@code items}，值为 {@code List<Map>}，
 *       每行如 {@code lineNo / productName / specification / unit / quantity / unitPrice / lineAmount}</li>
 *   <li>合计：单行能算的放明细行字段；需跨行汇总的放顶层（如 {@code totalQuantity}）</li>
 * </ul>
 */
public interface PrintDataProvider {

    /**
     * 页面编码。必须与 {@code sys_print_template.page_code}、
     * 前端 {@code <PrintDialog page-code="…">} 三处完全一致。
     */
    String pageCode();

    /**
     * 装配打印数据。
     *
     * @param documentId 单据主键
     * @return 标准打印数据包；单据不存在时返回 {@code null}，由调用方抛业务异常
     */
    Map<String, Object> load(Long documentId);

    /** 单据编号，用于打印留痕与预览标题；取不到返回 null */
    default String documentNo(Long documentId) {
        return null;
    }

    /**
     * 单据创建人（{@code create_by}），仅用于打印归属校验。
     *
     * <p>调用场景：调用方已经自带打印数据、不会走 {@link #load(Long)} 时
     * （如链路打印的 {@code dataJson}），仍要按单据主键确认「这张单是不是我的」，
     * 否则拿他人单据 id + 自造数据就能提交打印任务。</p>
     *
     * <p>默认返回 {@code null} = 该装配器给不出归属，调用方按「无归属」放行
     * （与 {@code DocOwnershipGuard} 对历史数据的口径一致）。手写装配器如需纳入
     * 归属校验，覆写本方法即可；<b>不要</b>用打印数据里的展示字段猜归属。</p>
     */
    default Long ownerId(Long documentId) {
        return null;
    }

    /**
     * 采样一份数据包，供设计器展示「这个页面能引用哪些字段」。
     *
     * <p>默认不支持：手写装配器的字段随业务口径变化，给不出可靠清单时宁可让设计器
     * 显示「该页面暂无字段清单」，也不要凭猜测列一批错字段。字段名直接来自实体属性名的
     * 装配器（{@code GenericPrintDataProvider}）能自动实现本方法。</p>
     *
     * <p>⚠️ 只用来取**字段名与类型**，调用方不得把里面的值下发出去——采样走的可能是任意租户的单据。</p>
     *
     * @return 采样数据包；无样例数据（空库）返回 null
     */
    default Map<String, Object> sample() {
        return null;
    }
}
