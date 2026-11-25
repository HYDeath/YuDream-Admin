package online.yudream.base.interfaces.platform.wiki.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import online.yudream.base.application.platform.wiki.cmd.WikiMarkdownImportCmd;
import online.yudream.base.application.platform.wiki.dto.WikiMarkdownImportReportDTO;
import online.yudream.base.application.platform.wiki.service.WikiMarkdownImportAppService;
import online.yudream.base.application.platform.wiki.service.WikiPublicationAppService;
import online.yudream.base.domain.platform.ai.service.AiUsageExecutionScope;
import online.yudream.base.domain.platform.wiki.anno.WikiSpaceAccess;
import online.yudream.base.domain.platform.wiki.enumerate.WikiSpaceAclAction;
import online.yudream.base.domain.system.security.anno.PermissionRegister;
import online.yudream.base.interfaces.common.Result;
import online.yudream.base.interfaces.platform.wiki.request.WikiMarkdownImportRequest;
import online.yudream.base.interfaces.system.security.support.SecurityPrincipalSupport;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 批量导入 Markdown 目录（旧 VuePress 站点迁移）。
 * <p>
 * 两个入口共用同一条用例，区别只在输入形态：
 * <ul>
 *   <li>{@code /import/markdown/archive}：上传 .md 目录打包的 zip（含图片等附件）；</li>
 *   <li>{@code /import/markdown}：JSON 提交 [{path, content}]（前端目录选择，或脚本直连）。</li>
 * </ul>
 * 两者都必须带 {@code dryRun} 开关：先预演看目录/页面数、缺标题与无法转换的语法，再执行。
 * 权限沿用 platform:wiki:manage，并经 {@link WikiSpaceAccess} 叠加空间实例 ACL
 * （受限知识库按成员授权 fail closed）。
 */
@RestController
@RequestMapping("/api/platform/wiki")
@RequiredArgsConstructor
public class WikiMarkdownImportController {

    private final WikiMarkdownImportAppService service;
    private final WikiPublicationAppService publicationAppService;

    @PostMapping("/spaces/{spaceId}/import/markdown/archive")
    @PermissionRegister(code = "platform:wiki:manage", name = "批量导入 Markdown 目录", module = "平台能力", desc = "从 zip 包导入 .md 目录，按路径建目录与页面")
    @WikiSpaceAccess(action = WikiSpaceAclAction.EDIT, permission = "platform:wiki:manage")
    public Result<WikiMarkdownImportReportDTO> importArchive(@PathVariable Long spaceId,
                                                             @RequestPart("file") MultipartFile file,
                                                             @RequestParam(defaultValue = "0") String parentId,
                                                             @RequestParam(defaultValue = "true") boolean dryRun,
                                                             @RequestParam(defaultValue = "false") boolean publish,
                                                             @RequestParam(defaultValue = "true") boolean importAttachments,
                                                             @RequestParam(required = false) String encoding) throws IOException {
        WikiMarkdownImportCmd cmd = new WikiMarkdownImportCmd();
        cmd.setSpaceId(spaceId);
        cmd.setParentId(parseId(parentId));
        cmd.setDryRun(dryRun);
        cmd.setPublish(publish);
        cmd.setImportAttachments(importAttachments);
        cmd.setEncoding(encoding);
        cmd.setArchiveBytes(file.getBytes());
        return run(cmd);
    }

    @PostMapping("/spaces/{spaceId}/import/markdown")
    @PermissionRegister(code = "platform:wiki:manage", name = "批量导入 Markdown 目录", module = "平台能力", desc = "从 [{path, content}] 导入 .md 目录，按路径建目录与页面")
    @WikiSpaceAccess(action = WikiSpaceAclAction.EDIT, permission = "platform:wiki:manage")
    public Result<WikiMarkdownImportReportDTO> importMarkdown(@PathVariable Long spaceId,
                                                             @Valid @RequestBody WikiMarkdownImportRequest request) {
        WikiMarkdownImportCmd cmd = new WikiMarkdownImportCmd();
        cmd.setSpaceId(spaceId);
        cmd.setParentId(parseId(request.getParentId()));
        cmd.setDryRun(request.isDryRun());
        cmd.setPublish(request.isPublish());
        cmd.setImportAttachments(request.isImportAttachments());
        cmd.setEncoding(request.getEncoding());
        List<WikiMarkdownImportCmd.Entry> entries = new ArrayList<>();
        for (WikiMarkdownImportRequest.File file : request.getFiles() == null ? List.<WikiMarkdownImportRequest.File>of() : request.getFiles()) {
            if (file == null || file.getPath() == null) {
                continue;
            }
            WikiMarkdownImportCmd.Entry entry = new WikiMarkdownImportCmd.Entry();
            entry.setPath(file.getPath());
            entry.setContent(file.getContent() == null ? "" : file.getContent());
            entries.add(entry);
        }
        cmd.setEntries(entries);
        return run(cmd);
    }

    /**
     * 发布链路会写入图数据库并消耗模型额度，包一层 AiUsageExecutionScope 记录归属。
     * ACL 与全局权限码已由注解与 {@code @PermissionRegister} 完成，这里不再重复校验。
     */
    private Result<WikiMarkdownImportReportDTO> run(WikiMarkdownImportCmd cmd) {
        Long uploaderId = SecurityPrincipalSupport.current().userId();
        try (AiUsageExecutionScope ignored = AiUsageExecutionScope.open(uploaderId)) {
            return Result.ok(service.importMarkdown(cmd, uploaderId, publicationAppService::publish));
        }
    }

    private Long parseId(String value) {
        if (value == null || value.isBlank() || "0".equals(value.trim())) {
            return null;
        }
        return Long.valueOf(value.trim());
    }
}
