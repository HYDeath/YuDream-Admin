package online.yudream.base.application.platform.wiki.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import online.yudream.base.application.platform.capability.service.CapabilityAppService;
import online.yudream.base.application.platform.wiki.cmd.WikiMarkdownImportCmd;
import online.yudream.base.application.platform.wiki.dto.WikiMarkdownImportReportDTO;
import online.yudream.base.application.system.file.dto.FileObjectDTO;
import online.yudream.base.application.system.file.service.FileAppService;
import online.yudream.base.domain.common.exception.BizException;
import online.yudream.base.domain.platform.wiki.aggregate.WikiNode;
import online.yudream.base.domain.platform.wiki.aggregate.WikiSpace;
import online.yudream.base.domain.platform.wiki.repo.WikiNodeRepo;
import online.yudream.base.domain.platform.wiki.repo.WikiSpaceRepo;
import online.yudream.base.domain.platform.wiki.service.WikiNodePaths;
import online.yudream.base.domain.platform.wiki.valobj.WikiFrontmatter;
import online.yudream.base.domain.platform.wiki.valobj.WikiSlug;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 批量导入 Markdown 目录：把旧 VuePress 站点的 .md 目录忠实搬进知识库。
 * <p>
 * 与既有入口的分工：
 * <ul>
 *   <li>{@code WikiSourceAppService#importFile} 走 RAG 抽取 + LLM 生成页面，会改写内容，<b>不是</b>迁移；</li>
 *   <li>{@link WikiMigrationAppService#importArchive} 只吃自家 export 产出的 JSON 归档；</li>
 *   <li>本服务吃 zip 或 [{path, content}]，按路径建目录、按原文建页面，不改写语义。</li>
 * </ul>
 * 复用约定：节点上限与层级校验沿用 {@link WikiNodePaths} 的常量；正文写入复用
 * {@link WikiNode#applyGeneratedMarkdown}（与摄入链路同一入口，保证 frontmatter 与结构化字段一致）；
 * 发布由调用方传入的 {@link Publisher} 完成（通常是 {@code WikiPublicationAppService::publish}），
 * 这样本服务不直接依赖发布实现，便于单测与后续改为异步发布。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WikiMarkdownImportAppService {

    /** 单个压缩包解压后的条目上限（md + 附件），防止 zip 炸弹耗尽内存。 */
    private static final int MAX_ARCHIVE_ENTRIES = 6000;
    /** 单个压缩包解压后总大小上限。 */
    private static final long MAX_ARCHIVE_BYTES = 200L * 1024 * 1024;
    /** 单篇 md 上限：旧站点里偶尔夹带自动生成的大表格。 */
    private static final int MAX_MARKDOWN_BYTES = 2 * 1024 * 1024;
    /** 附件（图片等）单文件上限，与 wiki 内联图片策略一致。 */
    private static final int MAX_ATTACHMENT_BYTES = 10 * 1024 * 1024;
    /**
     * 单批发布上限。发布是同步建索引（含图数据库写入）的，页面一多必然拖到网关超时，
     * 因此超限时降级为「只落草稿 + 明确提示」，而不是让整批请求失败。
     */
    private static final int MAX_PUBLISH_PAGES_PER_BATCH = 100;

    private static final String ATTACHMENT_MODULE = "wiki-image";

    /** 允许作为附件导入的类型（图片可内联引用，其余作为下载附件）。 */
    private static final Map<String, String> ATTACHMENT_TYPES = Map.ofEntries(
            Map.entry("png", "image/png"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif", "image/gif"),
            Map.entry("webp", "image/webp"),
            Map.entry("bmp", "image/bmp"),
            Map.entry("avif", "image/avif"),
            Map.entry("ico", "image/x-icon"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("pdf", "application/pdf"),
            Map.entry("zip", "application/zip"),
            Map.entry("txt", "text/plain")
    );

    /** 目录/文件名里的排序前缀：1.guide、02_intro、3-api。 */
    private static final Pattern NUMERIC_PREFIX = Pattern.compile("^\\s*(\\d{1,4})[\\s._-]+");

    private final CapabilityAppService capabilities;
    private final WikiSpaceRepo spaceRepo;
    private final WikiNodeRepo nodeRepo;
    private final FileAppService fileAppService;

    /** 页面发布钩子：入参为已保存的节点 ID。 */
    @FunctionalInterface
    public interface Publisher {
        void publish(Long nodeId);
    }

    /**
     * 批量导入入口。dry-run 与正式导入共用同一套解析，保证「预览看到的」和「真正建的」一致。
     *
     * @param uploaderId 附件上传归属（附件按私有文件保存，仅属主或管理员可读）
     * @param publisher  发布实现；传 null 时忽略 cmd.publish
     */
    @Transactional
    public WikiMarkdownImportReportDTO importMarkdown(WikiMarkdownImportCmd cmd, Long uploaderId, Publisher publisher) {
        capabilities.ensureEnabled("wiki", "Wiki 知识库");
        if (cmd == null || cmd.getSpaceId() == null) {
            throw new BizException("知识库不能为空");
        }
        WikiSpace space = spaceRepo.findById(cmd.getSpaceId())
                .orElseThrow(() -> new BizException("知识库不存在"));

        List<WikiMarkdownImportCmd.Entry> entries = collectEntries(cmd);
        if (entries.isEmpty()) {
            throw new BizException("没有可导入的 Markdown 文件");
        }

        ParseResult parsed = parse(entries, space, cmd, uploaderId);
        checkLimits(parsed);

        boolean publish = cmd.isPublish() && publisher != null;
        if (publish && parsed.pages > MAX_PUBLISH_PAGES_PER_BATCH) {
            parsed.warnings.add("页面数 " + parsed.pages + " 超过单批发布上限 " + MAX_PUBLISH_PAGES_PER_BATCH
                    + "：本批只落草稿，请在导入后分批发布（逐页发布或调小批次）");
            publish = false;
        }

        if (cmd.isDryRun()) {
            // 预演不写库，也就不会发布：报告里如实回显 false，避免前端以为「预演已发布」
            return buildReport(true, space, false, parsed, List.of());
        }
        return buildReport(false, space, publish, parsed, write(cmd, parsed, publish, publisher));
    }

    // ————————————————————————— 输入收集 —————————————————————————

    private List<WikiMarkdownImportCmd.Entry> collectEntries(WikiMarkdownImportCmd cmd) {
        List<WikiMarkdownImportCmd.Entry> result = new ArrayList<>();
        Charset charset = resolveCharset(cmd.getEncoding());
        if (cmd.getArchiveBytes() != null && cmd.getArchiveBytes().length > 0) {
            result.addAll(unzip(cmd.getArchiveBytes(), charset));
        }
        if (cmd.getEntries() != null) {
            for (WikiMarkdownImportCmd.Entry entry : cmd.getEntries()) {
                if (entry == null || entry.getPath() == null) {
                    continue;
                }
                WikiMarkdownImportCmd.Entry copy = new WikiMarkdownImportCmd.Entry();
                copy.setPath(entry.getPath());
                copy.setContent(entry.getContent() == null ? "" : entry.getContent());
                copy.setBytes(entry.getBytes());
                result.add(copy);
            }
        }
        return result;
    }

    private Charset resolveCharset(String encoding) {
        if (encoding == null || encoding.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(encoding.trim());
        }
        catch (RuntimeException error) {
            throw new BizException("不支持的文本编码：" + encoding);
        }
    }

    /** 解包：防 zip-slip，限制条目数与解压后总大小；原始字节原样保留，供附件上传使用。 */
    private List<WikiMarkdownImportCmd.Entry> unzip(byte[] data, Charset charset) {
        List<WikiMarkdownImportCmd.Entry> result = new ArrayList<>();
        long total = 0;
        int count = 0;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                String path = normalizePath(entry.getName());
                if (entry.isDirectory() || path.isBlank()) {
                    in.closeEntry();
                    continue;
                }
                if (path.startsWith("/") || path.contains("../")) {
                    // 防 zip-slip：逃逸条目直接丢弃，不影响其余文件解析
                    in.closeEntry();
                    continue;
                }
                if (++count > MAX_ARCHIVE_ENTRIES) {
                    throw new BizException("压缩包文件数超过上限：" + MAX_ARCHIVE_ENTRIES);
                }
                byte[] bytes = in.readAllBytes();
                total += bytes.length;
                if (total > MAX_ARCHIVE_BYTES) {
                    throw new BizException("压缩包解压后总大小超过 " + (MAX_ARCHIVE_BYTES / 1024 / 1024) + "MB");
                }
                WikiMarkdownImportCmd.Entry item = new WikiMarkdownImportCmd.Entry();
                item.setPath(path);
                item.setBytes(bytes);
                item.setContent(decode(bytes, charset));
                result.add(item);
                in.closeEntry();
            }
        }
        catch (java.io.IOException error) {
            throw new BizException("压缩包解析失败：" + error.getMessage());
        }
        if (result.isEmpty()) {
            throw new BizException("压缩包内没有文件");
        }
        return result;
    }

    /** 文本解码：去掉 UTF-8 BOM，否则 frontmatter 的 "---" 识别会失败。 */
    private String decode(byte[] bytes, Charset charset) {
        String text = new String(bytes, charset);
        return text.startsWith("﻿") ? text.substring(1) : text;
    }

    /** 解码 data URL（{@code data:image/png;base64,...}）；不是 data URL 时返回 null。 */
    static byte[] decodeDataUrl(String content) {
        if (content == null) {
            return null;
        }
        String value = content.trim();
        if (!value.startsWith("data:")) {
            return null;
        }
        int comma = value.indexOf(',');
        if (comma < 0) {
            return null;
        }
        String meta = value.substring(5, comma);
        if (!meta.toLowerCase(Locale.ROOT).endsWith(";base64")) {
            // 非 base64 的 data URL 极少见，按文本处理即可
            return null;
        }
        try {
            return java.util.Base64.getMimeDecoder().decode(value.substring(comma + 1));
        }
        catch (IllegalArgumentException error) {
            return null;
        }
    }

    private String normalizePath(String raw) {
        String path = raw == null ? "" : raw.replace('\\', '/').trim();
        while (path.startsWith("./")) {
            path = path.substring(2);
        }
        return path;
    }

    // ————————————————————————— 解析 —————————————————————————

    private ParseResult parse(List<WikiMarkdownImportCmd.Entry> entries, WikiSpace space,
                              WikiMarkdownImportCmd cmd, Long uploaderId) {
        ParseResult result = new ParseResult();

        // 1) 去掉所有文件的公共目录前缀（打包时常见 xxx-main/），再分流 md 与附件
        List<String> paths = entries.stream()
                .map(item -> normalizePath(item.getPath()))
                .filter(path -> !path.isBlank() && !isIgnored(path))
                .toList();
        String prefix = commonDirectory(paths);

        Map<String, byte[]> attachmentBytes = new LinkedHashMap<>();
        List<SourceFile> markdownFiles = new ArrayList<>();
        for (WikiMarkdownImportCmd.Entry entry : entries) {
            String path = normalizePath(entry.getPath());
            if (path.isBlank() || isIgnored(path)) {
                continue;
            }
            String relative = stripPrefix(path, prefix);
            if (relative.isBlank()) {
                continue;
            }
            String lower = relative.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".md") || lower.endsWith(".markdown")) {
                byte[] bytes = entry.getBytes();
                if (bytes != null && bytes.length > MAX_MARKDOWN_BYTES) {
                    result.skipped.add(relative + "（超过单篇上限 " + (MAX_MARKDOWN_BYTES / 1024 / 1024) + "MB，未导入）");
                    continue;
                }
                markdownFiles.add(new SourceFile(relative, entry.getContent() == null ? "" : entry.getContent()));
                continue;
            }
            if (isIgnoredAsset(relative)) {
                continue;
            }
            byte[] bytes = entry.getBytes();
            if (bytes == null && entry.getContent() != null) {
                // 目录选择（浏览器只能读文本）会把图片以 data URL 提交：这里解码回原始字节，
                // 否则附件会变成一段 base64 文本，图片引用也就指不到东西
                bytes = decodeDataUrl(entry.getContent());
                if (bytes == null) {
                    bytes = entry.getContent().getBytes(StandardCharsets.UTF_8);
                }
            }
            if (bytes == null || bytes.length == 0) {
                result.skipped.add(relative + "（空文件，未导入）");
                continue;
            }
            if (bytes.length > MAX_ATTACHMENT_BYTES) {
                result.skipped.add(relative + "（超过附件上限 " + (MAX_ATTACHMENT_BYTES / 1024 / 1024) + "MB，未导入）");
                continue;
            }
            attachmentBytes.put(relative, bytes);
        }
        if (markdownFiles.isEmpty()) {
            throw new BizException("压缩包内没有 .md 文件");
        }
        markdownFiles.sort(Comparator.comparing(SourceFile::path, WikiMarkdownImportAppService::compareNatural));

        // 2) 目录骨架：按层级升序建，父目录必然先于子目录
        Set<String> directoryPaths = new HashSet<>();
        for (SourceFile file : markdownFiles) {
            String directory = parentDirectory(file.path());
            while (!directory.isEmpty()) {
                directoryPaths.add(directory);
                directory = parentDirectory(directory);
            }
        }
        List<String> ordered = directoryPaths.stream()
                .sorted(Comparator.comparingInt((String path) -> path.split("/").length)
                        .thenComparing(WikiMarkdownImportAppService::compareNatural))
                .toList();
        Map<String, Map<String, String>> usedSlugs = new HashMap<>();
        for (String directoryPath : ordered) {
            String parent = parentDirectory(directoryPath);
            String name = lastSegment(directoryPath);
            DirectoryDraft draft = new DirectoryDraft();
            draft.path = directoryPath;
            draft.parentPath = parent;
            draft.title = sanitizeTitle(stripNumericPrefix(name), name);
            draft.slug = uniqueSlug(deriveSlug(stripNumericPrefix(name)), usedSlugs, parent);
            draft.sort = numericPrefix(name).orElse(9999);
            result.directories.add(draft);
            result.depth = Math.max(result.depth, directoryPath.split("/").length);
        }

        // 3) 页面标题与 slug
        for (SourceFile file : markdownFiles) {
            PageDraft draft = new PageDraft();
            draft.sourcePath = file.path();
            draft.directoryPath = parentDirectory(file.path());
            String fileName = lastSegment(file.path());
            String stem = stripNumericPrefix(stripExtension(fileName));
            draft.sort = numericPrefix(stripExtension(fileName)).orElse(9999);

            WikiFrontmatter frontmatter = WikiFrontmatter.parse(file.content());
            String title = frontmatter.title();
            String titleSource = "frontmatter";
            if (title.isBlank()) {
                title = WikiVuePressMarkdownConverter.firstHeading(frontmatter.body());
                titleSource = "heading";
            }
            if (title.isBlank()) {
                // 缺标题不中断整批：回退文件名，并在报告里标记为回退，便于事后补标题
                title = stripNumericPrefix(stripExtension(fileName));
                titleSource = "filename";
                draft.titleFallback = true;
            }
            draft.title = sanitizeTitle(title, stem);
            draft.titleSource = titleSource;
            draft.slug = uniqueSlug(deriveSlug(stem), usedSlugs, draft.directoryPath);
            draft.frontmatter = frontmatter;
            draft.rawBody = frontmatter.body();
            result.pageDrafts.add(draft);
            result.pages++;
        }

        // 4) 附件上传（dry-run 时只登记计划）→ 得到源路径到新地址的映射
        Map<String, String> attachmentUrls = uploadAttachments(attachmentBytes, cmd, uploaderId, result);
        result.attachmentCount = result.attachments.stream()
                .filter(WikiMarkdownImportReportDTO.Attachment::isImported).toList().size();

        // 5) 正文转换 + 相对引用改写（需要页面 slug 映射，所以放在最后）
        Map<String, PageDraft> bySource = new HashMap<>();
        for (PageDraft draft : result.pageDrafts) {
            bySource.put(draft.sourcePath, draft);
        }
        for (PageDraft draft : result.pageDrafts) {
            String spaceSlug = space.getSlug();
            WikiVuePressMarkdownConverter.LinkRewriter rewriter = target ->
                    rewriteReference(target, draft.directoryPath, attachmentUrls, bySource, result, spaceSlug);            WikiVuePressMarkdownConverter.Result converted =
                    WikiVuePressMarkdownConverter.convert(draft.rawBody, rewriter);
            draft.conversions = converted.conversions();
            result.unconverted.addAll(converted.unconverted());

            WikiFrontmatter origin = draft.frontmatter;
            // 标题回退必须写回 frontmatter：applyGeneratedMarkdown 缺 title 会抛异常中断整批
            WikiFrontmatter merged = new WikiFrontmatter(
                    draft.title,
                    origin.pageType(),
                    origin.sources(),
                    origin.related(),
                    origin.tags(),
                    origin.summary(),
                    converted.markdown(),
                    origin.origin()
            );
            draft.markdown = merged.fullMarkdown();
        }
        return result;
    }

    private Map<String, String> uploadAttachments(Map<String, byte[]> attachmentBytes, WikiMarkdownImportCmd cmd,
                                                  Long uploaderId, ParseResult result) {
        Map<String, String> urls = new LinkedHashMap<>();
        result.attachmentsEnabled = cmd.isImportAttachments();
        for (Map.Entry<String, byte[]> item : attachmentBytes.entrySet()) {
            String sourcePath = item.getKey();
            if (cmd.isDryRun() || !cmd.isImportAttachments()) {
                result.attachments.add(WikiMarkdownImportReportDTO.Attachment.builder()
                        .sourcePath(sourcePath)
                        .imported(false)
                        .reason(cmd.isDryRun() ? "预演：执行时导入" : "已关闭附件导入")
                        .build());
                continue;
            }
            try {
                FileObjectDTO uploaded = uploadAttachment(sourcePath, item.getValue(), uploaderId);
                urls.put(sourcePath, uploaded.getUrl());
                result.attachments.add(WikiMarkdownImportReportDTO.Attachment.builder()
                        .sourcePath(sourcePath)
                        .fileId(String.valueOf(uploaded.getId()))
                        .url(uploaded.getUrl())
                        .imported(true)
                        .build());
            }
            catch (RuntimeException error) {
                result.attachments.add(WikiMarkdownImportReportDTO.Attachment.builder()
                        .sourcePath(sourcePath).imported(false).reason(error.getMessage()).build());
                result.warnings.add("附件导入失败：" + sourcePath + "（" + error.getMessage() + "）");
            }
        }
        return urls;
    }

    private void checkLimits(ParseResult parsed) {
        int total = parsed.directories.size() + parsed.pages;
        if (total > WikiNodePaths.MAX_IMPORT_NODES) {
            throw new BizException("导入节点数超过上限：" + WikiNodePaths.MAX_IMPORT_NODES
                    + "（目录 " + parsed.directories.size() + " + 页面 " + parsed.pages + "）");
        }
        if (parsed.depth > WikiNodePaths.MAX_PARENT_CHAIN_DEPTH) {
            throw new BizException("导入的目录层级过深（>" + WikiNodePaths.MAX_PARENT_CHAIN_DEPTH + "）");
        }
    }

    // ————————————————————————— 写库 —————————————————————————

    /** 写库并返回发布失败记录；未发布的页面数由报告按 draft.published 汇总。 */
    private List<String> write(WikiMarkdownImportCmd cmd, ParseResult parsed, boolean publish, Publisher publisher) {
        Map<String, Long> directoryIds = writeDirectories(cmd.getSpaceId(), cmd.getParentId(), parsed);
        List<String> publishFailures = new ArrayList<>();
        for (PageDraft draft : parsed.pageDrafts) {
            Long parentId = draft.directoryPath.isEmpty() ? cmd.getParentId() : directoryIds.get(draft.directoryPath);
            WikiNode node = WikiNode.page(cmd.getSpaceId(), parentId, draft.title, draft.slug, draft.sort);
            node.setAncestorPath(ancestorPath(draft.directoryPath, directoryIds, cmd.getParentId()));
            node.applyGeneratedMarkdown(draft.markdown);
            WikiNode saved = nodeRepo.save(node);
            draft.id = String.valueOf(saved.getId());
            draft.path = slugPath(draft.directoryPath, parsed, draft.slug);
            if (!publish) {
                continue;
            }
            try {
                publisher.publish(saved.getId());
                draft.published = true;
            }
            catch (RuntimeException error) {
                // 单页发布失败不回滚整批：正文已落库，用户可在页面树里重试发布
                draft.published = false;
                publishFailures.add(draft.sourcePath + "：" + error.getMessage());
                log.warn("Wiki 批量导入发布失败：{}（{}）", draft.sourcePath, error.getMessage());
            }
        }
        return publishFailures;
    }

    private Map<String, Long> writeDirectories(Long spaceId, Long parentId, ParseResult parsed) {
        Map<String, Long> ids = new HashMap<>();
        for (DirectoryDraft draft : parsed.directories) {
            Long parent = draft.parentPath.isEmpty() ? parentId : ids.get(draft.parentPath);
            WikiNode node = WikiNode.directory(spaceId, parent, draft.title, draft.slug, draft.sort);
            node.setAncestorPath(ancestorPath(draft.parentPath, ids, parentId));
            WikiNode saved = nodeRepo.save(node);
            ids.put(draft.path, saved.getId());
            draft.id = String.valueOf(saved.getId());
        }
        return ids;
    }

    /** ancestorPath 形如 /1/2/，按已知目录 ID 逐级拼出；根的祖先为 "/"。 */
    private String ancestorPath(String directoryPath, Map<String, Long> ids, Long rootParentId) {
        StringBuilder builder = new StringBuilder("/");
        if (rootParentId != null) {
            builder.append(rootParentId).append('/');
        }
        if (directoryPath == null || directoryPath.isEmpty()) {
            return builder.toString();
        }
        StringBuilder path = new StringBuilder();
        for (String segment : directoryPath.split("/")) {
            if (segment.isEmpty()) {
                continue;
            }
            path.append(path.isEmpty() ? "" : "/").append(segment);
            Long id = ids.get(path.toString());
            if (id != null) {
                builder.append(id).append('/');
            }
        }
        return builder.toString();
    }

    /** 页面的公开路径（不含空间 slug）：与前端 WikiNodePaths.slugPath 同构，用于改写相对 md 链接。 */
    private String slugPath(String directoryPath, ParseResult parsed, String pageSlug) {
        List<String> segments = new ArrayList<>();
        if (directoryPath != null && !directoryPath.isEmpty()) {
            Map<String, DirectoryDraft> byPath = new HashMap<>();
            for (DirectoryDraft draft : parsed.directories) {
                byPath.put(draft.path, draft);
            }
            String cursor = directoryPath;
            List<String> chain = new ArrayList<>();
            while (!cursor.isEmpty()) {
                DirectoryDraft draft = byPath.get(cursor);
                if (draft == null) {
                    break;
                }
                chain.add(draft.slug);
                cursor = draft.parentPath;
            }
            java.util.Collections.reverse(chain);
            segments.addAll(chain);
        }
        segments.add(pageSlug);
        return String.join("/", segments);
    }

    private FileObjectDTO uploadAttachment(String sourcePath, byte[] bytes, Long uploaderId) {
        String name = lastSegment(sourcePath);
        // 附件一律私有：公开知识库里未发布页面的附件不应匿名可读（与 wiki-images.ts 的策略一致）
        return fileAppService.upload(new ByteArrayInputStream(bytes), name, contentTypeOf(name), bytes.length,
                ATTACHMENT_MODULE, uploaderId, false);
    }

    private String contentTypeOf(String name) {
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        return ATTACHMENT_TYPES.getOrDefault(ext, "application/octet-stream");
    }

    // ————————————————————————— 引用改写 —————————————————————————

    /**
     * 相对引用改写：图片 → 已导入附件的地址；md/目录 → /wiki/{spaceSlug}/{slugPath}。
     * <p>
     * 解析基准是「源文件所在目录 + 目标相对路径」；目标不在本次导入里时返回 null 保持原文，
     * 不猜一个可能 404 的地址。
     */
    private String rewriteReference(String target, String currentDirectory, Map<String, String> attachmentUrls,
                                    Map<String, PageDraft> bySource, ParseResult importResult, String spaceSlug) {
        String value = target == null ? "" : target.trim();
        if (value.isEmpty()) {
            return null;
        }
        String anchor = "";
        int hash = value.indexOf('#');
        if (hash >= 0) {
            anchor = value.substring(hash);
            value = value.substring(0, hash);
        }
        int question = value.indexOf('?');
        if (question >= 0) {
            value = value.substring(0, question);
        }
        if (value.isBlank()) {
            return null;
        }
        if (!WikiVuePressMarkdownConverter.isRelativeReference(value)) {
            return null;
        }
        String resolved = resolveRelative(currentDirectory, value);
        if (resolved == null) {
            return null;
        }
        String mapped = attachmentUrls.get(resolved);
        if (mapped != null) {
            return mapped;
        }
        PageDraft targetDraft = bySource.get(resolved);
        if (targetDraft == null && !resolved.endsWith(".md") && !resolved.endsWith(".markdown")) {
            // 目录级链接（../guide/）指向该目录的 index/README 页
            targetDraft = bySource.get(resolved + "/index.md");
            if (targetDraft == null) {
                targetDraft = bySource.get(resolved + "/README.md");
            }
        }
        if (targetDraft == null) {
            // 目标不在本次导入范围内：保持原文，并记录下来，避免出现「看起来改好了其实 404」的静默失败
            importResult.unconverted.add("相对链接目标不在本次导入内（保持原文）：" + resolved);
            return null;
        }
        String pagePath = slugPath(targetDraft.directoryPath, importResult, targetDraft.slug);
        return "/wiki/" + encodeSegment(spaceSlug) + "/" + encodePath(pagePath) + anchor;
    }

    /** 解析相对路径；越出根目录返回 null。 */
    private String resolveRelative(String currentDirectory, String target) {
        String base = currentDirectory == null ? "" : currentDirectory;
        String combined = base.isEmpty() ? target : base + "/" + target;
        List<String> stack = new ArrayList<>();
        for (String segment : combined.replace('\\', '/').split("/")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                if (stack.isEmpty()) {
                    return null;
                }
                stack.remove(stack.size() - 1);
                continue;
            }
            stack.add(segment);
        }
        return String.join("/", stack);
    }

    private String encodeSegment(String value) {
        return java.net.URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** 路径逐段编码，保留 / 分隔符。 */
    private String encodePath(String path) {
        List<String> encoded = new ArrayList<>();
        for (String segment : path.split("/")) {
            if (!segment.isEmpty()) {
                encoded.add(encodeSegment(segment));
            }
        }
        return String.join("/", encoded);
    }

    // ————————————————————————— 报告 —————————————————————————

    private WikiMarkdownImportReportDTO buildReport(boolean dryRun, WikiSpace space, boolean published,
                                                    ParseResult parsed, List<String> publishFailures) {
        List<WikiMarkdownImportReportDTO.Page> pages = new ArrayList<>();
        int fallback = 0;
        int unpublished = 0;
        for (PageDraft draft : parsed.pageDrafts) {
            if (draft.titleFallback) {
                fallback++;
            }
            String path = draft.path != null ? draft.path : slugPath(draft.directoryPath, parsed, draft.slug);
            if (!draft.published) {
                unpublished++;
            }
            pages.add(WikiMarkdownImportReportDTO.Page.builder()
                    .id(draft.id)
                    .sourcePath(draft.sourcePath)
                    .path(path)
                    .title(draft.title)
                    .slug(draft.slug)
                    .titleSource(draft.titleSource)
                    .sort(draft.sort)
                    .published(draft.published)
                    .conversions(draft.conversions)
                    .build());
        }
        return WikiMarkdownImportReportDTO.builder()
                .dryRun(dryRun)
                .spaceId(String.valueOf(space.getId()))
                .spaceSlug(space.getSlug())
                .published(published)
                .attachmentsEnabled(parsed.attachmentsEnabled)
                .directoryCount(parsed.directories.size())
                .pageCount(parsed.pages)
                .attachmentCount(parsed.attachmentCount)
                .titleFallbackCount(fallback)
                .unpublishedCount(unpublished)
                .pages(pages)
                .skippedFiles(parsed.skipped)
                .unconverted(parsed.unconverted.stream().distinct().toList())
                .warnings(parsed.warnings)
                .attachments(parsed.attachments)
                .publishFailures(publishFailures)
                .build();
    }

    // ————————————————————————— 小工具 —————————————————————————

    /** 标题清洗：Markdown 装饰符、换行、"---"（frontmatter 标量拒绝这些字符）。 */
    private String sanitizeTitle(String title, String fallback) {
        String value = cleanTitle(title);
        if (value.isBlank()) {
            value = cleanTitle(fallback);
        }
        if (value.isBlank()) {
            value = "未命名页面";
        }
        value = value.replaceAll("[\\r\\n]+", " ").replaceAll("-{3,}", "-").trim();
        return value.length() > 200 ? value.substring(0, 200) : value;
    }

    private String cleanTitle(String value) {
        if (value == null) {
            return "";
        }
        return value.replaceAll("^[\\s#>*_`]+", "").replaceAll("[\\s*_`]+$", "").trim();
    }

    private String deriveSlug(String value) {
        String slug = WikiSlug.derive(value);
        return slug.isBlank() ? "page" : slug;
    }

    /** 同目录内 slug 去重：a、a-2、a-3。作用域用目录路径区分（页面与目录共用一套域）。 */
    private String uniqueSlug(String base, Map<String, Map<String, String>> scope, String directory) {
        Map<String, String> used = scope.computeIfAbsent(directory == null ? "" : directory, key -> new HashMap<>());
        String candidate = base;
        int index = 2;
        while (used.containsKey(candidate)) {
            candidate = base + "-" + index++;
        }
        used.put(candidate, candidate);
        return candidate;
    }

    private OptionalInt numericPrefix(String value) {
        if (value == null) {
            return OptionalInt.empty();
        }
        Matcher matcher = NUMERIC_PREFIX.matcher(value);
        if (!matcher.find()) {
            return OptionalInt.empty();
        }
        try {
            return OptionalInt.of(Integer.parseInt(matcher.group(1)));
        }
        catch (NumberFormatException error) {
            return OptionalInt.empty();
        }
    }

    private String stripNumericPrefix(String value) {
        if (value == null) {
            return "";
        }
        String stripped = NUMERIC_PREFIX.matcher(value).replaceFirst("");
        return stripped.isBlank() ? value.trim() : stripped.trim();
    }

    private String stripExtension(String value) {
        int dot = value.lastIndexOf('.');
        return dot > 0 ? value.substring(0, dot) : value;
    }

    private String parentDirectory(String path) {
        int index = path.lastIndexOf('/');
        return index < 0 ? "" : path.substring(0, index);
    }

    private String lastSegment(String path) {
        int index = path.lastIndexOf('/');
        return index < 0 ? path : path.substring(index + 1);
    }

    private String stripPrefix(String path, String prefix) {
        if (prefix.isEmpty()) {
            return path;
        }
        return path.startsWith(prefix) ? path.substring(prefix.length()) : path;
    }

    /** 所有文件的公共目录前缀；只有一个文件时不剥（单篇导入不应凭空多出一级目录）。 */
    private String commonDirectory(List<String> paths) {
        if (paths.size() <= 1) {
            return "";
        }
        String[] first = parentDirectory(paths.get(0)).split("/");
        int common = 0;
        outer:
        for (int index = 0; index < first.length; index++) {
            for (String path : paths) {
                String[] segments = parentDirectory(path).split("/");
                if (index >= segments.length || !segments[index].equals(first[index])) {
                    break outer;
                }
            }
            common++;
        }
        if (common == 0) {
            return "";
        }
        return String.join("/", Arrays.copyOfRange(first, 0, common)) + "/";
    }

    /** 自然排序：2. 排在 10. 之前，保证旧站点的数字前缀顺序不被字典序打乱。 */
    static int compareNatural(String left, String right) {
        int i = 0;
        int j = 0;
        while (i < left.length() && j < right.length()) {
            char a = left.charAt(i);
            char b = right.charAt(j);
            if (Character.isDigit(a) && Character.isDigit(b)) {
                int startA = i;
                int startB = j;
                while (i < left.length() && Character.isDigit(left.charAt(i))) {
                    i++;
                }
                while (j < right.length() && Character.isDigit(right.charAt(j))) {
                    j++;
                }
                String numberA = left.substring(startA, i).replaceFirst("^0+(?=\\d)", "");
                String numberB = right.substring(startB, j).replaceFirst("^0+(?=\\d)", "");
                if (numberA.length() != numberB.length()) {
                    return Integer.compare(numberA.length(), numberB.length());
                }
                int comparison = numberA.compareTo(numberB);
                if (comparison != 0) {
                    return comparison;
                }
                continue;
            }
            if (a != b) {
                return Character.compare(a, b);
            }
            i++;
            j++;
        }
        return Integer.compare(left.length(), right.length());
    }

    private boolean isIgnored(String path) {
        for (String segment : path.split("/")) {
            if (segment.startsWith(".") || "__MACOSX".equals(segment) || "node_modules".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    /** 站点构建产物与配置文件不属于内容：静默跳过，不列成「未导入」制造噪音。 */
    private boolean isIgnoredAsset(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".js") || lower.endsWith(".ts") || lower.endsWith(".css")
                || lower.endsWith(".html") || lower.endsWith(".vue")
                || lower.endsWith(".json") || lower.endsWith(".yml") || lower.endsWith(".yaml");
    }

    // ————————————————————————— 内部结构 —————————————————————————

    private static final class ParseResult {
        private final List<DirectoryDraft> directories = new ArrayList<>();
        private final List<PageDraft> pageDrafts = new ArrayList<>();
        private final List<WikiMarkdownImportReportDTO.Attachment> attachments = new ArrayList<>();
        private final List<String> skipped = new ArrayList<>();
        private final List<String> warnings = new ArrayList<>();
        private final List<String> unconverted = new ArrayList<>();
        private int pages;
        private int depth;
        private int attachmentCount;
        private boolean attachmentsEnabled;
    }

    private static final class DirectoryDraft {
        private String id;
        private String path;
        private String parentPath;
        private String title;
        private String slug;
        private int sort;
    }

    private static final class PageDraft {
        private String id;
        private String sourcePath;
        private String directoryPath;
        private String title;
        private String slug;
        private String titleSource;
        private String path;
        private boolean titleFallback;
        private boolean published;
        private int sort;
        private String markdown;
        private String rawBody;
        private WikiFrontmatter frontmatter;
        private List<String> conversions = List.of();
    }

    private record SourceFile(String path, String content) {
    }
}
