package online.yudream.base.application.platform.wiki.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 旧 VuePress 正文 → 宿主渲染器的转换回归。
 * <p>
 * 重点是两类「不许动」：代码围栏里的内容（旧文档有尖括号伪标签与十六进制颜色）必须一字不改；
 * 认不出的语法必须留在原文里并进报告，不能悄悄吃掉内容。
 */
class WikiVuePressMarkdownConverterTest {

    @Test
    void convertsTipContainerToBlockquote() {
        String source = "::: tip 注意事项\n第一行\n\n第二行\n:::";
        WikiVuePressMarkdownConverter.Result result =
                WikiVuePressMarkdownConverter.convert(source, null);

        assertTrue(result.markdown().contains("> **提示： 注意事项**"), result.markdown());
        assertTrue(result.markdown().contains("> 第一行"), result.markdown());
        // 空行必须保持 ">"，否则 blockquote 被截成两段
        assertTrue(result.markdown().contains(">\n> 第二行"), result.markdown());
        assertFalse(result.markdown().contains(":::"));
    }

    @Test
    void convertsDetailsToNativeDetailsBlock() {
        String source = "::: details 点击展开\n内容\n:::";
        WikiVuePressMarkdownConverter.Result result =
                WikiVuePressMarkdownConverter.convert(source, null);

        assertTrue(result.markdown().contains("<details>"));
        assertTrue(result.markdown().contains("<summary>点击展开</summary>"));
        assertTrue(result.markdown().contains("</details>"));
        assertTrue(result.markdown().contains("内容"));
    }

    @Test
    void convertsTabsAndTabToHeadings() {
        String source = "::: tabs\n== 安装\n步骤一\n== 配置\n步骤二\n:::";
        WikiVuePressMarkdownConverter.Result result =
                WikiVuePressMarkdownConverter.convert(source, null);

        assertTrue(result.markdown().contains("步骤一"));
        assertTrue(result.markdown().contains("步骤二"));
        assertFalse(result.markdown().contains(":::"));
        assertTrue(result.conversions().stream().anyMatch(item -> item.contains("tabs")));
    }

    @Test
    void keepsCodeFenceContentByteIdentical() {
        // 旧站点里的配置示例：尖括号伪标签 + 十六进制色值 + 看起来像容器的行
        String fenced = "```yaml\n<hexoPostRenderEscape>\ncolor: #ff00aa\n::: tip 这不是容器\n```";
        String source = "前言\n\n" + fenced + "\n\n::: warning 真的容器\n正文\n:::";

        WikiVuePressMarkdownConverter.Result result =
                WikiVuePressMarkdownConverter.convert(source, null);

        assertTrue(result.markdown().contains(fenced), result.markdown());
        assertTrue(result.markdown().contains("> **注意： 真的容器**"), result.markdown());
    }

    @Test
    void leavesUnknownContainersAndComponentsInPlaceAndReportsThem() {
        String source = "::: unknownType\n内容\n:::\n\n<Badge text=\"beta\" />";
        WikiVuePressMarkdownConverter.Result result =
                WikiVuePressMarkdownConverter.convert(source, null);

        assertTrue(result.markdown().contains("::: unknownType"));
        assertTrue(result.markdown().contains("<Badge"));
        assertTrue(result.unconverted().stream().anyMatch(item -> item.contains("unknownType")));
        assertTrue(result.unconverted().stream().anyMatch(item -> item.contains("Badge")));
    }

    @Test
    void rewritesOnlyRelativeReferences() {
        Map<String, String> images = Map.of("guide/a.png", "/api/files/12/content");
        WikiVuePressMarkdownConverter.LinkRewriter rewriter = target -> {
            if (!WikiVuePressMarkdownConverter.isRelativeReference(target)) {
                return null;
            }
            return switch (target) {
                case "a.png", "./a.png" -> images.get("guide/a.png");
                case "../b.md" -> "/wiki/docs/b";
                default -> null;
            };
        };
        String source = "![图](a.png) [链接](../b.md) [外链](https://example.com) [锚](#top) ![绝对](/assets/x.png)";

        String converted = WikiVuePressMarkdownConverter.rewriteLinks(source, rewriter);

        assertTrue(converted.contains("![图](/api/files/12/content)"), converted);
        assertTrue(converted.contains("[链接](/wiki/docs/b)"), converted);
        // 外链、锚点、绝对路径一律不动
        assertTrue(converted.contains("(https://example.com)"), converted);
        assertTrue(converted.contains("(#top)"), converted);
        assertTrue(converted.contains("(/assets/x.png)"), converted);
    }

    @Test
    void fencedCodeIsExemptFromLinkRewriting() {
        String source = "```md\n![图](a.png)\n```\n\n![图](a.png)";
        String converted = WikiVuePressMarkdownConverter.rewriteLinks(source, target -> "/rewritten");
        assertEquals("```md\n![图](a.png)\n```\n\n![图](/rewritten)", converted);
    }

    @Test
    void fallsBackToFirstHeadingAndStripsInlineMarkup() {
        assertEquals("安装 Minecraft 客户端",
                WikiVuePressMarkdownConverter.firstHeading("\n\n# 安装 `Minecraft` 客户端\n正文"));
        // 只有代码围栏里的一级标题不算页面标题
        assertEquals("", WikiVuePressMarkdownConverter.firstHeading("```md\n# 注释\n```"));
    }

    @Test
    void nestedContainersCloseInOrder() {
        String source = "::: tip 外层\n::: warning 内层\n内容\n:::\n:::\n尾声";
        WikiVuePressMarkdownConverter.Result result =
                WikiVuePressMarkdownConverter.convert(source, null);

        assertTrue(result.markdown().contains("尾声"));
        assertTrue(result.markdown().contains("内容"));
        assertFalse(result.markdown().contains(":::"));
    }

    @Test
    void naturalOrderKeepsNumericPrefixOrder() {
        List<String> sorted = new java.util.ArrayList<>(List.of("10.api.md", "2.guide.md", "1.intro.md"));
        sorted.sort(WikiMarkdownImportAppService::compareNatural);
        assertEquals(List.of("1.intro.md", "2.guide.md", "10.api.md"), sorted);
    }
}
