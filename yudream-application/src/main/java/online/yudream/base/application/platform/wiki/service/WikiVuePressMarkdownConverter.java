package online.yudream.base.application.platform.wiki.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 旧 VuePress 站点 Markdown → 宿主 Wiki 渲染器（md-editor-v3）可安全表达的写法。
 * <p>
 * 设计约束（迁移时必须守住）：
 * <ul>
 *   <li>代码围栏内的内容一字不改：旧文档里有 {@code <hexoPostRenderEscape>} 这类尖括号伪标签
 *       和十六进制颜色标记，任何「解包/反转义」都会把配置示例改坏。</li>
 *   <li>md-editor-v3 只内置 markdown-it + sub/sup/image-figures，<b>没有</b>容器插件，
 *       所以 {@code ::: tip} 不能原样透传（会渲染成字面量）。这里按语义降级为
 *       blockquote 提示块（渲染器天然支持、且消毒白名单已放行 blockquote），
 *       {@code ::: details} 降级为原生 {@code <details><summary>}（消毒白名单已放行）。</li>
 *   <li>tabs/tab 没有等价的可交互组件，降级为带小标题的普通章节，并记入转换报告。</li>
 * </ul>
 * 全部方法为静态纯函数，便于单测覆盖而不依赖 Spring。
 */
public final class WikiVuePressMarkdownConverter {

    /** 提示块类型 → (标题, 语义)。降级为 blockquote 第一行的粗体标题。 */
    private static final List<String> TIP_TYPES = List.of("tip", "info", "note", "important", "hint");
    private static final List<String> WARNING_TYPES = List.of("warning", "caution", "attention");
    private static final List<String> DANGER_TYPES = List.of("danger", "error", "bug", "failure");

    private static final Pattern CONTAINER_OPEN = Pattern.compile("^\\s*:{3,}\\s*([A-Za-z][\\w-]*)\\s*(.*)$");
    private static final Pattern CONTAINER_CLOSE = Pattern.compile("^\\s*:{3,}\\s*$");
    private static final Pattern FENCE_OPEN = Pattern.compile("^\\s*(`{3,}|~{3,})(.*)$");
    private static final Pattern HEADING = Pattern.compile("^\\s{0,3}#{1,6}\\s+(.+?)\\s*#*\\s*$");
    private static final Pattern IMAGE = Pattern.compile("!\\[([^\\]]*)\\]\\(\\s*([^)\\s]+)(\\s+\"[^\"]*\"\\s*)?\\)");
    private static final Pattern MD_LINK = Pattern.compile("(?<!!)\\[([^\\]]*)\\]\\(\\s*([^)\\s]+)(\\s+\"[^\"]*\"\\s*)?\\)");
    private static final Pattern HTML_IMG = Pattern.compile("<img\\b[^>]*?\\bsrc\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>", Pattern.CASE_INSENSITIVE);
    /** VuePress 自定义组件（Badge/ClientOnly/CodeGroup 等）在宿主没有对应实现。 */
    private static final Pattern VUE_COMPONENT = Pattern.compile("<([A-Z][\\w]*)[^>]*/?>");

    private WikiVuePressMarkdownConverter() {
    }

    /** 一次转换的结果：正文 + 逐条转换记录 + 未转换清单。 */
    public record Result(String markdown, List<String> conversions, List<String> unconverted) {
    }

    /** 相对链接改写钩子：入参为原始引用，返回改写结果（null 表示保持原样）。 */
    public interface LinkRewriter extends Function<String, String> {
    }

    /**
     * 转换一篇文档正文。
     *
     * @param body          原始正文（不含 frontmatter）
     * @param linkRewriter  相对链接/图片改写；可为 null
     */
    public static Result convert(String body, LinkRewriter linkRewriter) {
        String source = body == null ? "" : body;
        List<String> conversions = new ArrayList<>();
        List<String> unconverted = new ArrayList<>();

        String containers = convertContainers(source, conversions, unconverted);
        String links = rewriteLinks(containers, linkRewriter);
        detectUnsupportedComponents(links, unconverted);

        return new Result(links, conversions, unconverted);
    }

