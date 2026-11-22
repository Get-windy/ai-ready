package cn.aiedge.erp.printing.controller.v2;

import cn.aiedge.common.result.ApiResponse;
import cn.aiedge.erp.printing.dto.v2.*;
import cn.aiedge.erp.printing.entity.v2.SysPrintTask;
import cn.aiedge.erp.printing.entity.v2.SysPrintTemplate;
import cn.aiedge.erp.printing.engine.FormatEngine;
import cn.aiedge.erp.printing.mapper.SysPrintTaskMapper;
import cn.aiedge.erp.printing.mapper.SysPrintTemplateMapper;
import cn.aiedge.erp.printing.service.PrintClientService;
import cn.aiedge.erp.printing.service.PrintPdfService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.stream.Collectors;
import java.util.*;

/**
 * 客户端专用 API —— 由 Windows 打印客户端直接调用，使用 auth_key 认证
 */
@Slf4j
@Tag(name = "客户端 API", description = "Windows 打印客户端专用接口：任务轮询、状态上报、心跳")
@RestController
@RequestMapping("/api/v2/print/client")
@RequiredArgsConstructor
public class ClientApiController {

    private final PrintClientService clientService;
    private final PrintPdfService printPdfService;
    private final SysPrintTaskMapper taskMapper;
    private final SysPrintTemplateMapper templateMapper;
    private final FormatEngine formatEngine;
    private final ObjectMapper objectMapper;

    @Operation(summary = "客户端心跳上报")
    @PostMapping("/heartbeat")
    public ResponseEntity<ApiResponse<Object>> heartbeat(
            @Valid @RequestBody HeartbeatRequest request,
            @RequestHeader(required = false) String xForwardedFor) {
        String clientIp = xForwardedFor != null ? xForwardedFor : "unknown";
        clientService.processHeartbeat(
                request.getClientId(),
                request.getAuthKey(),
                request.getClientVersion(),
                request.getDefaultPrinter(),
                resolvePrinters(request),
                clientIp
        );
        return ResponseEntity.ok(ApiResponse.ok(Map.of("status", "OK")));
    }

    @Operation(summary = "客户端轮询拉取待处理任务")
    @PostMapping("/tasks/poll")
    public ResponseEntity<ApiResponse<Object>> pollTasks(
            @RequestParam Long clientId,
            @RequestParam String authKey,
            @RequestParam(defaultValue = "10") Integer limit) {
        // 鉴权
        clientService.authenticate(clientId, authKey);

        // 查询待处理任务
        LambdaQueryWrapper<SysPrintTask> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysPrintTask::getClientId, clientId)
                .eq(SysPrintTask::getStatus, "PRINTING")
                .orderByAsc(SysPrintTask::getPriority)
                .orderByAsc(SysPrintTask::getCreatedAt)
                .last("LIMIT " + Math.min(limit, 50));

        List<SysPrintTask> tasks = taskMapper.selectList(wrapper);

        // 转换为客户端响应格式
        List<ClientTaskItem> items = tasks.stream().map(task -> {
            ClientTaskItem item = new ClientTaskItem();
            item.setTaskId(task.getTaskId());
            item.setTaskCode(task.getTaskCode());
            item.setPrinterName(task.getPrinterName());
            item.setCopies(task.getCopies() == null ? 1 : task.getCopies());
            item.setBatchNo(task.getBatchNo());
            item.setBatchIndex(task.getBatchIndex());
            item.setBatchCount(task.getBatchCount());
            // 有模板才给 PDF 地址；客户端取不到时回落到 renderedHtml
            if (task.getTemplateId() != null) {
                item.setPdfUrl("/api/v2/print/client/tasks/" + task.getTaskId() + "/pdf");
            }

            // 优先使用任务创建时冻结的模板/HTML：模板后来被发布或修改，也不能改变已排队任务
            item.setRenderedHtml(task.getRenderedHtml());
            if (task.getTemplateJson() != null) {
                try {
                    item.setTemplateJson(objectMapper.readValue(task.getTemplateJson(),
                            new TypeReference<Map<String, Object>>() {}));
                } catch (Exception e) {
                    log.warn("解析任务模板快照失败: taskId={}", task.getTaskId(), e);
                }
            }
            if (task.getDataJson() != null) {
                try {
                    item.setDataJson(objectMapper.readValue(task.getDataJson(),
                            new TypeReference<Map<String, Object>>() {}));
                } catch (Exception e) {
                    log.warn("解析任务数据失败: taskId={}", task.getTaskId(), e);
                }
            }
            // 历史任务没有快照时才回落到当前模板
            if (item.getRenderedHtml() == null && task.getTemplateId() != null) {
                SysPrintTemplate template = templateMapper.selectById(task.getTemplateId());
                if (template != null) {
                    try {
                        String html = formatEngine.renderToHtml(
                                template.getTemplateJson(),
                                task.getDataJson() != null ? task.getDataJson() : "{}"
                        );
                        item.setRenderedHtml(html);
                    } catch (Exception e) {
                        item.setRenderedHtml("<html><body>渲染错误</body></html>");
                    }
                }
            }

            // 标记任务已分发
            task.setStatus("PRINTING");
            task.setStartTime(LocalDateTime.now());
            taskMapper.updateById(task);

            return item;
        }).collect(Collectors.toList());

        ClientTaskPollResponse response = new ClientTaskPollResponse();
        response.setTasks(items);
        response.setHasMore(items.size() >= limit);

