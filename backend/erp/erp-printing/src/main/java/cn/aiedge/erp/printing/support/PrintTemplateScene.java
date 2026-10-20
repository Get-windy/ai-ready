package cn.aiedge.erp.printing.support;

import java.util.Set;

/**
 * 打印模板的场景与渲染模式常量。
 *
 * <p>为什么用常量而不是枚举：模板表的两列是 varchar，历史数据与外部调用都按字符串读写，
 * 用枚举会引入 MyBatis 映射与 JSON 序列化的额外约定；这里只集中定义合法取值，
 * 避免同一个字符串散落在 controller / service / 前端三处各写一遍。</p>
 */
public final class PrintTemplateScene {

    private PrintTemplateScene() {
    }

    /** 单据整页打印（历史数据默认值） */
    public static final String DOC = "DOC";
    public static final String BOX = "BOX";
    public static final String LOGISTICS = "LOGISTICS";
    public static final String BARCODE = "BARCODE";
    public static final String COMBO_BARCODE = "COMBO_BARCODE";
    public static final String BATCH_BARCODE = "BATCH_BARCODE";
    public static final String LOCATION_BARCODE = "LOCATION_BARCODE";

    public static final Set<String> ALL = Set.of(
            DOC, BOX, LOGISTICS, BARCODE, COMBO_BARCODE, BATCH_BARCODE, LOCATION_BARCODE);

    /** 标签场景（渲染走 LABEL 模式） */
    public static final Set<String> LABEL_SCENES = Set.of(
            BOX, LOGISTICS, BARCODE, COMBO_BARCODE, BATCH_BARCODE, LOCATION_BARCODE);

    public static final String MODE_PAGE = "PAGE";
    public static final String MODE_LABEL = "LABEL";
    public static final Set<String> ALL_MODES = Set.of(MODE_PAGE, MODE_LABEL);

    /** 归一化：空值回落到单据整页，保证历史调用方无需改参数 */
    public static String normalizeScene(String scene) {
        return scene == null || scene.isBlank() ? DOC : scene.trim().toUpperCase();
    }

    public static String normalizeMode(String mode) {
        return mode == null || mode.isBlank() ? MODE_PAGE : mode.trim().toUpperCase();
    }

    /** 场景与模式的默认搭配：标签场景默认 LABEL，其余默认 PAGE */
    public static String defaultModeFor(String scene) {
        return LABEL_SCENES.contains(normalizeScene(scene)) ? MODE_LABEL : MODE_PAGE;
    }
}
