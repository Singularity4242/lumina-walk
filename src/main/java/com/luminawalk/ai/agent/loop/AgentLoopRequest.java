package com.luminawalk.ai.agent.loop;

import com.luminawalk.ai.agent.intent.IntentPlan;
import lombok.Data;
import org.springframework.ai.chat.messages.Message;

import java.util.ArrayList;
import java.util.List;

@Data
public class AgentLoopRequest {

    private String prompt;

    private Double x;

    private Double y;

    private Long shopId;

    private Integer topK;

    private IntentPlan intentPlan;

    private List<Message> historyMessages = new ArrayList<>();
}
