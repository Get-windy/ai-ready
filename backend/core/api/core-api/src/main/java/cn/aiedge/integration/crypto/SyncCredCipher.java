package cn.aiedge.integration.crypto;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * 外链同步口令（{@code sync_data_source.source_password}）的字段级加密，AES-256-GCM。
 *
 * <p>这列注释一直写着「加密存储」，但改造前全链路没有任何加解密 —— 租户交给我们的是
 * 旧系统的账号口令，明文落库是真实合规风险。本类补上写侧的加密。</p>
 *
 * <p><b>与引擎逐字互认</b>：密文格式 {@code enc:v1:} + base64(iv(12 字节) || 密文 || tag(16 字节))，
 * 与同步引擎的 {@code core/crypto.py} 是同一份口径。写密文的是 Java（保存配置），
 * 解密文的是 Python（引擎拿口令登录旧系统）—— 任一侧改格式都会让引擎登录失败。</p>
 *
 * <p><b>为什么密钥缺失时保持明文</b>：{@code SYNC_CRED_KEY} 未配置就不加密、落库仍为明文，
 * 与改造前行为完全一致（零回归）。这是刻意的 opt-in —— 加密方（Java 写）与解密方
 * （Python 读）必须同时持有同一把密钥，只在一侧配置的后果是引擎把密文当口令去登录、
 * 整个同步全挂；宁可「没配就明文」，也不做只开一半的加密。</p>
 *
 * <p><b>但密钥配错不放过</b>：密钥存在却不是合法 base64 / 不是 32 字节时直接抛错，
 * 不回落明文 —— 那会让运维以为"已经加密了"而实际是明文，比报错危险得多（fail closed）。</p>
 *
 * <p>存量明文（无 {@code enc:v1:} 前缀）一律原样通过，因此不需要数据迁移。</p>
 */
public final class SyncCredCipher {

    /** 密文前缀（带版本号，便于日后换算法）；判定是否已加密只看它 */
    public static final String PREFIX = "enc:v1:";

    /** 密钥来源：环境变量，内容是 base64 编码的 32 字节 */
    private static final String ENV_KEY = "SYNC_CRED_KEY";

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int KEY_BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();

    /** 密钥只解析一次：环境变量在 JVM 生命周期内不会变 */
    private static volatile boolean keyLoaded = false;
    private static volatile SecretKeySpec cachedKey;

    private SyncCredCipher() {
    }

    /** 是否已加密（只看前缀）。没有前缀的一律当存量明文。 */
    public static boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX);
    }

    /** 是否已配置加密密钥（供运维/测试判断当前处于加密态还是明文态） */
    public static boolean isKeyConfigured() {
        return key() != null;
    }

    /**
     * 加密。密钥未配置或入参为空/已是密文时原样返回 —— 使调用方无需判断开关，
     * 「没配密钥」与「本来就不该加密」两种情况下行为一致。
     */
    public static String encrypt(String plain) {
        if (plain == null || plain.isEmpty() || isEncrypted(plain)) {
            return plain;
        }
        SecretKeySpec key = key();
        if (key == null) {
            return plain;
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            // Java 的 GCM 输出天然是「密文 || tag」，正是引擎 AESGCM 期望的拼接方式
            byte[] sealed = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] envelope = new byte[iv.length + sealed.length];
            System.arraycopy(iv, 0, envelope, 0, iv.length);
            System.arraycopy(sealed, 0, envelope, iv.length, sealed.length);
            return PREFIX + Base64.getEncoder().encodeToString(envelope);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("外链同步口令加密失败", e);
        }
    }

    /**
     * 解密。无前缀的存量明文原样返回；有前缀但密钥没配 / 解不开时抛错，不静默降级为明文
     * —— 否则会把密文当口令送去登录，报出来的是"账号密码错误"，与真实原因（密钥没配）八竿子打不着。
     */
    public static String decrypt(String value) {
        if (!isEncrypted(value)) {
            return value;
        }
        SecretKeySpec key = key();
        if (key == null) {
            throw new IllegalStateException(
                    "口令是加密存储的（" + PREFIX + "），但环境变量 " + ENV_KEY + " 未配置，无法解密");
        }
        try {
            byte[] envelope = Base64.getDecoder().decode(value.substring(PREFIX.length()));
            if (envelope.length <= IV_BYTES) {
                throw new IllegalStateException("外链同步口令密文长度非法（短于 IV）");
            }
            byte[] iv = Arrays.copyOfRange(envelope, 0, IV_BYTES);
            byte[] sealed = Arrays.copyOfRange(envelope, IV_BYTES, envelope.length);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(sealed), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("外链同步口令解密失败（密钥不匹配或密文损坏）", e);
        }
    }

    private static SecretKeySpec key() {
        if (!keyLoaded) {
            synchronized (SyncCredCipher.class) {
                if (!keyLoaded) {
                    cachedKey = loadKey();
                    keyLoaded = true;
                }
            }
        }
        return cachedKey;
    }

    private static SecretKeySpec loadKey() {
        String raw = System.getenv(ENV_KEY);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(raw.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(ENV_KEY + " 不是合法的 base64", e);
        }
        if (bytes.length != KEY_BYTES) {
            throw new IllegalStateException(
                    ENV_KEY + " 必须是 base64 编码的 " + KEY_BYTES + " 字节（AES-256），实际 " + bytes.length + " 字节");
        }
        return new SecretKeySpec(bytes, "AES");
    }
}
