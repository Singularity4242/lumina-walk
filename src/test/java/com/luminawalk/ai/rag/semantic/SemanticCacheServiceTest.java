package com.luminawalk.ai.rag.semantic;

import com.luminawalk.ai.agent.intent.IntentPlan;
import com.luminawalk.ai.agent.intent.IntentType;
import com.luminawalk.ai.config.AiAgentProperties;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.document.Document;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;

class SemanticCacheServiceTest {
    @Test
    void cachesOnlyContextFreeGeneralPhotographyAdvice() {
        SemanticCacheService cache = new SemanticCacheService(new AiAgentProperties(), mock(VectorStore.class));
        IntentPlan general = new IntentPlan(List.of(IntentType.GENERAL_PHOTOGRAPHY), null, null, null,
                null, null, false, "DEFAULT", 5, List.of());
        IntentPlan place = new IntentPlan(List.of(IntentType.PLACE_DISCOVERY), "杭州", "人像", null,
                null, null, false, "DEFAULT", 5, List.of());

        assertTrue(cache.isCacheable("光线太暗怎么调整光圈", null, null, false, general));
        assertFalse(cache.isCacheable("推荐杭州的人像地点", null, null, false, place));
        assertFalse(cache.isCacheable("推荐杭州的人像地点", null, null, false, general));
        assertFalse(cache.isCacheable("光线太暗怎么调整光圈", null, null, true, general));
    }

    @Test
    void ignoresLegacyCachedAnswerWithoutGeneralIntentMarker() {
        VectorStore vectorStore = mock(VectorStore.class);
        when(vectorStore.similaritySearch(any(org.springframework.ai.vectorstore.SearchRequest.class)))
                .thenReturn(List.of(new Document("光圈问题", java.util.Map.of("answer", "旧答案"))));
        SemanticCacheService cache = new SemanticCacheService(new AiAgentProperties(), vectorStore);

        assertNull(cache.findCachedAnswer("光圈问题"));
    }
}
