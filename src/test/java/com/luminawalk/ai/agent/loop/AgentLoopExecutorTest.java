package com.luminawalk.ai.agent.loop;

import org.junit.jupiter.api.Test;
import com.luminawalk.ai.agent.intent.IntentPlan;
import com.luminawalk.ai.agent.intent.IntentPlanner;
import com.luminawalk.ai.agent.intent.IntentType;

import java.util.ArrayList;
import com.luminawalk.component.AgentLoopObserver;
import com.luminawalk.component.AppMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

class AgentLoopExecutorTest {

    @Test
    void generalPhotographyQuestionStillUsesAgentLoop() {
        ManualToolAgentLoopExecutor manualToolAgentLoopExecutor = mock(ManualToolAgentLoopExecutor.class);
        AgentLoopExecution execution = new AgentLoopExecution();
        execution.setFinalAnswer("ok");
        when(manualToolAgentLoopExecutor.execute(any(AgentLoopRequest.class), anyList(), any(AgentLoopObserver.class)))
                .thenReturn(execution);

        AgentLoopExecutor executor = new AgentLoopExecutor(manualToolAgentLoopExecutor,
                mock(PlaceDiscoveryPipeline.class),
                mock(IntentPlanner.class), new AppMetrics(new SimpleMeterRegistry()));
        AgentLoopRequest request = new AgentLoopRequest();
        request.setPrompt("逆光人像如何曝光");
        request.setHistoryMessages(new ArrayList<>());
        request.setIntentPlan(new IntentPlan(java.util.List.of(IntentType.GENERAL_PHOTOGRAPHY), null, null,
                null, null, null, false, "DEFAULT", 5, java.util.List.of()));

        AgentLoopResult result = executor.execute(request);

        assertEquals("MULTI_AGENT", result.getScene());
        assertNotNull(result.getAgentLoopExecution());
        verify(manualToolAgentLoopExecutor).execute(any(AgentLoopRequest.class), anyList(), any(AgentLoopObserver.class));
    }

    @Test
    void missingCityStopsBeforeCallingBusinessTools() {
        ManualToolAgentLoopExecutor loop = mock(ManualToolAgentLoopExecutor.class);
        AgentLoopExecutor executor = new AgentLoopExecutor(loop, mock(PlaceDiscoveryPipeline.class), mock(IntentPlanner.class),
                new AppMetrics(new SimpleMeterRegistry()));
        AgentLoopRequest request = new AgentLoopRequest();
        request.setPrompt("推荐人像拍摄地点");
        request.setIntentPlan(new IntentPlan(java.util.List.of(IntentType.PLACE_DISCOVERY), null, "人像",
                null, null, null, false, "DEFAULT", 5, java.util.List.of("city")));

        AgentLoopResult result = executor.execute(request);

        assertEquals(AgentLoopStatus.FINISHED, result.getAgentLoopExecution().getStatus());
        assertEquals("请先告诉我你想找哪个城市的拍摄地点，我再按地点资料筛选，避免跨城推荐。",
                result.getAgentLoopExecution().getFinalAnswer());
        verify(loop, never()).execute(any(AgentLoopRequest.class), anyList(), any(AgentLoopObserver.class));
    }

    @Test
    void cityAndCategoryUseValidatedPlanWithoutModelToolArguments() {
        ManualToolAgentLoopExecutor loop = mock(ManualToolAgentLoopExecutor.class);
        PlaceDiscoveryPipeline places = mock(PlaceDiscoveryPipeline.class);
        AgentLoopExecution completed = new AgentLoopExecution();
        completed.setStatus(AgentLoopStatus.FINISHED);
        when(places.execute(any(IntentPlan.class), anyList(), any(AgentLoopObserver.class)))
                .thenReturn(completed);
        AgentLoopExecutor executor = new AgentLoopExecutor(loop, places, mock(IntentPlanner.class),
                new AppMetrics(new SimpleMeterRegistry()));
        IntentPlan plan = new IntentPlan(java.util.List.of(IntentType.PLACE_DISCOVERY), "杭州", "人像",
                null, null, null, false, "POPULAR", 5, java.util.List.of());
        AgentLoopRequest request = new AgentLoopRequest();
        request.setIntentPlan(plan);

        AgentLoopResult result = executor.execute(request);

        assertEquals(AgentLoopStatus.FINISHED, result.getAgentLoopExecution().getStatus());
        verify(places).execute(org.mockito.ArgumentMatchers.eq(plan), anyList(), any(AgentLoopObserver.class));
        verify(loop, never()).execute(any(AgentLoopRequest.class), anyList(), any(AgentLoopObserver.class));
    }

    @Test
    void cityAndSceneUseScenePipelineWithoutGuessingCategory() {
        ManualToolAgentLoopExecutor loop = mock(ManualToolAgentLoopExecutor.class);
        PlaceDiscoveryPipeline places = mock(PlaceDiscoveryPipeline.class);
        AgentLoopExecution completed = new AgentLoopExecution();
        completed.setStatus(AgentLoopStatus.FINISHED);
        when(places.execute(any(IntentPlan.class), anyList(), any(AgentLoopObserver.class)))
                .thenReturn(completed);
        AgentLoopExecutor executor = new AgentLoopExecutor(loop, places, mock(IntentPlanner.class),
                new AppMetrics(new SimpleMeterRegistry()));
        IntentPlan plan = new IntentPlan(java.util.List.of(IntentType.PLACE_DISCOVERY), "杭州", null,
                null, "日出", null, false, "DEFAULT", 5, java.util.List.of());
        AgentLoopRequest request = new AgentLoopRequest();
        request.setIntentPlan(plan);

        executor.execute(request);

        verify(places).execute(org.mockito.ArgumentMatchers.eq(plan), anyList(), any(AgentLoopObserver.class));
        verify(loop, never()).execute(any(AgentLoopRequest.class), anyList(), any(AgentLoopObserver.class));
    }
}