    /**
     * VuePress 容器转换。逐行扫描并跟踪代码围栏状态，围栏内原样输出。
     * <p>
     * 嵌套容器按栈处理：VuePress 允许容器套容器，直接按行匹配会错配闭合标签。
     */
    static String convertContainers(String source, List<String> conversions, List<String> unconverted) {
        String[] lines = source.split("\r?\n", -1);
        List<String> out = new ArrayList<>(lines.length + 8);
        List<String> stack = new ArrayList<>();
        boolean inFence = false;
        String fenceMarker = "";
        boolean tabsNoted = false;

        for (String line : lines) {
            if (!inFence) {
                Matcher fence = FENCE_OPEN.matcher(line);
                if (fence.matches()) {
                    inFence = true;
                    fenceMarker = fence.group(1);
                    out.add(line);
                    continue;
                }
            }
            else {
                String trimmed = line.trim();
                if (isFenceClose(trimmed, fenceMarker)) {
                    inFence = false;
                    out.add(line);
                    continue;
                }
                out.add(line);
                continue;
            }

            Matcher open = CONTAINER_OPEN.matcher(line);
            if (open.matches()) {
                // 报告里回显原始写法（大小写保持），匹配一律用小写
                String writtenType = open.group(1);
                String rawType = writtenType.toLowerCase(Locale.ROOT);
                String info = open.group(2) == null ? "" : open.group(2).trim();
                if ("tabs".equals(rawType)) {
                    stack.add("tabs");
                    if (!tabsNoted) {
                        conversions.add(":::tabs 降级为「标签页：N」章节（宿主无对应交互组件）");
                        tabsNoted = true;
                    }
                    continue;
                }
                if ("tab".equals(rawType)) {
                    stack.add("tab");
                    String label = stripContainerInfo(info);
                    out.add("");
                    out.add("### " + (label.isBlank() ? "标签页" : label));
                    out.add("");
                    conversions.add(":::tab 降级为三级标题（宿主无对应交互组件）");
                    continue;
                }
                if ("details".equals(rawType)) {
                    stack.add("details");
                    String label = stripContainerInfo(info);
                    out.add("<details>");
                    out.add("<summary>" + (label.isBlank() ? "展开查看" : label) + "</summary>");
                    out.add("");
                    conversions.add(":::details 转换为原生 <details> 折叠块");
                    continue;
                }
                String tip = tipKind(rawType);
                if (tip != null) {
                    stack.add("tip");
                    String label = stripContainerInfo(info);
                    out.add("");
                    out.add("> **" + tip + (label.isBlank() ? "" : "： " + label) + "**");
                    out.add(">");
                    conversions.add(":::" + rawType + " 转换为提示块（blockquote）");
                    continue;
                }
                // 未知容器：保留原样并报告，避免悄悄吃掉内容
                unconverted.add("未知容器 :::" + writtenType + "（按原文保留）");
                out.add(line);
                continue;
            }

            if (CONTAINER_CLOSE.matcher(line).matches() && !stack.isEmpty()) {
                String closed = stack.remove(stack.size() - 1);
                if ("details".equals(closed)) {
                    out.add("");
                    out.add("</details>");
                }
                else if ("tip".equals(closed)) {
                    out.add("");
                }
                continue;
            }

            // 提示块内部空行必须保持「>」前缀，否则 blockquote 会被截断
            if (!stack.isEmpty() && "tip".equals(stack.get(stack.size() - 1))) {
                out.add(line.isBlank() ? ">" : "> " + line);
                continue;
            }
            out.add(line);
        }

        // 未闭合容器：补齐闭合，避免输出半截结构
        while (!stack.isEmpty()) {
            String closed = stack.remove(stack.size() - 1);
            if ("details".equals(closed)) {
                out.add("");
                out.add("</details>");
                unconverted.add(":::details 未闭合（已自动补齐）");
            }
            else if ("tip".equals(closed)) {
                out.add("");
            }
            else if ("tabs".equals(closed) || "tab".equals(closed)) {
                unconverted.add(":::" + closed + " 未闭合（已自动补齐）");
            }
        }
        return String.join("\n", out);
    }

