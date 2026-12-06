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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * 外链同步口令（{@code sync_data_source.source_password}）的字段级加密，AES-256-GCM。
 *
 * <p>这列注释一直写着「加密存储」，但改造前全链路没有任何加解密 —— 租户交给我们的是
 * 旧系统的账号口令，明文落库是真实合规风险。本类补上写侧的加密。</p>
 *
 * <p><b>与引擎逐字互认</b>：密文有两代格式，与同步引擎的 {@code core/crypto.py} 是同一份口径：</p>
 * <ul>
 *   <li>v1：{@code enc:v1:} + base64(iv(12 字节) || 密文 || tag(16 字节)) —— 历史格式，无 keyId；</li>
 *   <li>v2：{@code enc:v2:<keyId>:} + base64(iv || 密文 || tag) —— <b>现行写侧格式</b>，带密钥指纹。</li>
 * </ul>
 * <p>写密文的是 Java（保存配置），解密文的是 Python（引擎拿口令登录旧系统）——
 * 任一侧改格式都会让引擎登录失败。</p>
 *
 * <p><b>keyId</b> = {@code SHA-256(当前密钥的原始 base64 字符串的 UTF-8 字节)} 的十六进制<b>前 8 位</b>。
 * 刻意对「原始 base64 字符串」而非解码后的 32 字节做指纹，与 Python 侧 {@code crypto.key_id()} 一致。</p>
 *
 * <p><b>为什么要有密钥环</b>：容器重建曾导致密钥文件丢失，于是所有密文一起解不开、只能全量重录。
 * 现在旧钥可通过 {@code SYNC_CRED_KEY_OLD}（逗号分隔多把）并存，仅用于解密；新密文一律写 v2 带 keyId，
 * 换钥时不必把存量口令全部重新录入。</p>
 *
 * <p><b>密钥从哪来（2026-10-15 起不再"没配就明文"）</b>：依次尝试
 * ① 环境变量 {@code SYNC_CRED_KEY}；② 密钥文件（{@code SYNC_CRED_KEY_FILE} 指定路径，
 * 默认 {@code ~/.ai-ready/sync-cred.key}）；③ <b>都没有就自动生成一把并写入该文件</b>。
 * Java 与 Python 读<b>同一个文件</b>，所以两端密钥天然一致，不会出现"只开一半的加密"。</p>
 *
 * <p><b>但密钥配错不放过</b>：密钥存在却不是合法 base64 / 不是 32 字节时直接抛错，
 * 不回落明文 —— 那会让运维以为"已经加密了"而实际是明文，比报错危险得多（fail closed）。</p>
 *
 * <p>存量明文（无 {@code enc:v1:} / {@code enc:v2:} 前缀）一律原样通过，因此不需要数据迁移。</p>
 */
public final class SyncCredCipher {

    /** v1 密文前缀（无 keyId 的历史格式）；保留它只为解密存量密文 */
    public static final String PREFIX = "enc:v1:";

    /** v2 密文前缀，后面紧跟 keyId 与一个冒号：{@code enc:v2:<keyId>:<base64>} */
    public static final String PREFIX_V2 = "enc:v2:";

    /** 密钥来源①：环境变量，内容是 base64 编码的 32 字节（当前钥） */
    private static final String ENV_KEY = "SYNC_CRED_KEY";

    /** 旧钥：逗号分隔多把，仅用于解密（轮换期的过渡钥） */
    private static final String ENV_KEY_OLD = "SYNC_CRED_KEY_OLD";

    /** 密钥来源②的文件路径（可覆盖）；不配则用 {@link #DEFAULT_KEY_FILE} */
    private static final String ENV_KEY_FILE = "SYNC_CRED_KEY_FILE";

    /** 密钥文件默认位置：{@code ~/.ai-ready/sync-cred.key}（Java 与 Python 两侧同路径，逐字一致） */
    private static final String DEFAULT_KEY_FILE = ".ai-ready/sync-cred.key";

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int KEY_BYTES = 32;

    /** keyId 取 SHA-256 十六进制的前 8 位（32 bit），与 Python 侧一致 */
    private static final int KEY_ID_HEX_LEN = 8;

    private static final SecureRandom RANDOM = new SecureRandom();

    /** 密钥只解析一次：环境变量在 JVM 生命周期内不会变 */
    private static volatile boolean keyLoaded = false;
    private static volatile KeyEntry cachedKey;
    private static volatile List<KeyEntry> cachedOldKeys = List.of();

    private SyncCredCipher() {
    }

