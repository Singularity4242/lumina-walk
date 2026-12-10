package com.luminawalk.ai.agent.loop;

import com.luminawalk.ai.agent.intent.IntentPlan;
import com.luminawalk.ai.agent.intent.IntentType;
import com.luminawalk.ai.dto.ScenePlaceSearchResultDTO;
import com.luminawalk.ai.dto.ShopSearchResultDTO;
import com.luminawalk.ai.dto.ShopToolDTO;
import com.luminawalk.ai.tool.DianPingAgentTools;
import com.luminawalk.component.AgentLoopObserver;
import com.luminawalk.component.AppMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlaceDiscoveryPipelineTest {

    @Test
    void structuredQueryUsesPlanAndTreatsNoMatchAsNormalResult() {
        DianPingAgentTools tools = mock(DianPingAgentTools.class);
        PlaceDiscoveryPipeline pipeline = new PlaceDiscoveryPipeline(tools, new AppMetrics(new SimpleMeterRegistry()));
        IntentPlan plan = plan("上海", "人像", null, null, "DEFAULT");
        when(tools.searchShopsByCityAndCategory("上海", "人像", null, 5))
                .thenReturn(new ShopSearchResultDTO("NO_MATCH", "上海", "人像", null, List.of(), "无匹配"));
        List<ToolExecutionLog> logs = new ArrayList<>();

        AgentLoopExecution result = pipeline.execute(plan, logs, AgentLoopObserver.noop());

        assertEquals(AgentLoopStatus.FINISHED, result.getStatus());
        assertTrue(result.getFinalAnswer().contains("没有符合"));
        assertFalse(result.getFinalAnswer().contains("重新说明"));
        assertEquals("searchShopsByCityAndCategory", logs.get(0).getToolName());
        verify(tools).searchShopsByCityAndCategory("上海", "人像", null, 5);
    }

    @Test
    void popularQueryNeverCallsIdOrderPopular() {
        DianPingAgentTools tools = mock(DianPingAgentTools.class);
        PlaceDiscoveryPipeline pipeline = new PlaceDiscoveryPipeline(tools, new AppMetrics(new SimpleMeterRegistry()));
        IntentPlan plan = plan("杭州", "人像", null, null, "POPULAR");
        ShopToolDTO demo = shop(920001L, "樱花坡草地（演示）", "杭州");
        when(tools.searchShopsByCityAndCategory("杭州", "人像", null, 5))
                .thenReturn(new ShopSearchResultDTO("OK", "杭州", "人像", null, List.of(demo), "ID顺序"));

        AgentLoopExecution result = pipeline.execute(plan, new ArrayList<>(), AgentLoopObserver.noop());

        assertEquals(AgentLoopStatus.FINISHED, result.getStatus());
        assertTrue(result.getFinalAnswer().contains("不代表“最热门”"));
        assertTrue(result.getFinalAnswer().contains("虚构演示地点"));
    }

    @Test
    void sceneWithoutEvidenceDoesNotInferSunriseFromMorningHours() {
        DianPingAgentTools tools = mock(DianPingAgentTools.class);
        PlaceDiscoveryPipeline pipeline = new PlaceDiscoveryPipeline(tools, new AppMetrics(new SimpleMeterRegistry()));
        IntentPlan plan = plan("杭州", null, null, "日出", "DEFAULT");
        when(tools.searchPlacesByCityAndScene("杭州", "日出", null, null, 5))
                .thenReturn(new ScenePlaceSearchResultDTO("NO_SCENE_EVIDENCE", "杭州", "日出",
                        null, null, List.of(), "无场景证据"));
        List<ToolExecutionLog> logs = new ArrayList<>();

        AgentLoopExecution result = pipeline.execute(plan, logs, AgentLoopObserver.noop());

        assertEquals(AgentLoopStatus.FINISHED, result.getStatus());
        assertTrue(result.getFinalAnswer().contains("未找到明确提及「日出」的证据"));
        assertEquals("searchPlacesByCityAndScene", logs.get(0).getToolName());
        verify(tools).searchPlacesByCityAndScene("杭州", "日出", null, null, 5);
    }

    @Test
    void sceneResultNamesEvidenceSourceAndDemoLimit() {
        DianPingAgentTools tools = mock(DianPingAgentTools.class);
        PlaceDiscoveryPipeline pipeline = new PlaceDiscoveryPipeline(tools, new AppMetrics(new SimpleMeterRegistry()));
        IntentPlan plan = plan("宁波", null, null, "日出", "DEFAULT");
        ScenePlaceSearchResultDTO.Hit hit = new ScenePlaceSearchResultDTO.Hit(
                shop(920011L, "海岸礁石日出点（演示）", "宁波"), "SHOP_NAME", 920011L);
        when(tools.searchPlacesByCityAndScene("宁波", "日出", null, null, 5))
                .thenReturn(new ScenePlaceSearchResultDTO("OK", "宁波", "日出",
                        null, null, List.of(hit), "仅为候选"));

        AgentLoopExecution result = pipeline.execute(plan, new ArrayList<>(), AgentLoopObserver.noop());

        assertTrue(result.getFinalAnswer().contains("地点名称（ID 920011）"));
        assertTrue(result.getFinalAnswer().contains("不能当作真实可到访推荐"));
    }

    private IntentPlan plan(String city, String category, String area, String scene, String sort) {
        return new IntentPlan(List.of(IntentType.PLACE_DISCOVERY), city, category, area, scene,
                null, false, sort, 5, List.of());
    }

    private ShopToolDTO shop(Long id, String name, String city) {
        ShopToolDTO shop = new ShopToolDTO();
        shop.setShopId(id);
        shop.setName(name);
        shop.setCity(city);
        return shop;
    }
}
