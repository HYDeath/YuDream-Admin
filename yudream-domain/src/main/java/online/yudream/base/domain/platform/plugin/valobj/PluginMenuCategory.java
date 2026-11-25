package online.yudream.base.domain.platform.plugin.valobj;

import online.yudream.base.domain.common.exception.BizException;

import java.util.LinkedHashMap;
import java.util.Map;

/** 多个插件共用的最大业务类别，不属于任意单个插件。 */
public record PluginMenuCategory(String code, String name, String icon, Integer sort) {

    /** 一级菜单名称上限：图标栏标签区只容纳 5 个汉字。 */
    public static final int MAX_NAME_LENGTH = 5;

    /** 宿主内置语义分类：插件在 plugin.yml 以 code 声明，不提供「其他」兜底。 */
    private static final Map<String, PluginMenuCategory> BUILT_IN = builtIn();

    /** 已下线分类的编码别名：旧版插件清单仍声明旧编码时落到后继分类，避免复活已收敛的一级入口。 */
    private static final Map<String, String> RETIRED_ALIASES = Map.of(
            "appearance", "content",
            "play", "mc",
            "todo", "tools",
            "office", "tools",
            // 校园已下线：旧清单的通用校园入口并入社交；题库等有专属后继的插件由新版清单改写。
            "campus", "social");

    /** 已下线但必须可解析的分类：存量 sysMenu 与旧插件清单仍带这些编码，名称与图标保持稳定。 */
    private static final Map<String, PluginMenuCategory> RETIRED = retired();

    public PluginMenuCategory {
        code = code == null ? "" : code.trim();
        if (!code.matches("[a-z][a-z0-9-]{0,63}")) {
            throw new BizException("插件菜单分类编码必须为小写字母开头的字母、数字或连字符，长度不超过 64");
        }
        name = name == null || name.isBlank() ? code : name.trim();
        icon = icon == null || icon.isBlank() ? "morph:layout-grid" : icon.trim();
        sort = sort == null ? 0 : sort;
        if (displayLength(name) > MAX_NAME_LENGTH) {
            throw new BizException("插件菜单分类名称最多 " + MAX_NAME_LENGTH + " 个字：" + name);
        }
        if (icon.length() > 200) {
            throw new BizException("插件菜单分类图标过长");
        }
    }

    public static PluginMenuCategory named(String code) {
        String normalized = normalize(code);
        PluginMenuCategory builtIn = BUILT_IN.get(normalized);
        if (builtIn != null) {
            return builtIn;
        }
        // 已下线编码跟随别名落到后继分类：旧版插件仍能加载，但不会重新拉起已收敛的一级入口。
        String canonical = RETIRED_ALIASES.get(normalized);
        if (canonical != null) {
            return BUILT_IN.get(canonical);
        }
        PluginMenuCategory retired = RETIRED.get(normalized);
        if (retired != null) {
            return retired;
        }
        return new PluginMenuCategory(normalized, normalized, null, 0);
    }

    /** 内置语义分类；自定义编码返回 {@code null}，由调用方补名称、图标与排序。 */
    public static PluginMenuCategory builtIn(String code) {
        String normalized = normalize(code);
        PluginMenuCategory builtIn = BUILT_IN.get(normalized);
        return builtIn != null ? builtIn : RETIRED.get(normalized);
    }

    /**
     * 把已下线编码归一到后继分类编码；正常编码原样返回。
     * <p>{@code {code,name,icon,sort}} 对象形式声明时也必须经过这里，否则自定义写法仍会重建已下线的一级入口。</p>
     */
    public static String canonicalCode(String code) {
        String normalized = normalize(code);
        return RETIRED_ALIASES.getOrDefault(normalized, normalized);
    }

    /** 该编码是否为已下线分类（含保留可解析的 campus）。 */
    public static boolean retired(String code) {
        return RETIRED.containsKey(normalize(code));
    }

    private static String normalize(String code) {
        return code == null || code.isBlank() ? "" : code.trim();
    }

    public String menuCode() {
        return "plugin-category:" + code;
    }

    /** 一级菜单名称按 Unicode 码点计数。 */
    public static int displayLength(String value) {
        return value == null ? 0 : value.codePointCount(0, value.length());
    }

    private static Map<String, PluginMenuCategory> builtIn() {
        // 运行导航按 sort 降序排列：数值越大越靠前，宿主模块（1~2）固定在最末。
        // 一级入口收敛为 7 个：同类入口合并，不因新增插件持续扩张图标栏；段间留空便于后续插号。
        // 保留各分类原有 sort：存量 sysMenu 记录不会被 saveIfMissing 改写，改动这里只会让新老环境排序不一致。
        Map<String, PluginMenuCategory> categories = new LinkedHashMap<>();
        categories.put("mc", new PluginMenuCategory("mc", "MC", "morph:gamepad-2", 100));
        categories.put("social", new PluginMenuCategory("social", "社交", "morph:messages-square", 90));
        categories.put("content", new PluginMenuCategory("content", "内容", "morph:newspaper", 80));
        // 题库单独成栏：校园其余入口已并入社交/MC，题库是独立业务面而不是校园附属。
        categories.put("exam", new PluginMenuCategory("exam", "题库", "morph:book-open", 70));
        categories.put("client", new PluginMenuCategory("client", "客户端", "morph:monitor-down", 60));
        categories.put("trade", new PluginMenuCategory("trade", "交易", "morph:coins", 50));
        categories.put("tools", new PluginMenuCategory("tools", "工具", "morph:wrench", 40));
        return Map.copyOf(categories);
    }

    /** 已下线分类保留原名称/图标：存量 sysMenu 与旧插件清单仍能解析出稳定展示。 */
    private static Map<String, PluginMenuCategory> retired() {
        Map<String, PluginMenuCategory> categories = new LinkedHashMap<>();
        categories.put("campus", new PluginMenuCategory("campus", "校园", "morph:graduation-cap", 70));
        categories.put("appearance", new PluginMenuCategory("appearance", "外观", "morph:palette", 110));
        categories.put("play", new PluginMenuCategory("play", "娱乐", "morph:party-popper", 40));
        categories.put("todo", new PluginMenuCategory("todo", "待办", "morph:list-todo", 30));
        categories.put("office", new PluginMenuCategory("office", "办公", "i-ri:briefcase-4-line", 52));
        return Map.copyOf(categories);
    }
}
