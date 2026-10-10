package cn.aiedge.erp.purchase.integration;

import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * erp-purchase 集成测试基类。
 *
 * <p>此前它是一份**自建**的 Testcontainers 底座：自带 PostgreSQL / RabbitMQ / Redis 三个容器、
 * 自写 {@code @DynamicPropertySource}，且在 {@code @BeforeEach} 里 DELETE / INSERT 一批
 * {@code purchase_*} 表做种子数据。实测这份底座有四个问题：</p>
 * <ol>
 *   <li>没有 {@code @Tag("integration")}，也没开 {@code disabledWithoutDocker} ⇒ 无 Docker 时
 *       不是优雅跳过而是导入/启动报错；</li>
 *   <li>从未接 Flyway —— 测试 classpath 上看不到迁移脚本，{@code setupTestData} 依赖的
 *       {@code purchase_suppliers} / {@code purchase_products} 等表**无人创建**（全仓迁移里也没有
 *       这些表），所谓"已工作"不成立；</li>
 *   <li>{@code application-integration-test.yml} 里还挂着
 *       {@code test.containers.postgres.init-script-path: classpath:init-test-db.sql} —— 该资源
 *       全仓不存在；</li>
 *   <li>Redis / RabbitMQ 无条件拉容器（即便用例根本不用）。</li>
 * </ol>
 *
 * <p>现改为继承全仓共享底座 {@link cn.aiedge.test.support.BaseIntegrationTest}
 * （{@code core-test-support} 的 test-jar）：真 PG 容器 + 真 Flyway 迁移（迁移脚本随 test-jar
 * 以 {@code classpath:db/migration} 分发）+ {@code @Tag("integration")} +
 * {@code @Testcontainers(disabledWithoutDocker = true)}。Redis / RabbitMQ 改为**按需**，
 * 本批用例不需要，故不启动。行为对齐见 {@code docs/} 的 C5 审计口径。</p>
 *
 * <p>子类仍需自行声明 {@code @SpringBootTest} 与 {@code @AutoConfigureMockMvc}
 * （共享底座刻意不加，避免替所有模块规定上下文）。{@code @ActiveProfiles("integration-test")}
 * 已由底座声明，此处不再重复。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
public abstract class BaseIntegrationTest extends cn.aiedge.test.support.BaseIntegrationTest {
}
