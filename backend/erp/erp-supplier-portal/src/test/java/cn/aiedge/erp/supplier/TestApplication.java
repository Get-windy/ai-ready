package cn.aiedge.erp.supplier;

import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 测试用最小启动类。
 *
 * <p>erp-supplier-portal 是类库模块，本身没有 {@code @SpringBootConfiguration}；
 * {@code @WebMvcTest} 切片测试需要一个可被发现的配置类。仅扫描本模块包，
 * 避免加载无关模块的配置。</p>
 */
@SpringBootApplication
public class TestApplication {
}
