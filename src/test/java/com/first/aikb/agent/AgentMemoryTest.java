package com.first.aikb.agent;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentMemoryTest {

    @Test
    void keepsOnlyLatestTwelveMessages() {
        AgentMemory memory = new AgentMemory(Duration.ofMinutes(30), 10, Clock.systemUTC());
        for (int i = 0; i < 13; i++) {
            memory.append("s", "user", "message-" + i);
        }
        assertEquals(12, memory.recent("s").size());
        assertEquals("message-1", memory.recent("s").get(0).content());
        assertEquals("message-12", memory.recent("s").get(11).content());
    }

    @Test
    void evictsLeastRecentlyUsedSessionAndSupportsClear() {
        AgentMemory memory = new AgentMemory(Duration.ofMinutes(30), 1, Clock.systemUTC());
        memory.append("old", "user", "a");
        memory.append("new", "user", "b");
        assertTrue(memory.recent("old").isEmpty());
        assertEquals(1, memory.sessionCount());
        memory.clear("new");
        assertTrue(memory.recent("new").isEmpty());
    }
}
