package cn.aiedge.integration.crypto;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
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
 * <p><b>密钥从哪来（2026-10-15 起不再"没配就明文"）</b>：依次尝试
 * ① 环境变量 {@code SYNC_CRED_KEY}；② 密钥文件（{@code SYNC_CRED_KEY_FILE} 指定路径，
 * 默认 {@code ~/.ai-ready/sync-cred.key}）；③ <b>都没有就自动生成一把并写入该文件</b>。
 * 自动生成是刻意的：改造前"没配密钥 = 明文落库"是个静默的安全缺口 ——
 * 租户交给我们的是旧系统的账号口令，明文存库是真实合规风险（2026-10-15 实测 dev 库即明文）。
 * Java 与 Python 读**同一个文件**，所以两端密钥天然一致，不会出现"只开一半的加密"。</p>
 *
 * <p><b>但密钥配错不放过</b>：密钥存在却不是合法 base64 / 不是 32 字节时直接抛错，
 * 不回落明文 —— 那会让运维以为"已经加密了"而实际是明文，比报错危险得多（fail closed）。</p>
 *
 * <p>存量明文（无 {@code enc:v1:} 前缀）一律原样通过，因此不需要数据迁移。</p>
 */
public final class SyncCredCipher {

    /** 密文前缀（带版本号，便于日后换算法）；判定是否已加密只看它 */
    public static final String PREFIX = "enc:v1:";

    /** 密钥来源①：环境变量，内容是 base64 编码的 32 字节 */
    private static final String ENV_KEY = "SYNC_CRED_KEY";

    /** 密钥来源②的文件路径（可覆盖）；不配则用 {@link #DEFAULT_KEY_FILE} */
    private static final String ENV_KEY_FILE = "SYNC_CRED_KEY_FILE";

    /** 密钥文件默认位置：{@code ~/.ai-ready/sync-cred.key}（Java 与 Python 两侧同路径，逐字一致） */
    private static final String DEFAULT_KEY_FILE = ".ai-ready/sync-cred.key";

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

    /**
     * 解析密钥：环境变量 → 密钥文件 → 自动生成并写入文件。
     *
     * <p>三条路径的取舍见类注释。这里只强调一点：<b>自动生成时只创建、不覆盖</b>
     * （{@code CREATE_NEW}）—— 两个实例同时首次启动时，后到的那个必须读到先写入的那把，
     * 而不是各生成一把把对方的口令解废。</p>
     */
    private static SecretKeySpec loadKey() {
        String raw = System.getenv(ENV_KEY);
        if (raw != null && !raw.isBlank()) {
            return parseKey(raw.trim(), ENV_KEY);
        }
        Path file = keyFilePath();
        String fromFile = readKeyFile(file);
        if (fromFile != null) {
            return parseKey(fromFile, file.toString());
        }
        return parseKey(generateAndPersist(file), file.toString());
    }

    private static Path keyFilePath() {
        String override = System.getenv(ENV_KEY_FILE);
        if (override != null && !override.isBlank()) {
            return Paths.get(override.trim());
        }
        return Paths.get(System.getProperty("user.home"), DEFAULT_KEY_FILE);
    }

    private static String readKeyFile(Path file) {
        try {
            if (!Files.exists(file)) {
                return null;
            }
            String content = Files.readString(file, StandardCharsets.UTF_8).trim();
            return content.isEmpty() ? null : content;
        } catch (IOException e) {
            throw new IllegalStateException("读取外链同步口令密钥文件失败: " + file, e);
        }
    }

    private static String generateAndPersist(Path file) {
        byte[] key = new byte[KEY_BYTES];
        RANDOM.nextBytes(key);
        String encoded = Base64.getEncoder().encodeToString(key);
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, encoded, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (FileAlreadyExistsException e) {
            // 并发/重复启动：以先写入的那把为准（否则会把对方已加密的口令解不开）
            String existing = readKeyFile(file);
            if (existing != null) {
                return existing;
            }
            throw new IllegalStateException("密钥文件已存在但读不出内容: " + file, e);
        } catch (IOException e) {
            throw new IllegalStateException("写入外链同步口令密钥文件失败: " + file, e);
        }
        return encoded;
    }

    private static SecretKeySpec parseKey(String raw, String source) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(raw);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(source + " 不是合法的 base64", e);
        }
        if (bytes.length != KEY_BYTES) {
            throw new IllegalStateException(
                    source + " 必须是 base64 编码的 " + KEY_BYTES + " 字节（AES-256），实际 " + bytes.length + " 字节");
        }
        return new SecretKeySpec(bytes, "AES");
    }
}
