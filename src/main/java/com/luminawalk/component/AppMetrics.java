package com.luminawalk.component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * 业务指标集中定义与上报。
 * <p>
 * 这些指标会随 actuator 暴露到 /actuator/prometheus，
 * 供 Prometheus 抓取、Grafana 展示，是压测"瓶颈定位"的数据来源。
 */
@Component
public class AppMetrics {

    private final MeterRegistry registry;

    /** 秒杀接口响应耗时（带 P50/P90/P99 分位数） */
    public final Timer seckillLatency;

    /** 地点详情缓存命中/未命中计数，tag: result=hit|miss */
    private final Counter cacheHit;
    private final Counter cacheMiss;

    /** 布隆过滤器拦截的无效 ID 请求数 */
    public final Counter bloomFilterBlock;

    /** Agent 单次执行总耗时（带 P50/P90/P99） */
    public final Timer agentLatency;

    /** 语义缓存命中/未命中计数，tag: result=hit|miss */
    private final Counter semanticCacheHit;
    private final Counter semanticCacheMiss;

    /** Agent token 消耗计数，tag: type=prompt|completion */
    private final Counter agentPromptTokens;
    private final Counter agentCompletionTokens;

    public AppMetrics(MeterRegistry registry) {
        this.registry = registry;

        this.seckillLatency = Timer.builder("luminawalk.seckill.latency")
                .description("秒杀接口响应耗时")
                .publishPercentiles(0.5, 0.9, 0.99)
                .register(registry);

        this.cacheHit = Counter.builder("luminawalk.cache.access")
                .description("地点详情缓存命中数")
                .tag("result", "hit")
                .register(registry);

        this.cacheMiss = Counter.builder("luminawalk.cache.access")
                .description("地点详情缓存未命中数（回查数据库）")
                .tag("result", "miss")
                .register(registry);

        this.bloomFilterBlock = Counter.builder("luminawalk.cache.bloomfilter.block")
                .description("布隆过滤器拦截的无效地点 ID 请求数")
                .register(registry);

        this.agentLatency = Timer.builder("luminawalk.agent.latency")
                .description("Agent 单次执行总耗时")
                .publishPercentiles(0.5, 0.9, 0.99)
                .register(registry);

        this.semanticCacheHit = Counter.builder("luminawalk.ai.semantic_cache.access")
                .description("语义缓存命中数")
                .tag("result", "hit")
                .register(registry);

        this.semanticCacheMiss = Counter.builder("luminawalk.ai.semantic_cache.access")
                .description("语义缓存未命中数")
                .tag("result", "miss")
                .register(registry);

        this.agentPromptTokens = Counter.builder("luminawalk.agent.tokens")
                .description("Agent 循环消耗的 prompt token 总量")
                .tag("type", "prompt")
                .register(registry);

        this.agentCompletionTokens = Counter.builder("luminawalk.agent.tokens")
                .description("Agent 循环消耗的 completion token 总量")
                .tag("type", "completion")
                .register(registry);
    }

    /** 记录缓存命中 */
    public void recordCacheHit() {
        cacheHit.increment();
    }

    /** 记录缓存未命中（回查数据库） */
    public void recordCacheMiss() {
        cacheMiss.increment();
    }

    /** 记录 Agent 一次执行完成，按最终状态打标签 */
    public void recordAgentRun(String status) {
        Counter.builder("luminawalk.agent.run")
                .description("Agent 执行次数，按最终状态区分")
                .tag("status", status)
                .register(registry)
                .increment();
    }

    /** 记录一次工具调用，按工具名打标签 */
    public void recordToolCall(String toolName) {
        Counter.builder("luminawalk.agent.tool.call")
                .description("Agent 工具调用次数，按工具名区分")
                .tag("tool", toolName)
                .register(registry)
                .increment();
    }

    /** 记录秒杀接口耗时 */
    public void recordSeckillLatency(long nanos) {
        seckillLatency.record(nanos, TimeUnit.NANOSECONDS);
    }

    /** 记录语义缓存命中 */
    public void recordSemanticCacheHit() {
        semanticCacheHit.increment();
    }

    /** 记录语义缓存未命中 */
    public void recordSemanticCacheMiss() {
        semanticCacheMiss.increment();
    }

    /** 记录 Agent 循环 token 消耗 */
    public void recordAgentTokens(int promptTokens, int completionTokens) {
        agentPromptTokens.increment(promptTokens);
        agentCompletionTokens.increment(completionTokens);
    }
}
