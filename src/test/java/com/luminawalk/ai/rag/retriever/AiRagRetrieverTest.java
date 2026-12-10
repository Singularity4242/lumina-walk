package com.luminawalk.ai.rag.retriever;

import com.luminawalk.ai.config.AiAgentProperties;
import com.luminawalk.ai.dto.KnowledgeHitDTO;
import com.luminawalk.ai.rag.AiMetadataConstants;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class AiRagRetrieverTest {

    @Test
    void shouldPreferKnowledgeFallbackWhenVectorHitIsIrrelevant() {
        VectorStore knowledgeVectorStore = mock(VectorStore.class);
        when(knowledgeVectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(
                new Document("tech-1", "技术方案：缓存穿透解决方法是缓存空对象或布隆过滤器。", Map.of(
                        AiMetadataConstants.SOURCE_ID, "tech-1"
                ))
        ));

        AiRagRetriever retriever = newRetriever(knowledgeVectorStore);

        List<KnowledgeHitDTO> hits = retriever.searchKnowledge("秒杀优惠券超时多久关单");

        assertFalse(hits.isEmpty());
        assertTrue(hits.get(0).getContent().contains("秒杀优惠券"));
        assertTrue(hits.get(0).getContent().contains("15 分钟"));
        assertFalse(hits.stream().anyMatch(hit -> "tech-1".equals(hit.getSourceId())));
    }

    @Test
    void shouldFallbackToKnowledgeFileWhenVectorStoreReturnsNothing() {
        VectorStore knowledgeVectorStore = mock(VectorStore.class);
        when(knowledgeVectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        AiRagRetriever retriever = newRetriever(knowledgeVectorStore);

        List<KnowledgeHitDTO> hits = retriever.searchKnowledge("秒杀优惠券超时多久关单");

        assertFalse(hits.isEmpty());
        assertTrue(hits.get(0).getContent().contains("超时订单自动关闭并释放库存"));
    }

    @Test
    void shouldKeepVectorHitsWhenFallbackHasNoMatch() {
        VectorStore knowledgeVectorStore = mock(VectorStore.class);
        when(knowledgeVectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(
                new Document("intro-1", "布隆过滤器用于判断元素是否可能存在。", Map.of(
                        AiMetadataConstants.SOURCE_ID, "intro-1"
                ))
        ));

        AiRagRetriever retriever = newRetriever(knowledgeVectorStore);

        List<KnowledgeHitDTO> hits = retriever.searchKnowledge("布隆过滤器");

        assertEquals(1, hits.size());
        assertEquals("intro-1", hits.get(0).getSourceId());
        assertTrue(hits.get(0).getContent().contains("元素是否可能存在"));
    }

    private AiRagRetriever newRetriever(VectorStore knowledgeVectorStore) {
        AiAgentProperties properties = new AiAgentProperties();
        VectorStore shopProfileVectorStore = mock(VectorStore.class);
        VectorStore blogReviewVectorStore = mock(VectorStore.class);
        return new AiRagRetriever(properties, knowledgeVectorStore, shopProfileVectorStore, blogReviewVectorStore);
    }
}
