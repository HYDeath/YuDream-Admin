package online.yudream.base.plugin.spi.system.command;

import online.yudream.base.plugin.spi.system.messaging.PluginEvent;

import java.util.List;
import java.util.function.Predicate;

public interface PluginCommandService {
    List<PluginCommandInfo> listAccessible(Long userId);

    /**
     * 从其它消息宿主发布一个已注册插件命令。旧宿主实现无需升级：默认实现不做任何事，
     * 新宿主会把调用交给运行时命令总线并复用权限、匿名和插件启用状态检查。
     */
    default void publish(PluginEvent event, String command, List<String> arguments, Long userId,
                         Predicate<String> permissionChecker) {
    }
}
