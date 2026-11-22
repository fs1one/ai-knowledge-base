package com.first.aikb.agent;

import com.first.aikb.entity.AgentNote;
import com.first.aikb.mapper.AgentNoteMapper;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 将总结或用户指定内容保存为会话笔记，数据库主键由 MyBatis-Plus 回填。
 */
@Component
public class WriteNoteTool implements AgentTool {

    private final AgentNoteMapper agentNoteMapper;

    public WriteNoteTool(AgentNoteMapper agentNoteMapper) {
        this.agentNoteMapper = agentNoteMapper;
    }

    @Override
    public String name() {
        return "write_note";
    }

    @Override
    public String description() {
        return "保存一条包含标题、内容和 sessionId 的持久化笔记";
    }

    @Override
    public Map<String, Object> inputSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "sessionId", Map.of("type", "string"),
                        "title", Map.of("type", "string", "maxLength", 200),
                        "content", Map.of("type", "string")),
                "required", List.of("sessionId", "title", "content"),
                "additionalProperties", false);
    }

    @Override
    public Object execute(Map<String, Object> arguments) {
        String sessionId = KnowledgeSearchTool.requiredText(arguments, "sessionId");
        String title = KnowledgeSearchTool.requiredText(arguments, "title");
        String content = KnowledgeSearchTool.requiredText(arguments, "content");
        if (title.length() > 200) {
            throw new IllegalArgumentException("title 不能超过 200 个字符");
        }

        AgentNote note = new AgentNote();
        note.setSessionId(sessionId);
        note.setTitle(title);
        note.setContent(content);
        note.setCreatedAt(LocalDateTime.now());
        agentNoteMapper.insert(note);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("noteId", note.getId());
        result.put("sessionId", note.getSessionId());
        result.put("title", note.getTitle());
        return result;
    }
}
