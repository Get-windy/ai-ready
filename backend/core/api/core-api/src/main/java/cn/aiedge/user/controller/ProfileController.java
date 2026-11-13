package cn.aiedge.user.controller;

import cn.aiedge.base.entity.Department;
import cn.aiedge.base.entity.SysTenant;
import cn.aiedge.base.entity.SysUser;
import cn.aiedge.base.mapper.DepartmentMapper;
import cn.aiedge.base.mapper.TenantMapper;
import cn.aiedge.base.service.SysUserService;
import cn.aiedge.common.result.ApiResponse;
import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.stp.StpUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.*;

/**
 * 个人中心控制器
 */
@Slf4j
@Tag(name = "个人中心", description = "当前用户个人信息、密码、偏好设置等接口")
@RestController
@RequestMapping("/api/profile")
@RequiredArgsConstructor
public class ProfileController {

    private final SysUserService sysUserService;
    private final ObjectMapper objectMapper;
    /** 取所属单位（租户/公司名）——`sys_tenant` 在租户忽略清单里，只读安全。 */
    private final TenantMapper tenantMapper;
    /** 部门名走**活表** `sys_department`（2026-10-15 拍板：部门主数据唯一归它） */
    private final DepartmentMapper departmentMapper;

    @Operation(summary = "获取个人信息")
    @GetMapping
    @SaCheckLogin
    public ApiResponse<Map<String, Object>> getProfile() {
        Long userId = StpUtil.getLoginIdAsLong();
        SysUser user = sysUserService.getById(userId);
        if (user == null) {
            return ApiResponse.fail("用户不存在");
        }

        // 获取角色列表
        List<String> roleCodes = sysUserService.getUserRoleCodes(userId);

        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("id", user.getId());
        profile.put("username", user.getUsername());
        profile.put("nickname", user.getNickname() != null ? user.getNickname() : "");
        profile.put("avatar", user.getAvatar() != null ? user.getAvatar() : "");
        profile.put("email", user.getEmail() != null ? user.getEmail() : "");
        profile.put("phone", user.getPhone() != null ? user.getPhone() : "");
        profile.put("gender", user.getGender() != null ? user.getGender() : 0);
        profile.put("roleNames", roleCodes != null ? roleCodes : Collections.emptyList());
        // 部门名：走**活表** `sys_department`（2026-10-15 拍板：部门主数据唯一归它）。
        // ⚠️ 原注释把两张表**说反了** —— 说是"sys_dept 是实体表、sys_department 属历史遗留"，
        // 实际 `sys_dept` 才是 0 行、无写入、无维护入口的死表（已随 V11.637.0 DROP）。
        // 取不到（未挂部门 / 部门已删）回空串，前端显示"未分配"。
        profile.put("deptName", resolveDeptName(user.getDeptId()));
        // 所属单位（租户/公司名）：2026-10-03 补 —— 用户反馈「个人中心没有显示个人所属单位(租户等)」。
        // sys_tenant 在租户忽略清单里，按 user.tenantId 读只读安全。
        profile.put("tenantId", user.getTenantId());
        profile.put("tenantName", resolveTenantName(user.getTenantId()));

        return ApiResponse.ok(profile);
    }

    /**
     * 部门名。查不到/异常一律回空串 —— 个人中心少显示一个部门，不该让整个资料接口失败。
     */
    private String resolveDeptName(Long deptId) {
        if (deptId == null) {
            return "";
        }
        try {
            Department dept = departmentMapper.selectById(deptId);
            return dept == null || dept.getDeptName() == null ? "" : dept.getDeptName();
        } catch (Exception e) {
            log.warn("解析部门名失败: deptId={}, {}", deptId, e.getMessage());
            return "";
        }
    }

