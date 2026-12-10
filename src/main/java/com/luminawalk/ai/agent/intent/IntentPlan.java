package com.luminawalk.ai.agent.intent;

import java.util.List;

/** 模型提出的任务意图经服务端校验后形成的只读计划。 */
public record IntentPlan(List<IntentType> intents, String city, String category, String area,
                         String scene, Long shopId, boolean nearMe, String sort, int topN,
                         List<String> missingFields) {
    public boolean only(IntentType type) {
        return intents.size() == 1 && intents.contains(type);
    }

    public boolean has(IntentType type) {
        return intents.contains(type);
    }
}
