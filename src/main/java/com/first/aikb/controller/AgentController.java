package com.first.aikb.controller;

import com.first.aikb.agent.AgentChatRequest;
import com.first.aikb.agent.AgentMemory;
import com.first.aikb.agent.AgentResponse;
import com.first.aikb.agent.AgentService;
import com.first.aikb.agent.MemoryEntry;
import com.first.aikb.agent.ToolDescriptor;
import com.first.aikb.agent.ToolExecutor;
import com.first.aikb.common.Result;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private final AgentService agentService;
    private final ToolExecutor toolExecutor;
    private final AgentMemory memory;

    public AgentController(AgentService agentService, ToolExecutor toolExecutor, AgentMemory memory) {
        this.agentService = agentService;
        this.toolExecutor = toolExecutor;
        this.memory = memory;
    }

    @PostMapping("/chat")
    public Result<AgentResponse> chat(@RequestBody AgentChatRequest request) {
        return Result.ok(agentService.chat(request));
    }

    @GetMapping("/tools")
    public Result<List<ToolDescriptor>> tools() {
        return Result.ok(toolExecutor.descriptors());
    }

    @GetMapping("/memory/{sessionId}")
    public Result<List<MemoryEntry>> memory(@PathVariable String sessionId) {
        return Result.ok(memory.recent(sessionId));
    }

    @DeleteMapping("/memory/{sessionId}")
    public Result<Map<String, Object>> clearMemory(@PathVariable String sessionId) {
        memory.clear(sessionId);
        return Result.ok(Map.of("sessionId", sessionId, "cleared", true));
    }
}
