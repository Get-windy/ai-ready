package cn.aiedge.base.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.ComponentScan;

/**
 * 测试配置类
 * 用于集成测试时提供Spring Boot上下文
 *
 * <p><b>为什么必须显式 {@code @MapperScan}（2026-10-02 T3 定位）</b>：本仓全局只在
 * {@code core-api} 的 {@code AiReadyApplication} 上声明了 {@code @MapperScan("cn.aiedge.**.mapper")}，
 * 而 `@SpringBootTest(classes = TestConfig.class)` 用的是本类这个最小上下文 ——
 * **Mapper 接口一个都不会被注册**，于是任何注入 Mapper 的 Service
 * （如 {@code SysOperLogServiceImpl} 的 {@code baseMapper}）在建上下文时就报
 * 「No qualifying bean of type ...Mapper」。补上与本仓同款包路径的 MapperScan 即可，
 * 生产装配路径不受影响。</p>
 */
@SpringBootApplication
@ComponentScan(basePackages = {"cn.aiedge.base"})
@MapperScan("cn.aiedge.base.**.mapper")
public class TestConfig {
}