    /**
     * 单位（租户）名。查不到/异常一律回空串 —— 个人中心少显示一行，不该让整个资料接口失败。
     */
    private String resolveTenantName(Long tenantId) {
        if (tenantId == null) {
            return "";
        }
        try {
            SysTenant tenant = tenantMapper.selectById(tenantId);
            return tenant == null || tenant.getTenantName() == null ? "" : tenant.getTenantName();
        } catch (Exception e) {
            log.warn("取所属单位名失败（不影响其余资料返回）: tenantId={}", tenantId, e);
            return "";
        }
    }

    @Operation(summary = "更新个人信息")
    @PutMapping
    @SaCheckLogin
    public ApiResponse<Void> updateProfile(@RequestBody Map<String, Object> body) {
        Long userId = StpUtil.getLoginIdAsLong();
        SysUser user = sysUserService.getById(userId);
        if (user == null) {
            return ApiResponse.fail("用户不存在");
        }

        if (body.containsKey("nickname")) user.setNickname((String) body.get("nickname"));
        if (body.containsKey("email")) user.setEmail((String) body.get("email"));
        if (body.containsKey("phone")) user.setPhone((String) body.get("phone"));
        if (body.containsKey("gender")) user.setGender((Integer) body.get("gender"));
        if (body.containsKey("avatar")) user.setAvatar((String) body.get("avatar"));

        sysUserService.updateUser(user);
        return ApiResponse.success();
    }

    @Operation(summary = "修改密码")
    @PutMapping("/password")
    @SaCheckLogin
    public ApiResponse<Void> changePassword(@RequestBody Map<String, String> body) {
        Long userId = StpUtil.getLoginIdAsLong();
        String oldPassword = body.get("oldPassword");
        String newPassword = body.get("newPassword");
        String confirmPassword = body.get("confirmPassword");

        if (oldPassword == null || newPassword == null || confirmPassword == null) {
            return ApiResponse.fail("参数不完整");
        }
        if (!newPassword.equals(confirmPassword)) {
            return ApiResponse.fail("两次输入的密码不一致");
        }
        if (newPassword.length() < 6) {
            return ApiResponse.fail("密码长度不能少于6位");
        }

        sysUserService.changePassword(userId, oldPassword, newPassword);
        return ApiResponse.success();
    }

    @Operation(summary = "获取偏好设置")
    @GetMapping("/preferences")
    @SaCheckLogin
    public ApiResponse<Map<String, Object>> getPreferences() {
        Long userId = StpUtil.getLoginIdAsLong();
        SysUser user = sysUserService.getById(userId);
        if (user == null) {
            return ApiResponse.fail("用户不存在");
        }

        Map<String, Object> prefs = parseExtInfo(user.getExtInfo());
        if (prefs == null) {
            prefs = new HashMap<>();
        }

        // 合并默认值，确保所有字段都存在
        Map<String, Object> defaults = getDefaultPreferences();
        defaults.putAll(prefs);

        return ApiResponse.ok(defaults);
    }

    @Operation(summary = "更新偏好设置")
    @PutMapping("/preferences")
    @SaCheckLogin
    public ApiResponse<Void> updatePreferences(@RequestBody Map<String, Object> body) {
        Long userId = StpUtil.getLoginIdAsLong();
        SysUser user = sysUserService.getById(userId);
        if (user == null) {
            return ApiResponse.fail("用户不存在");
        }

        Map<String, Object> extInfo = parseExtInfo(user.getExtInfo());
        if (extInfo == null) {
            extInfo = new HashMap<>();
        }
        extInfo.putAll(body);
        user.setExtInfo(toJsonString(extInfo));
        sysUserService.updateUser(user);
        return ApiResponse.success();
    }

    /** 头像大小上限：5MB */
    private static final long MAX_AVATAR_SIZE = 5L * 1024 * 1024;

    /** Content-Type → 落盘扩展名。扩展名由 MIME 决定，不信任原始文件名（避免 .jsp/.html 落盘） */
    private static final Map<String, String> AVATAR_CONTENT_TYPES = Map.of(
            "image/jpeg", "jpg",
            "image/png", "png",
            "image/gif", "gif",
            "image/webp", "webp");

