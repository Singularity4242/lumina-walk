package com.luminawalk.ai.agent.loop;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
public class AgentLoopExecution {

    private AgentLoopStatus status = AgentLoopStatus.IDLE;

    private int maxSteps;

    private int totalSteps;

    private boolean terminatedByTool;

    private String finalAnswer;

    private String errorMessage;

    private List<AgentLoopTrace> traces = new ArrayList<>();

    /** Agent 循环阶段累计消耗的 prompt token（不含最终流式生成） */
    private int promptTokens;

    /** Agent 循环阶段累计消耗的 completion token（不含最终流式生成） */
    private int completionTokens;
}
