package com.luminawalk.ai.agent.loop;

import com.luminawalk.ai.agent.scene.AiAgentScene;
import com.luminawalk.ai.agent.intent.IntentPlan;
import com.luminawalk.ai.agent.intent.IntentPlanner;
import com.luminawalk.ai.agent.intent.IntentType;
import com.luminawalk.component.AgentLoopObserver;
import com.luminawalk.component.AppMetrics;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.concurrent.TimeUnit;

@Component
@RequiredArgsConstructor
public class AgentLoopExecutor {

    private final ManualToolAgentLoopExecutor manualToolAgentLoopExecutor;

    private final PlaceDiscoveryPipeline placeDiscoveryPipeline;

    private final IntentPlanner intentPlanner;

    private final AppMetrics appMetrics;

    public AgentLoopResult execute(AgentLoopRequest request) {
        return execute(request, AgentLoopObserver.noop());
    }

    public AgentLoopResult execute(AgentLoopRequest request, AgentLoopObserver observer) {
        long startNanos = System.nanoTime();

        IntentPlan plan = request.getIntentPlan();
        if (plan == null) {
            plan = intentPlanner.plan(request);
            request.setIntentPlan(plan);
        }

        AgentLoopResult result = new AgentLoopResult();
        result.setScene(AiAgentScene.MULTI_AGENT.name());
        result.setToolLogs(new ArrayList<>());
        result.getToolLogs().add(new ToolExecutionLog("intent.plan", plan));

        if (plan.has(IntentType.PLACE_DISCOVERY) && plan.missingFields().contains("city")) {
            AgentLoopExecution clarification = new AgentLoopExecution();
            clarification.setStatus(AgentLoopStatus.FINISHED);
            clarification.setFinalAnswer("请先告诉我你想找哪个城市的拍摄地点，我再按地点资料筛选，避免跨城推荐。");
            result.setAgentLoopExecution(clarification);
        } else if (plan.has(IntentType.PLACE_DISCOVERY) && plan.missingFields().contains("coordinates")) {
            AgentLoopExecution clarification = new AgentLoopExecution();
            clarification.setStatus(AgentLoopStatus.FINISHED);
            clarification.setFinalAnswer("如果希望按离你近的程度筛选，请提供位置或允许定位；目前不能比较距离。");
            result.setAgentLoopExecution(clarification);
        } else if (plan.only(IntentType.PLACE_DISCOVERY)
                && plan.city() != null && !plan.nearMe()
                && (plan.scene() != null || plan.category() != null)) {
            result.setAgentLoopExecution(placeDiscoveryPipeline.execute(plan, result.getToolLogs(), observer));
        } else {
            result.setAgentLoopExecution(manualToolAgentLoopExecutor.execute(request, result.getToolLogs(), observer));
        }

        AgentLoopExecution execution = result.getAgentLoopExecution();
        if (execution != null) {
            String status = execution.getStatus() == null ? "unknown" : execution.getStatus().name().toLowerCase();
            appMetrics.recordAgentRun(status);
            appMetrics.recordAgentTokens(execution.getPromptTokens(), execution.getCompletionTokens());
        }
        appMetrics.agentLatency.record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
        return result;
    }
}
