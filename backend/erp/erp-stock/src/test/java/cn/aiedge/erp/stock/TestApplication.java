package cn.aiedge.erp.stock;

import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 测试用最小启动类（仅 test 作用域，不参与打包）。
 *
 * <p>由来：erp-stock 是库模块，自身没有 {@code @SpringBootApplication}（真正的启动类在
 * core-api 的 {@code cn.aiedge.AiReadyApplication}，而本模块的测试 classpath 里没有 core-api）。
 * 于是本模块的 3 个 {@code @SpringBootTest}（StockControllerTest / StockServiceTest /
 * StockServiceIntegrationTest）会直接报
 * {@code Unable to find a @SpringBootConfiguration} —— 连上下文都没进，测试等于没跑。</p>
 *
 * <p>与 erp-purchase 的 {@code TestApplication} 同一处置：只提供可被发现的配置类，
 * 让 {@code @SpringBootTest} 能找到配置并从 {@code cn.aiedge.erp.stock} 起扫。
 * 注意：这些测试仍需要真实数据库/Redis，属集成测试，由 CI 的 integration 作业带 services 运行。</p>
 *
 * @author AI-Ready Team
 * @since 2026-10-02
 */
@SpringBootApplication
public class TestApplication {
}
