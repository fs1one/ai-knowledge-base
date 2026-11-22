package com.first.aikb.agent;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 有界短期记忆：每个会话最多 12 条，按最后访问时间过期，并以 LRU 限制总会话数。
 */
@Component
public class AgentMemory {

    public static final int MAX_MESSAGES_PER_SESSION = 12;

    private final Duration ttl;
    private final int maxSessions;
    private final Clock clock;
    private final Map<String, Session> sessions = new LinkedHashMap<>(16, 0.75f, true);

    @Autowired
    public AgentMemory(@Value("${app.agent.memory-ttl-minutes:60}") long ttlMinutes,
                       @Value("${app.agent.memory-max-sessions:100}") int maxSessions) {
        this(Duration.ofMinutes(Math.max(1, ttlMinutes)), Math.max(1, maxSessions), Clock.systemUTC());
    }

    AgentMemory(Duration ttl, int maxSessions, Clock clock) {
        this.ttl = ttl;
        this.maxSessions = maxSessions;
        this.clock = clock;
    }

    public synchronized void append(String sessionId, String role, String content) {
        validateSessionId(sessionId);
        evictExpired();
        Session session = sessions.get(sessionId);
        if (session == null) {
            if (sessions.size() >= maxSessions) {
                Iterator<String> eldest = sessions.keySet().iterator();
                if (eldest.hasNext()) {
                    eldest.next();
                    eldest.remove();
                }
            }
            session = new Session();
            sessions.put(sessionId, session);
        }
        session.entries.add(new MemoryEntry(role, content == null ? "" : content, LocalDateTime.now(clock)));
        if (session.entries.size() > MAX_MESSAGES_PER_SESSION) {
            session.entries.remove(0);
        }
        session.lastAccess = clock.instant();
    }

    public synchronized List<MemoryEntry> recent(String sessionId) {
        validateSessionId(sessionId);
        Session session = sessions.get(sessionId);
        if (session == null) {
            return List.of();
        }
        if (expired(session)) {
            sessions.remove(sessionId);
            return List.of();
        }
        session.lastAccess = clock.instant();
        return List.copyOf(session.entries);
    }

    public synchronized void clear(String sessionId) {
        validateSessionId(sessionId);
        sessions.remove(sessionId);
    }

    synchronized int sessionCount() {
        evictExpired();
        return sessions.size();
    }

    private void evictExpired() {
        sessions.values().removeIf(this::expired);
    }

    private boolean expired(Session session) {
        return Duration.between(session.lastAccess, clock.instant()).compareTo(ttl) >= 0;
    }

    private static void validateSessionId(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId 不能为空");
        }
    }

    private static final class Session {
        private final List<MemoryEntry> entries = new ArrayList<>();
        private Instant lastAccess;
    }
}