    @Value("${storage.local.base-path:./uploads}")
    private String storageBasePath;

    @Value("${storage.local.base-url:}")
    private String storageBaseUrl;

    /**
     * 上传头像：真实写入本地存储并回填 {@code sys_user.avatar}。
     *
     * <p>此前只把「/api/profile/avatar/{userId}/{原文件名}」写进数据库，没有任何文件落盘，
     * 头像地址必然 404。现在按 StorageConfig 的 {@code /files/**} 静态映射落盘：
     * 文件写到 {@code <storage.local.base-path>/avatar/<userId>/<uuid>.<ext>}，
     * 返回可直接访问的 URL。</p>
     */
    @Operation(summary = "上传头像")
    @PostMapping("/avatar")
    @SaCheckLogin
    public ApiResponse<String> uploadAvatar(@RequestParam("file") MultipartFile file) {
        Long userId = StpUtil.getLoginIdAsLong();
        if (file == null || file.isEmpty()) {
            return ApiResponse.fail("请选择头像文件");
        }
        if (file.getSize() > MAX_AVATAR_SIZE) {
            return ApiResponse.fail("头像文件不能超过 5MB");
        }
        String contentType = file.getContentType() == null
                ? "" : file.getContentType().toLowerCase(Locale.ROOT);
        String extension = AVATAR_CONTENT_TYPES.get(contentType);
        if (extension == null) {
            return ApiResponse.fail("头像仅支持 JPG/PNG/GIF/WEBP 格式");
        }

        SysUser user = sysUserService.getById(userId);
        if (user == null) {
            return ApiResponse.fail("用户不存在");
        }

        String relativePath = "avatar/" + userId + "/"
                + UUID.randomUUID().toString().replace("-", "") + "." + extension;
        Path target = Paths.get(storageBasePath).toAbsolutePath().normalize().resolve(relativePath);
        try {
            Files.createDirectories(target.getParent());
            try (InputStream input = file.getInputStream()) {
                Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.error("头像保存失败: userId={}, target={}", userId, target, e);
            return ApiResponse.fail("头像保存失败，请稍后重试");
        }

        String avatarUrl = fileAccessBaseUrl() + "/files/" + relativePath;
        user.setAvatar(avatarUrl);
        sysUserService.updateUser(user);
        log.info("用户 {} 上传头像成功: {} ({} bytes)", userId, avatarUrl, file.getSize());
        return ApiResponse.ok("上传成功", avatarUrl);
    }

    /** 静态访问前缀：storage.local.base-url 可空（同域部署），尾部斜杠归一 */
    private String fileAccessBaseUrl() {
        if (storageBaseUrl == null || storageBaseUrl.isBlank()) {
            return "";
        }
        return storageBaseUrl.endsWith("/")
                ? storageBaseUrl.substring(0, storageBaseUrl.length() - 1)
                : storageBaseUrl;
    }

    private Map<String, Object> parseExtInfo(String extInfo) {
        if (extInfo == null || extInfo.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(extInfo, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            log.warn("解析 extInfo JSON 失败: {}", e.getMessage());
            return null;
        }
    }

    private String toJsonString(Map<String, Object> map) {
        try {
            return objectMapper.writeValueAsString(map);
        } catch (Exception e) {
            log.warn("序列化 extInfo 失败: {}", e.getMessage());
            return "{}";
        }
    }

    private Map<String, Object> getDefaultPreferences() {
        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("language", "zh-CN");
        defaults.put("theme", "light");
        defaults.put("layoutMode", "side");
        defaults.put("primaryColor", "#1890ff");
        defaults.put("tagsView", true);
        defaults.put("fixedHeader", true);
        defaults.put("sidebarLogo", true);
        return defaults;
    }
}
