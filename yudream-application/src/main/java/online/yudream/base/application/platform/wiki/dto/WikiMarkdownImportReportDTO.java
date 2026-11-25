package online.yudream.base.application.platform.wiki.dto;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * Markdown 批量导入报告。
 * <p>
 * 同一份结构既用于 dry-run 预演（此时 id 均为空、未写库），也用于执行结果，
 * 前端因此只有一套渲染逻辑；{@link #dryRun} 用于在结果面板上区分。
 */
@Data
@Builder
public class WikiMarkdownImportReportDTO {

    private boolean dryRun;
    private String spaceId;
    /** 知识库 slug：相对 md 链接会被改写成 /wiki/{spaceSlug}/{slugPath}，回显便于核对。 */
    private String spaceSlug;
    /** 是否在导入后发布了页面。 */
    private boolean published;
    /** 是否导入了附件（zip 内非 md 文件）。 */
    private boolean attachmentsEnabled;

    private int directoryCount;
    private int pageCount;
    private int attachmentCount;
    /** 标题回退到文件名 / 首个一级标题的页面数。 */
    private int titleFallbackCount;
    /** 未发布的页面数（publish=false 或发布失败的页面都计入）。 */
    private int unpublishedCount;

    private List<Page> pages;
    /** zip 内既不是 md 也没有视为附件导入的文件。 */
    private List<String> skippedFiles;
    /** 无法转换、已按原文保留的语法点（VuePress 容器/标签等）。 */
    private List<String> unconverted;
    /** 预演发现的问题：超出节点上限、路径冲突、编码异常等。 */
    private List<String> warnings;
    private List<Attachment> attachments;
    /** 导入后未能发布的原因（逐条），为空表示全部已发布。 */
    private List<String> publishFailures;

    @Data
    @Builder
    public static class Page {
        private String id;
        private String parentId;
        /** 原始路径（zip 内相对路径）。 */
        private String sourcePath;
        /** 目录层级对应到的知识点路径（slug 拼接）。 */
        private String path;
        private String title;
        private String slug;
        /** 标题来源：frontmatter / heading / filename。 */
        private String titleSource;
        private int sort;
        private boolean published;
        /** 该页面的语法转换记录。 */
        private List<String> conversions;
        private String error;
    }

    @Data
    @Builder
    public static class Attachment {
        /** zip 内原始路径。 */
        private String sourcePath;
        private String fileId;
        private String url;
        private boolean imported;
        private String reason;
    }
}