    /** 是否是代码围栏的结束行：整行只有同种围栏字符，且不短于开启时的长度。 */
    static boolean isFenceClose(String trimmed, String marker) {
        if (trimmed.length() < marker.length()) {
            return false;
        }
        char first = marker.charAt(0);
        for (int index = 0; index < trimmed.length(); index++) {
            if (trimmed.charAt(index) != first) {
                return false;
            }
        }
        return true;
    }

    private static String tipKind(String rawType) {
        if (TIP_TYPES.contains(rawType)) {
            return "提示";
        }
        if (WARNING_TYPES.contains(rawType)) {
            return "注意";
        }
        if (DANGER_TYPES.contains(rawType)) {
            return "警告";
        }
        return null;
    }

    /** 去掉 VuePress 容器行上的标题与附加属性：{title="xx" open} 之类。 */
    private static String stripContainerInfo(String info) {
        if (info == null || info.isBlank()) {
            return "";
        }
        String value = info;
        Matcher title = Pattern.compile("title\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')").matcher(value);
        if (title.find()) {
            return (title.group(1) != null ? title.group(1) : title.group(2)).trim();
        }
        // 没有 title 属性时，去掉 {open} 这类属性块；若整行只剩属性（如 "active"）则视为没有标题
        String plain = value.replaceAll("\\{[^}]*}", "").trim();
        if (plain.isEmpty() || plain.startsWith("=") || plain.matches("[A-Za-z-]+")) {
            return "";
        }
        return plain;
    }

    /**
     * 相对链接改写。只处理「不是外链、不是锚点、不是绝对路径、不是站内 API 地址」的引用；
     * 改写器返回 null 时保持原文。围栏内的内容不处理——先按围栏切块。
     */
    static String rewriteLinks(String source, LinkRewriter rewriter) {
        if (rewriter == null) {
            return source;
        }
        StringBuilder builder = new StringBuilder(source.length() + 64);
        for (Segment segment : splitByFence(source)) {
            if (segment.fenced()) {
                builder.append(segment.text());
                continue;
            }
            builder.append(rewriteImages(segment.text(), rewriter));
        }
        return builder.toString();
    }

    private static String rewriteImages(String text, LinkRewriter rewriter) {
        String images = replace(IMAGE, text, (matcher) -> {
            String target = matcher.group(2);
            String rewritten = safeRewrite(rewriter, target);
            if (rewritten == null) {
                return null;
            }
            return "![" + matcher.group(1) + "](" + rewritten + (matcher.group(3) == null ? "" : matcher.group(3)) + ")";
        });
        String htmlImages = replace(HTML_IMG, images, (matcher) -> {
            String rewritten = safeRewrite(rewriter, matcher.group(1));
            if (rewritten == null) {
                return null;
            }
            // 只替换 src 的值，不碰标签里的其他属性（width/alt 可能与路径同文）
            int start = matcher.start(1) - matcher.start();
            int end = matcher.end(1) - matcher.start();
            String tag = matcher.group(0);
            return tag.substring(0, start) + rewritten + tag.substring(end);
        });
        return replace(MD_LINK, htmlImages, (matcher) -> {
            String target = matcher.group(2);
            String rewritten = safeRewrite(rewriter, target);
            if (rewritten == null) {
                return null;
            }
            return "[" + matcher.group(1) + "](" + rewritten + (matcher.group(3) == null ? "" : matcher.group(3)) + ")";
        });
    }

    private static String safeRewrite(LinkRewriter rewriter, String target) {
        try {
            return rewriter.apply(target);
        }
        catch (RuntimeException error) {
            return null;
        }
    }

    private interface Replacement {
        String apply(Matcher matcher);
    }

