package cn.aiedge.storage.controller;

import cn.aiedge.base.security.SecurityContext;
import cn.aiedge.platform.model.StorageConfig;
import cn.aiedge.platform.service.StorageConfigService;
import cn.aiedge.storage.config.StorageProperties;
import cn.aiedge.storage.service.StorageStrategy;
import cn.dev33.satoken.stp.StpUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Pattern;

/**
 * 文件访问控制器（带租户隔离校验）
 *
 * 替代原来的静态资源映射，对 /files/** 请求进行：
 * 1. 租户隔离（URL 中的 tenantId 必须匹配）
 * 2. 路径穿越防护（禁止 ../ 等攻击）
 *
 * URL 格式：/files/{tenantId}/{bizType}/{yyyy/MM/dd}/{fileName}
 *
 * <p><b>路径语义（2026 修 P0 后的最终口径，改代码前必读）</b></p>
 * <ol>
 *   <li><b>URL 第一层必须是纯数字租户ID</b>，否则 400 —— 不再"解析失败就按 null 处理"。</li>
 *   <li><b>已登录</b>：会话租户必须等于 URL 租户，不一致 403；已登录但取不到会话租户同样 403（fail-closed）。</li>
 *   <li><b>未登录</b>（&lt;img&gt; / 打印预览无 Cookie，现状保留）：可读，但**只在 URL 声明的那个租户目录内**解析，
 *       既不放行跨租户，也绝不回落到全局/公共根目录。</li>
 *   <li><b>本地存储定位</b>（见 {@link #locateLocalFile}）：
 *     <ul>
 *       <li>租户在 {@code sys_storage_config.local_path} 配了自己的目录 → 该目录是**租户根**，
 *           直接 {@code localPath + 去掉租户段的相对路径}，不再重复拼 tenantId；</li>
 *       <li>没配 → {@code storage.local.base-path} 是**全局根**，先拼 {@code basePath/tenantId} 得到租户根，
 *           再拼相对路径（{@code ProductImageStorageService} 与 {@code LocalFileStorageService} 的落盘同口径）。</li>
 *     </ul>
 *     无论走哪一支，{@code normalize()} 之后都必须严格落在租户根之下，否则 400。</li>
 * </ol>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class FileAccessController {

    /** 租户目录段只允许纯数字（防止 "../x"、"foo" 之类被当作租户目录） */
    private static final Pattern TENANT_DIR_PATTERN = Pattern.compile("^\\d{1,19}$");

    /** 对象存储 key 的第二段（业务目录）只允许字母/数字/下划线/中划线，不含点号 */
    private static final Pattern OJECT_KEY_BIZ_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    private final StorageProperties storageProperties;
    private final SecurityContext securityContext;
    private final StorageConfigService storageConfigService;
    private final ObjectProvider<StorageStrategy> storageStrategyProvider;

    @Value("${storage.type:local}")
    private String storageType;

    private boolean isLocalStorage() {
        return "local".equalsIgnoreCase(storageType == null ? "" : storageType.trim());
    }

    /**
     * 获取租户级的存储根目录（优先从 DB 读取该租户的配置）。
     *
     * <p><b>只认 URL 显式声明的租户</b>（{@code urlTenantId}，已由调用方校验为纯数字且与会话租户一致）。
     * 不再回落到会话租户、也不在取不到配置时回落到全局 {@code storage.local.base-path}
     * —— 那正是本接口原先的 fail-open：未登录请求 / 非数字租户段会落到公共根目录，
     * 可读到不属于任何租户的文件。</p>
     *
     * @param urlTenantId 从 URL 路径第一层解析出的租户ID（非空）
     * @return 该租户的存储根目录；取不到时返回 {@code null}（调用方按 404 处理）
     */
    private String getBasePath(Long urlTenantId) {
        try {
            StorageConfig dbConfig = storageConfigService.getConfig(urlTenantId);
            if (dbConfig != null && dbConfig.getLocalPath() != null && !dbConfig.getLocalPath().isEmpty()) {
                return dbConfig.getLocalPath();
            }
        } catch (Exception e) {
            log.warn("[getBasePath] 从DB读取存储路径失败: tenantId={}, err={}", urlTenantId, e.getMessage());
        }
        return null;
    }

    /**
     * 文件访问（预览/内联）
     * URL 格式：/files/{tenantId}/{bizType}/{yyyy/MM/dd}/{fileName}
     */
    @GetMapping("/files/**")
    public ResponseEntity<byte[]> accessFile(HttpServletRequest request) {
        String fullPath = extractPath(request, "/files/");
        if (fullPath == null) return ResponseEntity.badRequest().build();
        return serveFile(fullPath, false);
    }

    private String extractPath(HttpServletRequest request, String prefix) {
        String uri = request.getRequestURI();
        int idx = uri.indexOf(prefix);
        if (idx < 0) return null;
        return uri.substring(idx + prefix.length());
    }

    private ResponseEntity<byte[]> serveFile(String path, boolean asAttachment) {
        try {
            // 1. 路径穿越防护
            if (isUnsafePath(path)) {
                return ResponseEntity.badRequest().build();
            }

            // 2. 解析租户ID（URL 路径第一层）。
            //    fail-closed 改造（P0）：解析失败**直接 400**，不再空 catch 吞掉。
            //    旧实现吞掉解析失败 ⇒ urlTenantId=null ⇒ getBasePath(null) 回落到公共根目录，
            //    游客可读不属于任何租户的文件。
            String tenantDir = path.contains("/") ? path.substring(0, path.indexOf('/')) : path;
            if (!TENANT_DIR_PATTERN.matcher(tenantDir).matches()) {
                log.warn("拒绝非数字租户段的文件访问: tenantDir={}, path={}", tenantDir, path);
                return ResponseEntity.badRequest().build();
            }
            Long urlTenantId = Long.parseLong(tenantDir);
            // 路径第一层之后的部分；path 只有租户段（没有文件段）时视为非法
            String relativePath = path.substring(tenantDir.length() + 1);
            if (relativePath.isEmpty()) {
                return ResponseEntity.badRequest().build();
            }

            // 3. 租户隔离校验
            //    · 已登录：会话租户必须 == URL 租户，不一致 403（不再"取不到会话租户就放行"）。
            //    · 未登录：允许访问（<img>/打印预览无 Cookie），但下面的定位**只**在该 URL 声明的
            //      租户目录内解析，绝不回落到全局根目录 —— 未登录不能越出「URL 里那个租户」。
            boolean loggedIn = false;
            try {
                loggedIn = StpUtil.isLogin();
            } catch (Exception ignored) {
                // 无请求上下文等场景一律按未登录处理（仍受下面的租户目录约束）
            }
            if (loggedIn) {
                Long currentTenantId = securityContext.getCurrentTenantId();
                if (currentTenantId == null) {
                    // 已登录却拿不到会话租户（登录入口漏写 session.tenantId）⇒ fail-closed
                    log.warn("已登录但无租户上下文，拒绝文件访问: path={}", path);
                    return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
                }
                if (!urlTenantId.equals(currentTenantId)) {
                    log.warn("租户越权访问：当前租户={}, 请求路径租户={}, path={}",
                            currentTenantId, urlTenantId, path);
                    return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
                }
            }

            // 3.5 对象存储模式：文件不在本地磁盘，拼本地路径必然 404。
            //     改为返回对象存储的可访问地址（预签名，默认 15 分钟，不含任何 secret）。
            if (!isLocalStorage()) {
                return serveFromObjectStorage(path);
            }

            // 4. 定位文件
            Path filePath = locateLocalFile(urlTenantId, tenantDir, relativePath);
            if (filePath == null) {
                return ResponseEntity.badRequest().build();
            }
            if (!Files.exists(filePath) || !Files.isRegularFile(filePath)) {
                return ResponseEntity.notFound().build();
            }

            // 5. 读取文件内容
            byte[] content = Files.readAllBytes(filePath);

            // 6. 探测真实 Content-Type（优先用文件魔数，回退到文件名猜测）
            String contentType = probeContentType(filePath, relativePath);

            // 7. 构建响应
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.parseMediaType(contentType));
            headers.setContentLength(content.length);
            headers.setCacheControl("max-age=86400, private");

            if (asAttachment) {
                String filename = filePath.getFileName().toString();
                String encoded = URLEncoder.encode(relativePath.contains("/")
                        ? relativePath.substring(relativePath.lastIndexOf('/') + 1)
                        : filename, StandardCharsets.UTF_8);
                headers.setContentDispositionFormData("attachment", encoded);
            }

            return ResponseEntity.ok().headers(headers).body(content);

        } catch (IOException e) {
            log.error("文件访问失败: {}", path, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    /**
     * 把 URL 里的相对路径解析为磁盘文件（路径语义见类注释「路径语义」一节）。
     *
     * @return 位于租户根之下、已 normalize 的路径；无法安全定位时返回 {@code null}
     */
    private Path locateLocalFile(Long urlTenantId, String tenantDir, String relativePath) {
        Path tenantRoot;
        Path candidate;
        String tenantBasePath = getBasePath(urlTenantId);
        if (tenantBasePath != null) {
            // ① 租户在 DB 里配了自己的存储目录 ⇒ localPath 是**租户根**（与
            //    StorageConfigServiceImpl#testLocal 的写入探测同口径），URL 里的 tenantDir 不再重复拼。
            tenantRoot = Paths.get(tenantBasePath).toAbsolutePath().normalize();
            candidate = tenantRoot.resolve(relativePath).normalize();
        } else {
            // ② 未配目录 ⇒ storage.local.base-path 是**全局根**，其上按 tenantId 分租户目录
            //    （商品图 product-image/{tenantId}/、LocalFileStorageService 等落盘同口径），
            //    所以必须把 tenantDir 拼回去，否则会定位到公共根下的同名路径。
            Path globalRoot = Paths.get(storageProperties.getLocal().getBasePath()).toAbsolutePath().normalize();
            tenantRoot = globalRoot.resolve(tenantDir).normalize();
            candidate = tenantRoot.resolve(relativePath).normalize();
            // 拼出来的租户根也必须仍在全局根之下（tenantDir 已限定为纯数字，此处为兜底）
            if (!tenantRoot.startsWith(globalRoot) || tenantRoot.equals(globalRoot)) {
                log.warn("租户根越界: tenantDir={}, globalRoot={}", tenantDir, globalRoot);
                return null;
            }
        }
        // 无论走哪一支，最终路径都必须严格落在租户根之下（normalize 之后）
        if (candidate == null
                || !candidate.startsWith(tenantRoot)
                || candidate.equals(tenantRoot)) {
            log.warn("拒绝越界文件访问: tenantRoot={}, relativePath={}", tenantRoot, relativePath);
            return null;
        }
        return candidate;
    }

    /**
     * 对象存储模式下以 302 跳转到预签名 URL。
     *
     * <p>注意：本控制器所在的 {@code cn.aiedge.storage} 包当前不在
     * {@code AiReadyApplication.scanBasePackages} 中，正常生产流量走的是
     * {@code cn.aiedge.common.file.FileUploadController}。这里保持同样的"不拼本地路径"语义，
     * 一旦该模块被装配也不会退化成 404；未装配时明确返回 503，而不是伪装成文件不存在。</p>
     *
     * <p><b>租户边界</b>：对象存储没有本地磁盘路径，无法用 normalize + startsWith 兜底，
     * 因此只放行「本系统上传口径」的 key —— {@code /files/{tenantId}/{bizType}/...}，
     * 即 {@code {bizType}} 必须是一段安全标识（字母/数字/下划线/中划线，不含 {@code .}），
     * 且整条 key 的每一段都不为 {@code .}/{@code ..}。这样既挡住了溢出到 bucket 其他前缀的 key，
     * 也保证预签名 URL 只指向该租户命名空间下的对象。调用方已保证 tenantId 为纯数字且与会话一致。</p>
     */
    private ResponseEntity<byte[]> serveFromObjectStorage(String path) {
        // 租户命名空间校验：只放行 {tenantId}/{bizType}/... 形态的 key（理由见方法注释）
        String tenantDir = path.substring(0, path.indexOf('/'));
        String keyBody = path.substring(tenantDir.length() + 1);
        String bizDir = keyBody.contains("/") ? keyBody.substring(0, keyBody.indexOf('/')) : keyBody;
        if (!OJECT_KEY_BIZ_PATTERN.matcher(bizDir).matches() || hasDotSegment(keyBody)) {
            log.warn("拒绝非本系统上传口径的对象存储 key: path={}", path);
            return ResponseEntity.badRequest().build();
        }
        StorageStrategy strategy = storageStrategyProvider.orderedStream()
            .filter(s -> !"local".equalsIgnoreCase(s.getType()))
            .findFirst()
            .orElse(null);
        if (strategy == null) {
            log.error("storage.type={} 但未装配对象存储策略，请确认 cn.aiedge.storage 已纳入组件扫描", storageType);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        String url = strategy.getAccessUrl(path, 900);
        if (url == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(url)).<byte[]>build();
    }

    /**
     * 路径穿越检测：禁止 ..、反斜杠、空字节
     */
    private boolean isUnsafePath(String path) {
        if (path == null || path.isEmpty()) return true;
        if (path.contains("..") || path.contains("\\") || path.contains("\0")) return true;
        if (path.contains("//")) return true;
        return false;
    }

    /** key 里是否存在 {@code .} / {@code ..} 段（对象存储 key 的穿越写法） */
    private boolean hasDotSegment(String key) {
        if (key == null || key.isEmpty()) return true;
        for (String segment : key.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 探测文件真实 Content-Type（优先用文件魔数检测）
     */
    private String probeContentType(Path filePath, String fallbackName) {
        try {
            String detected = Files.probeContentType(filePath);
            if (detected != null) return detected;
        } catch (IOException ignored) {
            // probeContentType 在某些系统上不支持，忽略
        }
        // 回退：按扩展名猜测
        try {
            String detected = Files.probeContentType(Paths.get(fallbackName));
            if (detected != null) return detected;
        } catch (IOException ignored) {}
        return "application/octet-stream";
    }
}
