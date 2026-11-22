package com.first.aikb.controller;

import com.first.aikb.agent.McpService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Streamable HTTP 风格的单 POST 端点；本实现直接返回 JSON，不声明 SSE 或会话管理能力。
 */
@RestController
public class McpController {

    private final McpService mcpService;

    public McpController(McpService mcpService) {
        this.mcpService = mcpService;
    }

    @PostMapping(value = "/mcp", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> handle(@RequestBody(required = false) Object request) {
        Map<String, Object> response = mcpService.handle(request);
        return response == null ? ResponseEntity.accepted().build() : ResponseEntity.ok(response);
    }
}