    /** 是否已加密（v1 或 v2 前缀）。没有前缀的一律当存量明文。 */
    public static boolean isEncrypted(String value) {
        return value != null && (value.startsWith(PREFIX) || value.startsWith(PREFIX_V2));
    }

    /** 是否是带 keyId 的 v2 密文。 */
    public static boolean isEncryptedV2(String value) {
        return value != null && value.startsWith(PREFIX_V2);
    }

    /** 是否已配置加密密钥（供运维/测试判断当前处于加密态还是明文态） */
    public static boolean isKeyConfigured() {
        return key() != null;
    }

    /**
     * 当前钥的 keyId（{@code SHA-256(原始 base64).hex 前 8 位}）。密钥不可用时返回 {@code null}。
     *
     * <p>供运维核对「库里密文的 keyId 是不是现在这把钥」，与 Python 侧 {@code crypto.key_id()} 同算法。</p>
     */
    public static String currentKeyId() {
        KeyEntry entry = key();
        return entry == null ? null : entry.keyId;
    }

    /**
     * 按指定原始密钥串算 keyId：{@code SHA-256(原始 base64 字符串的 UTF-8 字节)} 的十六进制前 8 位。
     *
     * <p><b>必须与 Python 侧 {@code crypto.key_id(raw)} 逐字一致</b>：输入是密钥的原始 base64 文本
     * （而非解码后的 32 字节），所以任何文本层面的差异都会体现为不同的指纹。</p>
     */
    public static String keyIdOf(String rawKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(rawKey.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                // 小写十六进制，与 Python hashlib.hexdigest() 一致
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.substring(0, KEY_ID_HEX_LEN);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 必备算法，理论上不可达
            throw new IllegalStateException("JVM 不支持 SHA-256，无法计算口令密钥指纹", e);
        }
    }

