package cn.aiedge.dict.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 字典状态「大小写口径」回归测试。
 *
 * <p><b>为什么必须有它</b>：字典 status 曾经写入用小写（枚举 code = {@code "enabled"}），
 * 读取却按大写 {@code 'ENABLED'} 筛选（{@code DictItemMapper.xml} / {@code DictTypeMapper.xml}，
 * 前端也按 {@code 'ENABLED'} 精确比较）。这种不一致**不报错**：接口照样返回
 * {@code success:true}，只是刚保存的字典项立刻读不到（列表/下拉为空），
 * 属于最典型的静默失败。本测试把「写入侧必须是大写」这条口径钉死，防止再次回退。</p>
 *
 * <p>不启动 Spring、不连数据库，秒级完成。</p>
 *
 * @author AI-Ready Team
 * @since 0.3.31
 */
class DictStatusCanonicalCaseTest {

    @Test
    @DisplayName("状态枚举 code 必须是大写（与读取侧、前端、字段注释口径一致）")
    void enumCodesAreUpperCase() {
        assertThat(DictItem.Status.ENABLED.getCode()).isEqualTo("ENABLED");
        assertThat(DictItem.Status.DISABLED.getCode()).isEqualTo("DISABLED");
        assertThat(DictType.Status.ENABLED.getCode()).isEqualTo("ENABLED");
        assertThat(DictType.Status.DISABLED.getCode()).isEqualTo("DISABLED");
    }

    @Test
    @DisplayName("归一化：外部传入的大小写一律收敛为大写，空白视为未传")
    void normalizeConvergesToUpperCase() {
        assertThat(DictItem.Status.normalize("enabled")).isEqualTo("ENABLED");
        assertThat(DictItem.Status.normalize(" ENABLED ")).isEqualTo("ENABLED");
        assertThat(DictItem.Status.normalize("Enabled")).isEqualTo("ENABLED");
        assertThat(DictType.Status.normalize("disabled")).isEqualTo("DISABLED");
        assertThat(DictType.Status.normalize("Disabled")).isEqualTo("DISABLED");
        // null / 空白交由调用方兜底默认值 ENABLED，避免落库 NULL 或空串后同样读不到
        assertThat(DictItem.Status.normalize(null)).isNull();
        assertThat(DictItem.Status.normalize("   ")).isNull();
        assertThat(DictType.Status.normalize(null)).isNull();
        assertThat(DictType.Status.normalize("")).isNull();
    }

    @Test
    @DisplayName("读取 SQL 不得再出现小写状态字面量（写入小写、读取大写的原始缺陷）")
    void readSqlDoesNotFilterByLowerCaseStatus() throws IOException {
        assertThat(readClasspathText("mapper/dict/DictItemMapper.xml"))
                .doesNotContain("status = 'enabled'")
                .doesNotContain("status = 'disabled'");
        assertThat(readClasspathText("mapper/dict/DictTypeMapper.xml"))
                .doesNotContain("status = 'enabled'")
                .doesNotContain("status = 'disabled'");
    }

    private String readClasspathText(String resource) throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as("classpath 资源缺失: %s", resource).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
