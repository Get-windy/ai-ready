package cn.aiedge.common.file;

import cn.aiedge.common.result.ApiResponse;
import cn.dev33.satoken.annotation.SaCheckLogin;
import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.errors.ErrorResponseException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

/**
 * 通用文件上传/访问（基础资料统一契约）
 *
 * <p>前端多个组件（证件信息 CertUploadList、附件上传 AttachmentUpload、商品附件、员工照片、
 * 银行账户图片等）统一调用 <code>POST /api/file/upload</code> 上传并读取返回的 <code>url</code>，
 * 本控制器为该契约的唯一实现：文件落盘到 <code>storage.local.base-path</code>（默认 ./uploads）下的
 * <code>file/{yyyy}/{MM}/{dd}/{uuid}.{ext}</code>，访问地址为 <code>/api/file/view/...</code>
 * （免登录，供 <code>&lt;img src&gt;</code> 直接引用，安全性依赖 uuid 路径不可猜测 + 路径穿越防护）。</p>
 *
 * <p>存储后端由 <code>storage.type</code> 决定：<code>local</code>（默认，单实例落盘）或
 * <code>minio</code>（S3 兼容对象存储，多实例共享）。MinIO 模式下写入对象键
 * <code>{path-prefix}file/{yyyy}/{MM}/{dd}/{uuid}.{ext}</code>，读取仍走本控制器代理，
 * 因此前端拿到的 <code>/api/file/view/...</code> 契约不变，也不会把桶暴露到公网。</p>
 *
 * <p>注意：与 <code>cn.aiedge.storage</code>（FileStorageService/FileStorageController）为不同用途，
 * 后者是带分片/多后端/元数据的完整存储模块，当前未纳入组件扫描（存在双实现注入歧义等未接线问题），
 * 本控制器不依赖它，避免为上传一个图片引入整套未验证链路。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/file")
@RequiredArgsConstructor
@Tag(name = "通用文件", description = "基础资料文件上传与访问（统一契约）")
public class FileUploadController {

    /** 与商品图片等模块共用同一存储根目录（local 模式） */
    @Value("${storage.local.base-path:./uploads}")
    private String basePath;

    /** 存储类型：local（默认）/ minio。dev 不配置时行为完全不变。 */
    @Value("${storage.type:local}")
    private String storageType;

    @Value("${storage.s3.endpoint:}")
    private String s3Endpoint;

    @Value("${storage.s3.access-key-id:}")
    private String s3AccessKeyId;

    @Value("${storage.s3.secret-access-key:}")
    private String s3SecretAccessKey;

    @Value("${storage.s3.bucket-name:}")
    private String s3BucketName;

    @Value("${storage.s3.region:us-east-1}")
    private String s3Region;

    @Value("${storage.s3.path-prefix:}")
    private String s3PathPrefix;

    private volatile MinioClient minioClient;
    private volatile boolean bucketEnsured;

    /** 业务子目录（与 erp_product_image 的 product-image 目录并列） */
    private static final String BIZ_DIR = "file";

    /** 单文件上限 20MB（spring.servlet.multipart.max-file-size 亦需 ≥ 此值） */
    private static final long MAX_FILE_SIZE = 20L * 1024 * 1024;

    private static final Set<String> ALLOWED_EXT = Set.of(
            "jpg", "jpeg", "png", "gif", "bmp", "webp",
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "zip", "rar", "mp4", "mp3");

    // 2026-09-30 起 svg 被列为禁止类型：SVG 是 XML，可内嵌 <script>，
    // 而 /api/file/view/** 免鉴权且以 image/svg+xml 内联回显 —— 上传即存储型 XSS。
    // 即便补了响应头，也不应把「可执行脚本的文档格式」当图片放行。
    private static final Set<String> DENIED_EXT = Set.of(
            "svg", "exe", "bat", "cmd", "sh", "js", "vbs", "php", "asp", "aspx", "jsp", "jspx", "html", "htm");

    /** 访问路径白名单形态：yyyy/MM/dd/{32位uuid}.{ext} */
    private static final Pattern SAFE_RELATIVE = Pattern.compile("^\\d{4}/\\d{2}/\\d{2}/[a-f0-9]{32}\\.[a-z0-9]{1,8}$");

    private static final Map<String, MediaType> MEDIA_TYPES = Map.ofEntries(
            Map.entry("jpg", MediaType.IMAGE_JPEG), Map.entry("jpeg", MediaType.IMAGE_JPEG),
            Map.entry("png", MediaType.IMAGE_PNG), Map.entry("gif", MediaType.IMAGE_GIF),
            Map.entry("bmp", MediaType.parseMediaType("image/bmp")),
            Map.entry("webp", MediaType.parseMediaType("image/webp")),
            Map.entry("pdf", MediaType.APPLICATION_PDF));

    @PostMapping("/upload")
    @SaCheckLogin
    @Operation(summary = "上传文件（返回可直接引用的 url）")
    public ResponseEntity<ApiResponse<Map<String, Object>>> upload(@RequestParam("file") MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("文件为空");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new IllegalArgumentException("文件大小超过限制（最大 20MB）");
        }
        String originalName = StringUtils.hasText(file.getOriginalFilename()) ? file.getOriginalFilename() : "file";
        String ext = extensionOf(originalName);
        if (!StringUtils.hasText(ext) || DENIED_EXT.contains(ext) || !ALLOWED_EXT.contains(ext)) {
            throw new IllegalArgumentException("不允许上传此类型的文件: " + (StringUtils.hasText(ext) ? ext : originalName));
        }

        String datePath = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy/MM/dd"));
        String fileName = UUID.randomUUID().toString().replace("-", "") + "." + ext;
        String relative = datePath + "/" + fileName;

        if (isMinio()) {
            uploadToObjectStorage(file, relative, ext);
        } else if (isLocal()) {
            Path target = resolve(relative);
            Files.createDirectories(target.getParent());
            file.transferTo(target.toFile());
        } else {
            // 不允许“配置了对象存储但仍静默写本地盘”——那会在多实例下继续 404
            throw new IllegalStateException("通用文件上传通道不支持 storage.type=" + storageType
                    + "（仅支持 local / minio）");
        }

        Map<String, Object> data = new HashMap<>();
        data.put("url", "/api/file/view/" + relative);
        data.put("fileId", fileName);
        data.put("name", originalName);
        data.put("size", file.getSize());
        data.put("type", file.getContentType());
        log.info("[file/upload] name={} size={} url=/api/file/view/{}", originalName, file.getSize(), relative);
        return ResponseEntity.ok(ApiResponse.ok(data));
    }

    @GetMapping("/view/**")
    @Operation(summary = "访问文件内容（免登录，供 <img> 直接引用）")
    public ResponseEntity<byte[]> view(@RequestParam(required = false) String unused,
                                       jakarta.servlet.http.HttpServletRequest request) throws IOException {
        String uri = request.getRequestURI();
        int idx = uri.indexOf("/api/file/view/");
        if (idx < 0) return ResponseEntity.badRequest().build();
        String relative = uri.substring(idx + "/api/file/view/".length());
        if (!SAFE_RELATIVE.matcher(relative).matches()) {
            return ResponseEntity.badRequest().build();
        }
        byte[] bytes;
        if (isMinio()) {
            bytes = readFromObjectStorage(relative);
            if (bytes == null) {
                // 切换存储后旧文件仍留在本地卷：先回退本地读，避免历史附件直接失效
                bytes = readLegacyLocal(relative);
            }
            if (bytes == null) {
                return ResponseEntity.notFound().build();
            }
        } else {
            Path path = resolve(relative);
            if (!Files.exists(path) || !Files.isRegularFile(path)) {
                return ResponseEntity.notFound().build();
            }
            bytes = Files.readAllBytes(path);
        }
        MediaType mediaType = MEDIA_TYPES.getOrDefault(extensionOf(relative), MediaType.APPLICATION_OCTET_STREAM);
        return ResponseEntity.ok()
                .contentType(mediaType)
                // 上传内容不可信：禁止浏览器 MIME 嗅探；并阻断被当作 HTML 直接打开时的同源脚本执行
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; sandbox")
                .cacheControl(CacheControl.maxAge(java.time.Duration.ofDays(365)).cachePublic())
                .body(bytes);
    }

    // ── 内部工具 ──

    private String extensionOf(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** 解析为存储根目录下的安全路径（防路径穿越） */
    private Path resolve(String relative) {
        Path base = Paths.get(basePath).toAbsolutePath().normalize();
        Path target = base.resolve(BIZ_DIR).resolve(relative).normalize();
        if (!target.startsWith(base)) {
            throw new IllegalArgumentException("非法文件路径: " + relative);
        }
        return target;
    }

    // ── 对象存储（MinIO / S3 兼容）──

    private boolean isLocal() {
        return "local".equalsIgnoreCase(storageType == null ? "" : storageType.trim());
    }

    private boolean isMinio() {
        return "minio".equalsIgnoreCase(storageType == null ? "" : storageType.trim());
    }

    /** 对象键：{path-prefix}file/yyyy/MM/dd/{uuid}.{ext} */
    private String objectKey(String relative) {
        String prefix = s3PathPrefix == null ? "" : s3PathPrefix.trim();
        while (prefix.startsWith("/")) {
            prefix = prefix.substring(1);
        }
        if (!prefix.isEmpty() && !prefix.endsWith("/")) {
            prefix = prefix + "/";
        }
        return prefix + BIZ_DIR + "/" + relative;
    }

    private MinioClient minio() {
        if (minioClient == null) {
            synchronized (this) {
                if (minioClient == null) {
                    if (!StringUtils.hasText(s3Endpoint) || !StringUtils.hasText(s3AccessKeyId)
                            || !StringUtils.hasText(s3SecretAccessKey) || !StringUtils.hasText(s3BucketName)) {
                        throw new IllegalStateException("storage.type=minio 但 S3 配置不全：需要 endpoint / "
                                + "access-key-id / secret-access-key / bucket-name");
                    }
                    minioClient = MinioClient.builder()
                            .endpoint(s3Endpoint)
                            .credentials(s3AccessKeyId, s3SecretAccessKey)
                            .region(StringUtils.hasText(s3Region) ? s3Region : "us-east-1")
                            .build();
                }
            }
        }
        return minioClient;
    }

    /**
     * 幂等 ensure bucket。首次上传时若 MinIO 尚未就绪，最多重试约 30 秒；
     * 仍失败则抛错（让请求失败），不返回 success 假象。
     */
    private void ensureBucket() {
        if (bucketEnsured) {
            return;
        }
        synchronized (this) {
            if (bucketEnsured) {
                return;
            }
            MinioClient client = minio();
            Exception last = null;
            for (int attempt = 1; attempt <= 10; attempt++) {
                try {
                    if (!client.bucketExists(BucketExistsArgs.builder().bucket(s3BucketName).build())) {
                        client.makeBucket(MakeBucketArgs.builder().bucket(s3BucketName).build());
                        log.info("[file/minio] bucket 创建成功: {}", s3BucketName);
                    }
                    bucketEnsured = true;
                    return;
                } catch (Exception e) {
                    last = e;
                    log.warn("[file/minio] bucket 检查失败（{}/10）: {}", attempt, e.getMessage());
                    try {
                        Thread.sleep(3000L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            throw new IllegalStateException("文件存储不可用：MinIO bucket 初始化失败 " + s3BucketName, last);
        }
    }

    private void uploadToObjectStorage(MultipartFile file, String relative, String ext) throws IOException {
        ensureBucket();
        String key = objectKey(relative);
        String contentType = StringUtils.hasText(file.getContentType())
                ? file.getContentType()
                : MEDIA_TYPES.getOrDefault(ext, MediaType.APPLICATION_OCTET_STREAM).toString();
        try (InputStream in = file.getInputStream()) {
            minio().putObject(PutObjectArgs.builder()
                    .bucket(s3BucketName)
                    .object(key)
                    .stream(in, file.getSize(), -1)
                    .contentType(contentType)
                    .build());
        } catch (Exception e) {
            throw new IOException("上传到对象存储失败: " + e.getMessage(), e);
        }
    }

    /** 返回 null 表示对象不存在；其余异常向上抛，避免把故障伪装成 404。 */
    private byte[] readFromObjectStorage(String relative) throws IOException {
        ensureBucket();
        String key = objectKey(relative);
        try (InputStream in = minio().getObject(GetObjectArgs.builder()
                .bucket(s3BucketName)
                .object(key)
                .build())) {
            return in.readAllBytes();
        } catch (ErrorResponseException e) {
            String code = e.errorResponse() == null ? null : e.errorResponse().code();
            if ("NoSuchKey".equals(code) || "NoSuchObject".equals(code) || "NotFound".equals(code)) {
                return null;
            }
            throw new IOException("读取对象存储失败: " + e.getMessage(), e);
        } catch (Exception e) {
            throw new IOException("读取对象存储失败: " + e.getMessage(), e);
        }
    }

    /** 切换存储前的历史文件回退：仅本地存在时返回内容。 */
    private byte[] readLegacyLocal(String relative) throws IOException {
        Path path = resolve(relative);
        if (!Files.exists(path) || !Files.isRegularFile(path)) {
            return null;
        }
        return Files.readAllBytes(path);
    }
}
