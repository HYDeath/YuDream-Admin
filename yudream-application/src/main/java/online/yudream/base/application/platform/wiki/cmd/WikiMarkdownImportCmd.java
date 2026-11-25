package online.yudream.base.application.platform.wiki.cmd;

import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 批量导入 Markdown（旧 VuePress 站点迁移）命令。
 * <p>
 * 两种输入二选一：{@link #archiveBytes} 为 .md 目录打包的 zip；{@link #entries} 为
 * [{path, content}] 结构的已解包列表（前端目录选择或脚本直接提交时使用）。
 * 两条都以 {@code path} 的目录层级作为建目录依据。
 */
@Data
public class WikiMarkdownImportCmd implements Serializable {

    private Long spaceId;
    /** 挂载父目录；为空表示导入到知识库根。 */
    private Long parentId;
    /** 只做预演：返回将建多少目录/页面、哪些缺标题、哪些语法无法转换，不写库。 */
    private boolean dryRun;
    /** 导入后直接发布（会建版本并写检索索引），默认只落草稿。 */
    private boolean publish;
    /** 是否把 zip 里的非 md 文件作为附件导入（默认 true）；关闭后只报告未导入清单。 */
    private boolean importAttachments = true;
    /** 文本编码，默认 UTF-8；旧站点若为 GBK 可显式指定。 */
    private String encoding;

    /** zip 包内容。 */
    private byte[] archiveBytes;
    /** 已解包的文件条目。 */
    private List<Entry> entries = new ArrayList<>();

    @Data
    public static class Entry implements Serializable {
        /** 相对路径，允许使用 / 或 \ 分隔，例如 docs/2.guide/1.intro.md。 */
        private String path;
        /** 文本内容（仅 md 有意义）。 */
        private String content;
        /**
         * 原始字节。zip 解包时保留原文（附件是二进制，不能走 String 中转），
         * 走 [{path, content}] 的调用方留空即可——附件会按 UTF-8 文本处理。
         */
        private byte[] bytes;
    }
}
