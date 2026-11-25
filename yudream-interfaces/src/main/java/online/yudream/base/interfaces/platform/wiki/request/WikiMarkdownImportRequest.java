package online.yudream.base.interfaces.platform.wiki.request;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 批量导入 Markdown（已解包形式）：前端目录选择或脚本直接提交 [{path, content}]。
 * <p>
 * zip 上传走同名端点的 multipart 变体，两者共用 WikiMarkdownImportCmd。
 */
@Data
public class WikiMarkdownImportRequest {

    /**
     * 知识库 ID；由路径 /spaces/{spaceId}/import/markdown 提供，请求体可省略。
     * 保留该字段只为兼容脚本直连时显式传值，校验以路径为准（controller 读到路径值后覆盖）。
     */
    private String spaceId;
    /** 挂载父目录；为空表示导入到知识库根。 */
    private String parentId;
    /** 预演：只返回将建多少目录/页面，不写库。 */
    private boolean dryRun;
    /** 导入后直接发布；页面数超过单批上限时会降级为只落草稿。 */
    private boolean publish;
    /** 是否导入 zip 内非 md 文件作为附件，默认 true。 */
    private boolean importAttachments = true;
    /** 文本编码，默认 UTF-8（旧站点的 GBK 文档可显式指定）。 */
    private String encoding;

    private List<File> files = new ArrayList<>();

    @Data
    public static class File {
        /** 相对路径，例如 docs/2.guide/1.intro.md。 */
        private String path;
        private String content;
    }
}
