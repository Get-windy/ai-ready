package cn.aiedge.test.support;

import org.junit.jupiter.api.Tag;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * 全仓共享的集成测试底座：真 PostgreSQL（+ 按需 Redis / RabbitMQ）+ 真 Flyway 迁移。
 *
 * <h2>为什么需要它（设计书 §C5）</h2>
 * 本仓此前的 DB 集成测试跑在 H2 {@code MODE=PostgreSQL} 上，而 H2 对 PG 只是**近似**：
 * 部分唯一索引、{@code ON CONFLICT}、{@code GENERATED ... AS IDENTITY}、{@code JSONB}、
 * {@code session_replication_role} 等语义并不一致 —— 而本项目恰恰**靠部分唯一索引与
 * PG 特有语义**保证租户内唯一性。用 H2 测，等于这部分完全没测。
 * 更现实的问题是：H2 里根本没有 MyBatis 侧的表（本仓表结构唯一来源是 Flyway 迁移），
 * 于是这些测试连上下文都起不来，只能挂在「已知红」清单里。
 *
 * <h2>子类怎么用（只需两件事）</h2>
 * <pre>{@code
 * @SpringBootTest(classes = TestConfig.class)   // ① 声明自己的最小上下文
 * class XxxIntegrationTest extends BaseIntegrationTest {
 *     @Autowired XxxService service;            // ② 正常注入
 * }
 * }</pre>
 * 数据源、JPA、Flyway 由本类通过 {@link DynamicPropertySource} 指向容器，子类**不需要**
 * 再写任何 datasource 配置（也不要再写 H2 的 {@code @TestPropertySource}）。
 *
 * <h2>需要 Redis / RabbitMQ 时</h2>
 * 这两个容器是**按需**的：默认不启动，只有在子类的静态初始化块里显式调用
 * {@link #startRedis()} / {@link #startRabbitmq()} 才会起（未调用的测试类零开销）。
 * 之所以要显式调用，是因为若在 {@link #registerContainerProperties} 里无条件注册
 * {@code spring.data.redis.*}，只要 classpath 上有 spring-boot-starter-data-redis，
 * 属性绑定就会触发属性求值 ⇒ 容器被无条件拉起，"按需"名存实亡。
 *
 * <h2>无 Docker 时（本机 / 无容器运行时）</h2>
 * {@code @Testcontainers(disabledWithoutDocker = true)} 让**整个测试类被优雅跳过**
 * （JUnit 记为 skipped），而不是导入失败或伪通过。这是刻意选择：宁可显示"没跑"，
 * 也不能让"其实没测"绿灯过关。
 *
 * <h2>Flyway 迁移从哪来（重要，别改错）</h2>
 * 迁移脚本唯一来源是 {@code core/api/core-api/src/main/resources/db/migration}（592 个）。
 * core-api 依赖 core-base ⇒ core-base 的测试**无法**用 Maven 依赖把迁移拿过来：
 * Maven 3.9 连 test scope 的环都直接拒绝（实测 {@code ProjectCycleException: ... cycle in
 * the graph}）。因此采取「core-test-support 构建期把该目录作为额外 testResource 复制进
 * test-classes、随 test-jar 发布」的方式 —— 不成环，脚本仍只有一份。见该模块 pom 的
 * {@code <testResources>}。
 */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("integration-test")
public abstract class BaseIntegrationTest {

    /** 镜像与账号刻意写死在本类（不设默认值来自环境变量的"可变口径"），保证任何环境同构。 */
    private static final String POSTGRES_IMAGE = "postgres:14-alpine";
    private static final String REDIS_IMAGE = "redis:7-alpine";
    private static final String RABBITMQ_IMAGE = "rabbitmq:3-management-alpine";

    private static final String DB_USER = "test";
    private static final String DB_PASSWORD = "test";

    /**
     * PG 容器：声明为 {@code static} 字段 ⇒ 按 Testcontainers JUnit5 扩展的共享语义，
     * 同一 JVM 内**只启动一次**，所有子类共用，迁移也只跑一遍（592 个脚本，别每类重来）。
     * 库名可用 {@code -Dtest.pg.database=xxx} 覆盖（默认 ai_ready_test，容器自带，不会指到共享库）。
     */
    @Container
    protected static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse(POSTGRES_IMAGE))
            .withDatabaseName(System.getProperty("test.pg.database", "ai_ready_test"))
            .withUsername(DB_USER)
            .withPassword(DB_PASSWORD);

    /** 按需容器：未调用 startXxx() 时保持 null，属性也就不会被注册、容器不会被拉起。 */
    private static GenericContainer<?> redis;
    private static RabbitMQContainer rabbitmq;

    /**
     * 按需启动 Redis（6379）。子类在静态初始化块里调用即可，例如
     * {@code static { startRedis(); }}。Docker 不可用时返回 {@code null}（此时测试类会被
     * 整体跳过，子类无需处理）。
     */
    protected static GenericContainer<?> startRedis() {
        if (!isDockerAvailable()) {
            return null;
        }
        if (redis == null) {
            redis = new GenericContainer<>(DockerImageName.parse(REDIS_IMAGE)).withExposedPorts(6379);
            redis.start();
        }
        return redis;
    }

    /**
     * 按需启动 RabbitMQ（含 5672/15672）。语义同 {@link #startRedis()}。
     * 账号用镜像默认的 guest/guest —— 容器只在测试 JVM 生命周期内存在，不是生产凭据。
     */
    protected static RabbitMQContainer startRabbitmq() {
        if (!isDockerAvailable()) {
            return null;
        }
        if (rabbitmq == null) {
            rabbitmq = new RabbitMQContainer(DockerImageName.parse(RABBITMQ_IMAGE))
                    .withExposedPorts(5672, 15672);
            rabbitmq.start();
        }
        return rabbitmq;
    }

    /**
     * Docker 守护进程是否可用。仅用于「按需容器」在静态初始化阶段的自我保护：
     * 不可用时不去 start()，避免类初始化就抛异常、把「优雅跳过」变成「报错」。
     * 这里吞掉所有异常（含 Docker 环境探测自身的 IllegalStateException），只回 false。
     */
    protected static boolean isDockerAvailable() {
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 把容器地址注入 Spring 环境。
     *
     * <p>注意 {@link DynamicPropertySource} 的取值优先级**高于** {@code @TestPropertySource}
     * 内联属性与 {@code application-*.yml}，所以子类里遗留的 H2 datasource 配置不会"抢赢"——
     * 但那些配置必须删掉，否则只是留下误导后来者的死配置。</p>
     *
     * <p>Flyway：PG 容器是**全新空库**，因此不需要 {@code baseline-on-migrate}（那是给
     * "已有非空库"用的，留着反而会在库被污染时把已有结构当成基线、静默跳过迁移）。
     * 这里显式打开 Flyway 并沿用生产同一位置的 {@code classpath:db/migration}，
     * 让测试与生产的建表路径完全一致。</p>
     *
     * <p>JPA {@code ddl-auto} 强制 {@code none}（审计 C4 口径）：库结构的唯一来源是 Flyway，
     * 绝不能让 Hibernate 在测试里帮忙建表 —— 那会让"Flyway 建不出表"的缺陷被测不出来。</p>
     */
    @DynamicPropertySource
    static void registerContainerProperties(DynamicPropertyRegistry registry) {
        // 数据源 → 容器
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);

        // Flyway：与生产同款位置，测试期建表
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.flyway.locations", () -> "classpath:db/migration");

        // 不允许 Hibernate 越权建表（见方法注释）
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");

        // 按需容器：只有子类显式启动过才注册属性
        if (redis != null) {
            registry.add("spring.data.redis.host", redis::getHost);
            registry.add("spring.data.redis.port", redis::getFirstMappedPort);
        }
        if (rabbitmq != null) {
            registry.add("spring.rabbitmq.host", rabbitmq::getHost);
            registry.add("spring.rabbitmq.port", rabbitmq::getAmqpPort);
            registry.add("spring.rabbitmq.username", rabbitmq::getAdminUsername);
            registry.add("spring.rabbitmq.password", rabbitmq::getAdminPassword);
        }
    }
}
