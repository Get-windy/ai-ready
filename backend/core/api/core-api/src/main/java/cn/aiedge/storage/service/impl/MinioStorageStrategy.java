package cn.aiedge.storage.service.impl;

import cn.aiedge.storage.config.StorageProperties;
import cn.aiedge.storage.model.FileInfo;
import cn.aiedge.storage.service.StorageStrategy;
import io.minio.*;
import io.minio.http.Method;
import io.minio.messages.DeleteObject;
import io.minio.messages.DeleteError;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * MinIO存储策略
 * 兼容S3协议的开源对象存储
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "storage", name = "type", havingValue = "minio")
public class MinioStorageStrategy implements StorageStrategy {

    private final StorageProperties.S3Config config;
    private MinioClient minioClient;
    /**
     * 专门用于生成预签名 URL 的客户端：签名与 Host 绑定，
     * 若浏览器访问的是对外域名，必须用对外 endpoint 重新签名，否则链接不可用。
     */
    private MinioClient presignClient;

    public MinioStorageStrategy(StorageProperties properties) {
        this.config = properties.getS3();
        init();
    }

    private void init() {
        // type=minio 即代表启用，不再依赖 s3.enabled —— 否则漏配一个布尔值就会
        // 得到一个 client 为 null 的“空策略”，上传时抛 NPE，属于静默配置陷阱。
        if (!StringUtils.hasText(config.getEndpoint())) {
            throw new IllegalStateException("storage.type=minio 但 storage.s3.endpoint 未配置");
        }
        if (!StringUtils.hasText(config.getAccessKeyId()) || !StringUtils.hasText(config.getSecretAccessKey())) {
            throw new IllegalStateException("storage.type=minio 但 storage.s3.access-key-id / secret-access-key 未配置");
        }
        if (!StringUtils.hasText(config.getBucketName())) {
            throw new IllegalStateException("storage.type=minio 但 storage.s3.bucket-name 未配置");
        }

        this.minioClient = buildClient(config.getEndpoint());
        this.presignClient = StringUtils.hasText(config.getPublicEndpoint())
            ? buildClient(config.getPublicEndpoint())
            : this.minioClient;

        ensureBucket();

        log.info("MinIO客户端初始化成功: endpoint={}, publicEndpoint={}, bucket={}, pathPrefix={}",
            config.getEndpoint(), getPublicEndpoint(), config.getBucketName(), config.getPathPrefix());
    }

    private MinioClient buildClient(String endpoint) {
        return MinioClient.builder()
            .endpoint(endpoint)
            .credentials(config.getAccessKeyId(), config.getSecretAccessKey())
            .region(StringUtils.hasText(config.getRegion()) ? config.getRegion() : "us-east-1")
            .build();
    }