    private static String replace(Pattern pattern, String text, Replacement replacement) {
        Matcher matcher = pattern.matcher(text);
        StringBuilder builder = new StringBuilder(text.length());
        while (matcher.find()) {
            String swapped = replacement.apply(matcher);
            matcher.appendReplacement(builder, Matcher.quoteReplacement(swapped == null ? matcher.group(0) : swapped));
        }
        matcher.appendTail(builder);
        return builder.toString();
    }

    /** 是否是站内相对引用（需要改写）。外链、锚点、绝对路径、协议地址一律不动。 */
    public static boolean isRelativeReference(String target) {
        if (target == null || target.isBlank()) {
            return false;
        }
        String value = target.trim();
        if (value.startsWith("#") || value.startsWith("/") || value.startsWith("//")) {
            return false;
        }
        if (value.startsWith("mailto:") || value.startsWith("tel:") || value.startsWith("data:")) {
            return false;
        }
        return !value.matches("^[A-Za-z][A-Za-z0-9+.-]*:.*$");
    }

    /** 从正文提取第一个一级标题作为标题回退来源。 */
    public static String firstHeading(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        for (Segment segment : splitByFence(body)) {
            if (segment.fenced()) {
                continue;
            }
            for (String line : segment.text().split("\r?\n", -1)) {
                Matcher matcher = HEADING.matcher(line);
                if (matcher.matches()) {
                    String value = matcher.group(1).trim();
                    // 去掉标题里的行内代码与链接语法，避免标题字段带 Markdown 标记
                    value = value.replaceAll("`([^`]*)`", "$1")
                            .replaceAll("!?\\[([^\\]]*)]\\([^)]*\\)", "$1")
                            .trim();
                    return value.length() > 120 ? value.substring(0, 120) : value;
                }
            }
        }
        return "";
    }

    /** 扫描正文里宿主没有实现的 Vue 自定义组件（只报告，不改写）。 */
    static void detectUnsupportedComponents(String source, List<String> unconverted) {
        for (Segment segment : splitByFence(source)) {
            if (segment.fenced()) {
                continue;
            }
            Matcher matcher = VUE_COMPONENT.matcher(segment.text());
            while (matcher.find()) {
                String name = matcher.group(1);
                String message = "VuePress 组件 <" + name + "> 无法转换（按原文保留）";
                if (!unconverted.contains(message)) {
                    unconverted.add(message);
                }
            }
        }
    }

    /** 按代码围栏切块：fenced=true 的段落保证一字不改。 */
    static List<Segment> splitByFence(String source) {
        List<Segment> segments = new ArrayList<>();
        String[] lines = (source == null ? "" : source).split("\r?\n", -1);
        StringBuilder plain = new StringBuilder();
        StringBuilder fenced = new StringBuilder();
        boolean inFence = false;
        String marker = "";
        for (int index = 0; index < lines.length; index++) {
            String line = lines[index];
            boolean last = index == lines.length - 1;
            if (!inFence) {
                Matcher fence = FENCE_OPEN.matcher(line);
                if (fence.matches()) {
                    if (!plain.isEmpty()) {
                        segments.add(new Segment(plain.toString(), false));
                        plain.setLength(0);
                    }
                    inFence = true;
                    marker = fence.group(1);
                    fenced.append(line);
                    if (!last) {
                        fenced.append('\n');
                    }
                    continue;
                }
                plain.append(line);
                if (!last) {
                    plain.append('\n');
                }
            }
            else {
                fenced.append(line);
                if (!last) {
                    fenced.append('\n');
                }
                String trimmed = line.trim();
                if (isFenceClose(trimmed, marker)) {
                    inFence = false;
                    segments.add(new Segment(fenced.toString(), true));
                    fenced.setLength(0);
                }
            }
        }
        if (!fenced.isEmpty()) {
            segments.add(new Segment(fenced.toString(), true));
        }
        if (!plain.isEmpty()) {
            segments.add(new Segment(plain.toString(), false));
        }
        return segments;
    }

    record Segment(String text, boolean fenced) {
    }
}
