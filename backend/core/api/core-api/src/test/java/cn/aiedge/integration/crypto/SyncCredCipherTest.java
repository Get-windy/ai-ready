package cn.aiedge.integration.crypto;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 外链同步口令加解密的用例。
 *
 * <p>本类对「密钥配没配」两种环境都成立 —— 因为设计上**密钥未配置时保持明文**（零回归），
 * 所以同一个 JVM 里两种行为都是正确行为，用 {@code assumeTrue} 分流：</p>
 * <ul>
 *   <li>不设 {@code SYNC_CRED_KEY} 跑：断言加密是空操作（与改造前一致）；</li>
 *   <li>设了 {@code SYNC_CRED_KEY} 跑：断言密文格式与往返一致，并打印密文供跨语言校验
 *       （反方向由 {@code SYNC_CRED_TEST_CIPHER} 注入）。</li>
 * </ul>
 *
 * <p>测试密钥一律来自环境变量，**绝不硬编码进仓库**。</p>
 */
class SyncCredCipherTest {

    /** 跨语言（Python 侧）产生的密文与它对应的明文，由环境变量注入 */
    private static final String ENV_TEST_CIPHER = "SYNC_CRED_TEST_CIPHER";
    private static final String ENV_TEST_PLAIN = "SYNC_CRED_TEST_PLAIN";

    @Test
    @DisplayName("存量明文无前缀 → 两侧都原样通过，不需要数据迁移")
    void passesThroughLegacyPlaintext() {
        assertFalse(SyncCredCipher.isEncrypted("ql361-password-明文"));
        assertEquals("ql361-password-明文", SyncCredCipher.decrypt("ql361-password-明文"));
        assertNull(SyncCredCipher.decrypt(null));
        assertNull(SyncCredCipher.encrypt(null));
    }

    @Test
    @DisplayName("配置密钥 → 密文带 enc:v2:<keyId>: 前缀、能还原，并打印给跨语言校验")
    void encryptsAndRoundTripsWhenKeyConfigured() {
        assumeTrue(SyncCredCipher.isKeyConfigured(), "未配置 SYNC_CRED_KEY：走明文分支，见下一个用例");

        String plain = "ql361-跨语言往返-9F3a!@#";
        String cipher = SyncCredCipher.encrypt(plain);

        assertTrue(cipher.startsWith(SyncCredCipher.PREFIX_V2), "密文必须带 enc:v2: 前缀");
        assertTrue(cipher.matches("enc:v2:[0-9a-f]{8}:[A-Za-z0-9+/]+={0,2}"),
                "v2 信封 = keyId + 标准 base64");
        assertEquals(SyncCredCipher.currentKeyId(),
                cipher.substring(SyncCredCipher.PREFIX_V2.length(),
                        SyncCredCipher.PREFIX_V2.length() + 8),
                "密文里的 keyId 必须是当前钥");
        assertEquals(plain, SyncCredCipher.decrypt(cipher), "本侧往返必须还原");

        // 随机 IV ⇒ 同一明文两次加密不同（GCM 不可复用 nonce）
        assertFalse(cipher.equals(SyncCredCipher.encrypt(plain)), "随机 IV 应让两次密文不同");

        // 交给跨语言校验：Python 解这一段，断言还原为上面的明文
        System.out.println("[cross-lang] JAVA_PLAIN=" + plain);
        System.out.println("[cross-lang] JAVA_CIPHERTEXT=" + cipher);
    }

    @Test
    @DisplayName("未配置密钥 → 加密是空操作，落库仍是明文（与改造前一致）")
    void keepsPlaintextWhenKeyMissing() {
        assumeTrue(!SyncCredCipher.isKeyConfigured(), "已配置 SYNC_CRED_KEY：走加密分支");

        assertEquals("plain-pwd", SyncCredCipher.encrypt("plain-pwd"),
                "密钥缺失必须保持明文 —— 与改造前行为一致");
        assertEquals("plain-pwd", SyncCredCipher.decrypt("plain-pwd"));
    }

    @Test
    @DisplayName("反方向：必须能解开 Python 侧产生的密文")
    void decryptsCipherFromPython() {
        String cipher = System.getenv(ENV_TEST_CIPHER);
        String plain = System.getenv(ENV_TEST_PLAIN);
        assumeTrue(cipher != null && !cipher.isBlank() && plain != null, "未注入跨语言密文：跳过");

        assertEquals(plain, SyncCredCipher.decrypt(cipher), "必须能解开 Python 侧产生的密文");
        System.out.println("[cross-lang] PY2JAVA OK plain=" + plain);
    }
}
