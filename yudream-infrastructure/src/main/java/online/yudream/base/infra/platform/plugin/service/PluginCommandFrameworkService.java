package online.yudream.base.infra.platform.plugin.service;

import lombok.RequiredArgsConstructor;
import online.yudream.base.application.system.user.service.PermissionAppService;
import online.yudream.base.plugin.spi.system.command.PluginCommandInfo;
import online.yudream.base.plugin.spi.system.command.PluginCommandService;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.function.Predicate;

@Service
@RequiredArgsConstructor
public class PluginCommandFrameworkService implements PluginCommandService {
    private final ObjectProvider<JarPluginRuntimeGateway> pluginRuntimeGateway;
    private final PermissionAppService permissionAppService;

    @Override
    public List<PluginCommandInfo> listAccessible(Long userId) {
        List<String> permissions = userId == null ? List.of() : permissionAppService.getUserPermissions(userId);
        return pluginRuntimeGateway.getObject().commands().stream()
                .filter(command -> command.allowAnonymous() || userId != null)
                .filter(command -> command.permission() == null || command.permission().isBlank()
                        || permissions.contains("*") || permissions.contains(command.permission()))
                .map(command -> new PluginCommandInfo(command.pluginCode(), command.code(), command.command(),
                        command.name(), command.permission(), command.description(), command.allowAnonymous()))
                .toList();
    }

    @Override
    public void publish(PluginEvent event, String command, List<String> arguments, Long userId,
                        Predicate<String> permissionChecker) {
        Predicate<String> checker = permissionChecker;
        if (checker == null) {
            List<String> permissions = userId == null ? List.of() : permissionAppService.getUserPermissions(userId);
            checker = permission -> permissions.contains("*") || permissions.contains(permission);
        }
        pluginRuntimeGateway.getObject().publishCommand(event, command, arguments, userId,
                checker);
    }
}