    /**
     * 启动时确保 bucket 存在。
     *
     * <p>失败不再像旧实现那样只打日志后继续（那会让应用“正常启动”、上传时才报错），
     * 而是重试一段时间后抛异常，让容器编排的 restart/健康检查接管；配合 compose 的
     * depends_on: minio(healthy)，正常路径首次即可成功。</p>
     */
    private void ensureBucket() {
        int maxAttempts = 20;
        Exception last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                if (!minioClient.bucketExists(BucketExistsArgs.builder()
                        .bucket(config.getBucketName())
                        .build())) {
                    minioClient.makeBucket(MakeBucketArgs.builder()
                        .bucket(config.getBucketName())
                        .build());
                    log.info("MinIO bucket 创建成功: {}", config.getBucketName());
                }
                return;
            } catch (Exception e) {
                last = e;
                log.warn("检查/创建 MinIO bucket 失败（{}/{}）: {}", attempt, maxAttempts, e.getMessage());
                try {
                    Thread.sleep(3000L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw new IllegalStateException("MinIO bucket 初始化失败: " + config.getBucketName(), last);
    }

    private String getPublicEndpoint() {
        String endpoint = StringUtils.hasText(config.getPublicEndpoint())
            ? config.getPublicEndpoint() : config.getEndpoint();
        return endpoint.endsWith("/") ? endpoint.substring(0, endpoint.length() - 1) : endpoint;
    }

    /**
     * pathPrefix 只在“写入时”拼接；返回的 filePath 是包含前缀的完整对象键，
     * 后续 download/delete/exists 等方法直接按完整键使用，避免重复加前缀。
     */
    private String normalizePrefix() {
        String prefix = config.getPathPrefix() == null ? "" : config.getPathPrefix().trim();
        while (prefix.startsWith("/")) {
            prefix = prefix.substring(1);
        }
        if (!prefix.isEmpty() && !prefix.endsWith("/")) {
            prefix = prefix + "/";
        }
        return prefix;
    }

    private String objectKeyForWrite(String logicalPath) {
        String normalized = logicalPath == null ? "" : logicalPath;
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return normalizePrefix() + normalized;
    }

    @Override
    public String getType() {
        return "minio";
    }

    @Override
    public FileInfo upload(InputStream inputStream, String fileName, String contentType) throws Exception {
        String filePath = generateFilePath(fileName);
        return upload(inputStream, filePath, fileName, contentType);
    }

    @Override
    public FileInfo upload(InputStream inputStream, String filePath, String fileName, String contentType) throws Exception {
        String fullPath = objectKeyForWrite(filePath);

        // 不能使用 inputStream.available() 当作对象大小：对网络流/包装流它会返回
        // 0 或“当前可读字节数”，导致对象被截断或上传失败。传 -1 + 分片大小由 SDK 流式处理。
        ObjectWriteResponse response = minioClient.putObject(
            PutObjectArgs.builder()
                .bucket(config.getBucketName())
                .object(fullPath)
                .stream(inputStream, -1, 10L * 1024 * 1024)
                .contentType(contentType)
                .build()
        );
        
        log.debug("MinIO上传成功: path={}, etag={}", fullPath, response.etag());
        
        // 获取文件大小
        StatObjectResponse stat = minioClient.statObject(
            StatObjectArgs.builder()
                .bucket(config.getBucketName())
                .object(fullPath)
                .build()
        );
        
        return FileInfo.builder()
            .fileName(fileName)
            .filePath(fullPath)
            .fileSize(stat.size())
            .fileType(contentType)
            .fileMd5(response.etag())
            .storageType("minio")
            .build();
    }

    @Override
    public InputStream download(String filePath) throws Exception {
        return minioClient.getObject(
            GetObjectArgs.builder()
                .bucket(config.getBucketName())
                .object(filePath)
                .build()
        );
    }

    @Override
    public boolean delete(String filePath) throws Exception {
        minioClient.removeObject(
            RemoveObjectArgs.builder()
                .bucket(config.getBucketName())
                .object(filePath)
                .build()
        );
        log.debug("MinIO删除成功: path={}", filePath);
        return true;
    }

    @Override
    public int deleteBatch(List<String> filePaths) throws Exception {
        List<DeleteObject> objects = filePaths.stream()
            .map(DeleteObject::new)
            .toList();
        
        Iterable<Result<DeleteError>> results = minioClient.removeObjects(
            RemoveObjectsArgs.builder()
                .bucket(config.getBucketName())
                .objects(objects)
                .build()
        );
        
        int count = 0;
        for (Result<DeleteError> result : results) {
            DeleteError error = result.get();
            if (error == null) {
                count++;
            } else {
                log.warn("MinIO删除失败: {}", error.message());
            }
        }
        return count;
    }

    @Override
    public String getAccessUrl(String filePath, int expireSeconds) {
        try {
            // S3 预签名上限 7 天，越界会直接抛错；这里收敛到安全区间。
            int expiry = Math.max(1, Math.min(expireSeconds, 7 * 24 * 3600));
            return presignClient.getPresignedObjectUrl(
                GetPresignedObjectUrlArgs.builder()
                    .method(Method.GET)
                    .bucket(config.getBucketName())
                    .object(filePath)
                    .expiry(expiry, TimeUnit.SECONDS)
                    .build()
            );
        } catch (Exception e) {
            log.error("获取MinIO预签名URL失败", e);
            return null;
        }
    }

    @Override
    public String getPermanentUrl(String filePath) {
        // 使用对外 endpoint（未配置则回落到内部 endpoint），并做 URL 编码，
        // 避免文件名含中文/空格时返回一个浏览器打不开的地址；不涉及任何凭据。
        return getPublicEndpoint() + "/" + encodePath(config.getBucketName())
            + "/" + encodePath(filePath);
    }

    private String encodePath(String path) {
        if (!StringUtils.hasText(path)) {
            return "";
        }
        String[] segments = path.split("/", -1);
        StringBuilder sb = new StringBuilder(path.length() + 16);
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(URLEncoder.encode(segments[i], StandardCharsets.UTF_8).replace("+", "%20"));
        }
        return sb.toString();
    }

    @Override
    public boolean exists(String filePath) {
        try {
            minioClient.statObject(
                StatObjectArgs.builder()
                    .bucket(config.getBucketName())
                    .object(filePath)
                    .build()
            );
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public long getFileSize(String filePath) {
        try {
            StatObjectResponse stat = minioClient.statObject(
                StatObjectArgs.builder()
                    .bucket(config.getBucketName())
                    .object(filePath)
                    .build()
            );
            return stat.size();
        } catch (Exception e) {
            return -1;
        }
    }

    @Override
    public boolean copy(String sourcePath, String targetPath) throws Exception {
        // sourcePath 来自已存储记录（含前缀的完整键）；targetPath 是新的逻辑路径，需要补前缀
        minioClient.copyObject(
            CopyObjectArgs.builder()
                .bucket(config.getBucketName())
                .object(objectKeyForWrite(targetPath))
                .source(
                    CopySource.builder()
                        .bucket(config.getBucketName())
                        .object(sourcePath)
                        .build()
                )
                .build()
        );
        return true;
    }

    @Override
    public boolean move(String sourcePath, String targetPath) throws Exception {
        copy(sourcePath, targetPath);
        delete(sourcePath);
        return true;
    }

    private String generateFilePath(String fileName) {
        String ext = getFileExtension(fileName);
        String uuid = UUID.randomUUID().toString().replace("-", "");
        Date now = new Date();
        String datePath = String.format("%tY/%tm/%td/", now, now, now);
        return datePath + uuid + (ext.isEmpty() ? "" : "." + ext);
    }

    private String getFileExtension(String fileName) {
        if (fileName == null) return "";
        int dotIndex = fileName.lastIndexOf('.');
        return dotIndex > 0 ? fileName.substring(dotIndex + 1) : "";
    }
}
