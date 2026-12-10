package com.luminawalk.ai.agent.intent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.luminawalk.ai.agent.loop.AgentLoopRequest;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class IntentPlannerTest {
    private IntentPlan plan(String question, String json) {
        ChatModel model = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage(json))));
        AgentLoopRequest request = new AgentLoopRequest();
        request.setPrompt(question);
        return new IntentPlanner(model, new ObjectMapper()).plan(request);
    }

    @Test
    void distinguishesGeneralAdviceFromStructuredPlaceSearch() {
        IntentPlan advice = plan("光线太暗怎么调整光圈？",
                "{\"intents\":[\"GENERAL_PHOTOGRAPHY\"],\"city\":null,\"category\":null}");
        assertTrue(advice.only(IntentType.GENERAL_PHOTOGRAPHY));
        assertTrue(advice.missingFields().isEmpty());

        IntentPlan place = plan("推荐杭州市的5个人像拍摄地点",
                "{\"intents\":[\"PLACE_DISCOVERY\"],\"city\":\"杭州市\",\"category\":\"人像\",\"topN\":5}");
        assertTrue(place.only(IntentType.PLACE_DISCOVERY));
        assertEquals("杭州", place.city());
        assertEquals("人像", place.category());
        assertEquals(5, place.topN());
        assertTrue(place.missingFields().isEmpty());
    }

    @Test
    void rejectsCityInventedByModelAndAsksForCity() {
        IntentPlan plan = plan("推荐拍人像的地方",
                "{\"intents\":[\"PLACE_DISCOVERY\"],\"city\":\"杭州\",\"category\":\"人像\"}");
        assertNull(plan.city());
        assertEquals(List.of("city"), plan.missingFields());
    }

    @Test
    void supportsCompositeTaskAndPriorUserContext() {
        ChatModel model = prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage(
                "{\"intents\":[\"PLACE_DISCOVERY\",\"PLACE_INSIGHT\"],\"city\":\"杭州\",\"category\":\"人像\",\"scene\":\"夜景\"}"))));
        AgentLoopRequest request = new AgentLoopRequest();
        request.setPrompt("那第二个适合夜景吗？");
        request.setHistoryMessages(List.of(new UserMessage("推荐杭州的人像地点")));
        IntentPlan plan = new IntentPlanner(model, new ObjectMapper()).plan(request);
        assertEquals(List.of(IntentType.PLACE_DISCOVERY, IntentType.PLACE_INSIGHT), plan.intents());
        assertEquals("杭州", plan.city());
        assertEquals("夜景", plan.scene());
        assertFalse(plan.missingFields().contains("shopId"));
    }
}
