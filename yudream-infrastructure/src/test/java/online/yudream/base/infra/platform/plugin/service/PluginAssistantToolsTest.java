package online.yudream.base.infra.platform.plugin.service;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import online.yudream.base.domain.common.exception.BizException;
import online.yudream.base.domain.platform.ai.valobj.AiAgentToolCall;
import online.yudream.base.plugin.spi.system.ai.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginAssistantToolsTest {
    @Test
    void usesWebsiteActorAcrossThreadsAndStopsAfterPluginUnload() throws Exception {
        var registry = new PluginAiToolRegistry();
        AutoCloseable registration = registry.register("sample", tool("sample.read", PluginAiToolRisk.READ));
        var gateway = new PluginAgentToolGateway(registry);
        assertTrue(gateway.assistantTools(42L, List.of()).isEmpty());
        var bound = gateway.assistantTools(42L, List.of("sample:view")).getFirst();
        var result = CompletableFuture.supplyAsync(() -> bound.execute(new AiAgentToolCall("sample.read", Map.of()))).join();
        assertEquals("42", result.payload().get("owner"));
        assertEquals("", result.payload().get("group"));
        assertFalse(bound.pluginProvided(), "官网工具已显式绑定用户身份，不要求 QQ 会话上下文");
        registration.close();
        assertThrows(BizException.class, () -> bound.execute(new AiAgentToolCall("sample.read", Map.of())));
    }

    @Test
    void doesNotExposeWriteOrConfirmationToolsAndCatalogCannotExecute() {
        var registry = new PluginAiToolRegistry();
        registry.register("sample", tool("sample.write", PluginAiToolRisk.WRITE));
        registry.register("sample", tool("sample.read", PluginAiToolRisk.READ));
        var gateway = new PluginAgentToolGateway(registry);
        var catalog = gateway.assistantTools(null, List.of("sample:view"));
        assertEquals(List.of("sample.read"), catalog.stream().map(tool -> tool.descriptor().name()).toList());
        assertThrows(BizException.class, () -> catalog.getFirst().execute(new AiAgentToolCall("sample.read", Map.of())));
    }

    private static PluginAiTool tool(String name, PluginAiToolRisk risk) {
        return new PluginAiTool() {
            @Override public PluginAiToolDescriptor descriptor() {
                return new PluginAiToolDescriptor(name, "查询我的数据", "查询当前用户", "sample:view", risk, false, Set.of("MENTION"), Map.of());
            }
            @Override public PluginAiToolResult execute(PluginAiExecutionContext context, PluginAiToolCall call) {
                return new PluginAiToolResult("read", "已读取", Map.of("owner", context.userId().toString(), "group", context.channelId()));
            }
        };
    }
}