        return ResponseEntity.ok(ApiResponse.ok(response));
    }

    @Operation(summary = "客户端下载任务 PDF（用于 PDF 打印模式）")
    @GetMapping("/tasks/{taskId}/pdf")
    public ResponseEntity<byte[]> taskPdf(
            @PathVariable Long taskId,
            @RequestParam Long clientId,
            @RequestParam String authKey) {
        clientService.authenticate(clientId, authKey);
        SysPrintTask task = taskMapper.selectById(taskId);
        if (task == null || !clientId.equals(task.getClientId())) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        // 任务创建时冻结的 HTML 优先：远程/离线客户端重连后仍打印提交时的版本
        String html = task.getRenderedHtml();
        if (html == null || html.isBlank()) {
            String templateJson = task.getTemplateJson();
            if (templateJson == null && task.getTemplateId() != null) {
                // 历史任务没有快照，才回落到当前模板
                SysPrintTemplate template = templateMapper.selectById(task.getTemplateId());
                if (template == null) {
                    return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
                }
                templateJson = template.getTemplateJson();
            }
            if (templateJson == null) {
                return ResponseEntity.badRequest().build();
            }
            html = formatEngine.renderToHtml(
                    templateJson,
                    task.getDataJson() != null ? task.getDataJson() : "{}"
            );
        }
        byte[] pdf = printPdfService.toPdf(html);

        String baseName = task.getDocumentNo() != null && !task.getDocumentNo().isBlank()
                ? task.getDocumentNo()
                : (task.getTaskCode() != null ? task.getTaskCode() : "print-" + taskId);
        String filename = baseName.replaceAll("[\\\\/:*?\"<>|]", "_") + ".pdf";

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        headers.setContentDisposition(ContentDisposition.inline()
                .filename(filename, StandardCharsets.UTF_8)
                .build());
        headers.setContentLength(pdf.length);
        return new ResponseEntity<>(pdf, headers, HttpStatus.OK);
    }

    @Operation(summary = "客户端上报任务状态")
    @PutMapping("/tasks/status")
    public ResponseEntity<ApiResponse<Object>> reportStatus(
            @Valid @RequestBody TaskStatusReportRequest request,
            @RequestParam Long clientId,
            @RequestParam String authKey) {
        // 鉴权
        clientService.authenticate(clientId, authKey);

        SysPrintTask task = taskMapper.selectById(request.getTaskId());
        if (task == null) {
            return ResponseEntity.ok(ApiResponse.ok(Map.of("status", "NOT_FOUND")));
        }

        task.setStatus(request.getStatus());
        task.setErrorMessage(request.getErrorMessage());
        task.setResultLog(request.getResultLog());
        // 记录实际使用的打印机（客户端回落默认打印机时上报真实值，便于排障）
        if (request.getPrinterName() != null && !request.getPrinterName().isBlank()) {
            task.setPrinterName(request.getPrinterName());
        }

        if ("COMPLETED".equals(request.getStatus())) {
            task.setCompleteTime(LocalDateTime.now());
        } else if ("FAILED".equals(request.getStatus())) {
            task.setErrorMessage(request.getErrorMessage());
            // 自动重试逻辑
            if (task.getRetryCount() < task.getMaxRetry()) {
                task.setRetryCount(task.getRetryCount() + 1);
                task.setStatus("QUEUED");
            } else {
                task.setCompleteTime(LocalDateTime.now());
            }
        }

        taskMapper.updateById(task);

        return ResponseEntity.ok(ApiResponse.ok(Map.of("status", "UPDATED")));
    }

    @Operation(summary = "客户端截图确认回调")
    @PostMapping("/screenshots/{screenshotId}/confirm")
    public ResponseEntity<ApiResponse<Object>> confirmScreenshot(
            @PathVariable Long screenshotId,
            @RequestParam Long clientId,
            @RequestParam String authKey,
            @RequestParam String imageBase64) {
        clientService.authenticate(clientId, authKey);

        // 查找关联的 task
        LambdaQueryWrapper<SysPrintTask> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SysPrintTask::getScreenshotId, screenshotId);
        SysPrintTask task = taskMapper.selectOne(wrapper);

        if (task != null) {
            task.setResultLog((task.getResultLog() != null ? task.getResultLog() : "")
                    + "\n[截图已上传并确认，clientId=" + clientId + "]");
            task.setStatus("QUEUED");
            taskMapper.updateById(task);
        }

        return ResponseEntity.ok(ApiResponse.ok(Map.of("status", "CONFIRMED")));
    }

    /**
     * 兼容两代客户端：优先取结构化 printers，旧版只有 availablePrinters（名称数组）。
     */
    private List<PrintClientPrinterVO> resolvePrinters(HeartbeatRequest request) {
        if (request.getPrinters() != null && !request.getPrinters().isEmpty()) {
            return request.getPrinters();
        }
        if (request.getAvailablePrinters() == null) {
            return null;
        }
        return request.getAvailablePrinters().stream()
                .filter(name -> name != null && !name.isBlank())
                .map(name -> {
                    PrintClientPrinterVO printer = new PrintClientPrinterVO();
                    printer.setName(name);
                    printer.setDisplayName(name);
                    printer.setIsDefault(name.equals(request.getDefaultPrinter()));
                    printer.setStatus("ready");
                    return printer;
                })
                .toList();
    }
}