    /**
     * 加密，<b>一律写 v2</b>：{@code enc:v2:<keyId>:<base64(iv||ct||tag)>}，keyId 取当前钥。
     *
     * <p>入参为空或已是密文（v1/v2）时原样返回 —— 调用方无需判断开关，重复保存也不会二次加密。</p>
     */
    public static String encrypt(String plain) {
        if (plain == null || plain.isEmpty() || isEncrypted(plain)) {
            return plain;
        }
        KeyEntry entry = key();
        if (entry == null) {
            return plain;
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, entry.key, new GCMParameterSpec(TAG_BITS, iv));
            // Java 的 GCM 输出天然是「密文 || tag」，正是引擎 AESGCM 期望的拼接方式
            byte[] sealed = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] envelope = new byte[iv.length + sealed.length];
            System.arraycopy(iv, 0, envelope, 0, iv.length);
            System.arraycopy(sealed, 0, envelope, iv.length, sealed.length);
            return PREFIX_V2 + entry.keyId + ":" + Base64.getEncoder().encodeToString(envelope);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("外链同步口令加密失败", e);
        }
    }

    /**
     * 解密。分支与 Python 侧 {@code crypto.decrypt()} 完全对称：
     *
     * <ul>
     *   <li>无前缀（存量明文）→ 原样返回；</li>
     *   <li>{@code enc:v2:<keyId>:} → <b>只</b>用密钥环里 keyId 精确匹配的那把钥，找不到直接报错。
     *       刻意不"挨个试别的钥"：试出来的结果无法说明密文与密钥的对应关系，keyId 就是为消除这种含糊；</li>
     *   <li>{@code enc:v1:} → 依次用当前钥、旧钥尝试（v1 没有 keyId，只能靠试），全失败才报错。</li>
     * </ul>
     *
     * <p>任何情况下都<b>不静默降级为明文</b> —— 否则会把密文当口令送去登录，报出来的是"账号密码错误"，
     * 与真实原因（密钥不对）八竿子打不着。</p>
     */
    public static String decrypt(String value) {
        if (!isEncrypted(value)) {
            return value;
        }
        if (isEncryptedV2(value)) {
            return decryptV2(value);
        }
        return decryptV1(value);
    }

    /** {@code enc:v2:<8 位十六进制>:<base64>} —— 按 keyId 精确选钥。 */
    private static String decryptV2(String value) {
        String rest = value.substring(PREFIX_V2.length());
        int sep = rest.indexOf(':');
        if (sep < 0) {
            throw new IllegalStateException("外链同步口令密文格式非法：enc:v2: 后面缺少 keyId 分隔符");
        }
        String wantId = rest.substring(0, sep);
        String body = rest.substring(sep + 1);
        if (wantId.isEmpty()) {
            throw new IllegalStateException("外链同步口令密文格式非法：keyId 为空");
        }

        for (KeyEntry entry : keyRing()) {
            if (wantId.equals(entry.keyId)) {
                return doDecrypt(entry.key, body);
            }
        }
        KeyEntry current = key();
        throw new IllegalStateException(
                "外链同步口令密文的 keyId=" + wantId + " 不在密钥环中"
                        + "（已检查当前钥与 " + ENV_KEY_OLD + " 中的旧钥，当前钥 keyId="
                        + (current == null ? "<不可用>" : current.keyId) + "），无法解密");
    }

    /** {@code enc:v1:} + base64（无 keyId）—— 按「当前钥 → 旧钥」顺序尝试。 */
    private static String decryptV1(String value) {
        String body = value.substring(PREFIX.length());
        List<KeyEntry> ring = keyRing();
        if (ring.isEmpty()) {
            throw new IllegalStateException(
                    "口令是加密存储的（" + PREFIX + "），但 " + ENV_KEY + " 与 " + ENV_KEY_OLD
                            + " 均未配置，无法解密");
        }
        RuntimeException last = null;
        for (KeyEntry entry : ring) {
            try {
                return doDecrypt(entry.key, body);
            } catch (RuntimeException e) {
                last = e;
            }
        }
        throw new IllegalStateException(
                "外链同步口令解密失败：当前钥与 " + ENV_KEY_OLD + " 中的所有旧钥均无法解开该 v1 密文"
                        + (last == null ? "" : "（" + last.getMessage() + "）"), last);
    }

    /** 用指定钥解信封；失败抛 {@link IllegalStateException}（保留原始异常原因）。 */
    private static String doDecrypt(SecretKeySpec key, String envelopeB64) {
        try {
            byte[] envelope = Base64.getDecoder().decode(envelopeB64);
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

    /** 密钥环：当前钥 + 旧钥（顺序与 Python 侧一致）。 */
    private static List<KeyEntry> keyRing() {
        List<KeyEntry> ring = new ArrayList<>();
        KeyEntry current = key();
        if (current != null) {
            ring.add(current);
        }
        ring.addAll(oldKeys());
        return ring;
    }

    private static KeyEntry key() {
        if (!keyLoaded) {
            synchronized (SyncCredCipher.class) {
                if (!keyLoaded) {
                    // 当前钥与旧钥在同一把锁里一次性解析，避免读到半初始化状态
                    cachedKey = loadKey();
                    cachedOldKeys = parseOldKeys();
                    keyLoaded = true;
                }
            }
        }
        return cachedKey;
    }

    /** 旧钥列表：{@code SYNC_CRED_KEY_OLD} 逗号分隔，仅用于解密；非法钥直接抛错（fail closed）。 */
    private static List<KeyEntry> oldKeys() {
        key(); // 触发一次性加载（当前钥与旧钥在同一把锁里一起解析）
        return cachedOldKeys;
    }

    private static List<KeyEntry> parseOldKeys() {
        String raw = System.getenv(ENV_KEY_OLD);
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<KeyEntry> list = new ArrayList<>();
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                list.add(new KeyEntry(keyIdOf(trimmed), parseKey(trimmed, ENV_KEY_OLD)));
            }
        }
        return List.copyOf(list); // 不可变，避免外部改动缓存
    }

    /**
     * 解析当前钥：环境变量 → 密钥文件 → 自动生成并写入文件。
     *
     * <p>三条路径的取舍见类注释。这里只强调一点：<b>自动生成时只创建、不覆盖</b>
     * （{@code CREATE_NEW}）—— 两个实例同时首次启动时，后到的那个必须读到先写入的那把，
     * 而不是各生成一把把对方的口令解废。</p>
     */
    private static KeyEntry loadKey() {
        String raw = System.getenv(ENV_KEY);
        if (raw != null && !raw.isBlank()) {
            String trimmed = raw.trim();
            return new KeyEntry(keyIdOf(trimmed), parseKey(trimmed, ENV_KEY));
        }
        Path file = keyFilePath();
        String fromFile = readKeyFile(file);
        if (fromFile != null) {
            return new KeyEntry(keyIdOf(fromFile), parseKey(fromFile, file.toString()));
        }
        String generated = generateAndPersist(file);
        return new KeyEntry(keyIdOf(generated), parseKey(generated, file.toString()));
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

    /** 密钥环中的一项：原始 base64 串算出的指纹 + 可用密钥。 */
    private static final class KeyEntry {
        private final String keyId;
        private final SecretKeySpec key;

        private KeyEntry(String keyId, SecretKeySpec key) {
            this.keyId = keyId;
            this.key = key;
        }
    }
}
