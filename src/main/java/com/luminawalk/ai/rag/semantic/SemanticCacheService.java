package com.luminawalk.ai.rag.semantic;

import com.luminawalk.ai.config.AiAgentProperties;
import com.luminawalk.ai.agent.intent.IntentPlan;
import com.luminawalk.ai.agent.intent.IntentType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;

/**
 * 语义缓存：只对无位置、无上下文依赖的通用摄影问题做答案缓存。
 *
 * <p>设计边界（这是语义缓存能否安全上线的关键）：
 * <ul>
 *   <li>只缓存不携带坐标(x/y)的问题——带位置的问题答案会因用户位置不同而不同，缓存会答错；</li>
 *   <li>只缓存首轮且已识别为通用摄影知识的问题；地点、规则、天气需查询当前资料。</li>
 *   <li>高相似度阈值（默认 0.92），宁可 miss 重新算，也不误命中一个语义接近但实际不同的答案。</li>
 * </ul>
 *
 * <p>复用现有 Milvus 基础设施，新建独立的 qa_cache 集合：
 * 问题文本向量化存入，命中后从 metadata 里取回答案。写缓存失败只记日志，不影响主链路返回。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SemanticCacheService {

    private final AiAgentProperties aiAgentProperties;

    @Qualifier("qaCacheVectorStore")
    private final VectorStore qaCacheVectorStore;

    /**
     * 是否允许该问题走语义缓存。
     * 带位置、带历史上下文的问题一律不缓存，避免缓存错误答案。
     */
    public boolean isCacheable(String question, Double x, Double y, boolean hasHistory, IntentPlan plan) {
        if (!aiAgentProperties.getSemanticCache().isEnabled()) {
            return false;
        }
        if (!StringUtils.hasText(question)) {
            return false;
        }
        if (x != null || y != null) {
            return false;
        }
        // 只有稳定的通用摄影知识可以复用答案；地点、规则、天气均依赖可变业务资料。
        return !hasHistory && plan != null && plan.only(IntentType.GENERAL_PHOTOGRAPHY)
                && plan.city() == null && plan.area() == null && plan.shopId() == null
                && !question.matches("(?s).*(推荐|去哪|哪里|附近|地点|门店|今天|天气|券|价格|费用|开放时间).*");
    }

    /**
     * 查找语义相同的已缓存答案。未命中或低于阈值返回 null。
     */
    public String findCachedAnswer(String question) {
        if (!StringUtils.hasText(question)) {
            return null;
        }
        try {
            List<Document> hits = qaCacheVectorStore.similaritySearch(
                    SearchRequest.builder()
                            .query(question)
                            .topK(1)
                            .similarityThreshold(aiAgentProperties.getSemanticCache().getSimilarityThreshold())
                            .build());
            if (hits == null || hits.isEmpty()) {
                return null;
            }
            Document hit = hits.get(0);
            // 旧版本缓存可能含地点/规则答案；没有明确意图标记的条目不再复用。
            if (!IntentType.GENERAL_PHOTOGRAPHY.name().equals(asString(hit.getMetadata(), "intentType"))) {
                return null;
            }
            String answer = asString(hit.getMetadata(), "answer");
            if (!StringUtils.hasText(answer)) {
                return null;
            }
            log.info("语义缓存命中，question='{}', score={}", truncate(question, 60), hit.getScore());
            return answer;
        } catch (Exception e) {
            log.warn("语义缓存查询失败，降级为直接执行 Agent，question='{}': {}", truncate(question, 60), e.getMessage());
            return null;
        }
    }

    /**
     * 把问题与答案写入语义缓存。写入失败只记日志，不影响主链路。
     */
    public void cacheAnswer(String question, String answer) {
        if (!StringUtils.hasText(question) || !StringUtils.hasText(answer)) {
            return;
        }
        try {
            // 用问题文本作为向量化内容；答案放在 metadata 里回取。
            Document document = new Document(
                    question,
                    Map.of("answer", answer, "cachedAt", String.valueOf(System.currentTimeMillis()),
                            "intentType", IntentType.GENERAL_PHOTOGRAPHY.name())
            );
            qaCacheVectorStore.add(List.of(document));
            log.info("语义缓存已写入，question='{}', answerLen={}", truncate(question, 60), answer.length());
        } catch (Exception e) {
            log.warn("语义缓存写入失败，忽略（不影响主链路），question='{}': {}", truncate(question, 60), e.getMessage());
        }
    }

    private String asString(Map<String, Object> metadata, String key) {
        Object value = metadata == null ? null : metadata.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private String truncate(String text, int maxLen) {
        if (text == null || text.length() <= maxLen) {
            return text;
        }
        return text.substring(0, maxLen) + "...";
    }
}
