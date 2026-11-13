package cn.aiedge.trade.channel;

import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * 淘宝 TOP 签名规则单测。
 *
 * <p>签名是整条外部渠道链路的前置条件：排序、拼接或大小写任一环节出错，
 * 平台侧所有接口都会返回签名错误。这里用独立的 {@link MessageDigest} 计算期望值，
 * 锁住「参数名升序 → key+value 拼接 → 前后加 secret → MD5 大写」这一口径。</p>
 */
class TaobaoChannelAdapterSignTest {

    @Test
    void topSignFollowsTopMd5Rule() throws Exception {
        TreeMap<String, String> params = new TreeMap<>();
        params.put("app_key", "test-key");
        params.put("method", "taobao.time.get");
        params.put("format", "json");
        params.put("v", "2.0");
        params.put("sign_method", "md5");
        params.put("timestamp", "2026-01-01 00:00:00");

        String secret = "test-secret";
        String raw = secret
                + "app_keytest-key"
                + "formatjson"
                + "methodtaobao.time.get"
                + "sign_methodmd5"
                + "timestamp2026-01-01 00:00:00"
                + "v2.0"
                + secret;
        String expected = HexFormat.of().withUpperCase().formatHex(
                MessageDigest.getInstance("MD5").digest(raw.getBytes(StandardCharsets.UTF_8)));

        assertEquals(expected, TaobaoChannelAdapter.topSign(params, secret));
    }

    @Test
    void callbackSignSkipsSignFieldAndSortsKeys() throws Exception {
        String secret = "callback-secret";
        Map<String, Object> payload = JSONUtil.parseObj(
                "{\"topic\":\"trade\",\"tid\":\"123456\",\"sign\":\"ignored\",\"status\":\"WAIT_SELLER_SEND_GOODS\"}");

        String raw = secret
                + "statusWAIT_SELLER_SEND_GOODS"
                + "tid123456"
                + "topictrade"
                + secret;
        String expected = HexFormat.of().withUpperCase().formatHex(
                MessageDigest.getInstance("MD5").digest(raw.getBytes(StandardCharsets.UTF_8)));

        assertEquals(expected, TaobaoChannelAdapter.callbackSign(payload, secret));
        // sign 字段被篡改不应影响期望值
        payload.put("sign", "tampered");
        assertEquals(expected, TaobaoChannelAdapter.callbackSign(payload, secret));
        assertNotEquals(expected, TaobaoChannelAdapter.callbackSign(payload, "other-secret"));
    }
}
