package com.luminawalk.ai.agent.loop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.luminawalk.ai.agent.prompt.AgentLoopPromptProvider;
import com.luminawalk.ai.agent.intent.IntentType;
import com.luminawalk.ai.config.AiAgentProperties;
import com.luminawalk.component.AgentLoopObserver;
import com.luminawalk.component.AppMetrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class ManualToolAgentLoopExecutor {

    private final ChatModel chatModel;

    private final AgentLoopToolRegistry toolRegistry;

    private final AgentLoopPromptProvider promptProvider;

    private final AiAgentProperties aiAgentProperties;

    private final ObjectMapper objectMapper;

    private final AppMetrics appMetrics;

    public AgentLoopExecution execute(AgentLoopRequest request, List<ToolExecutionLog> toolLogs) {
        return execute(request, toolLogs, AgentLoopObserver.noop());
    }

    public AgentLoopExecution execute(AgentLoopRequest request, List<ToolExecutionLog> toolLogs, AgentLoopObserver observer) {
        AgentLoopExecution execution = new AgentLoopExecution();
        execution.setMaxSteps(Math.max(aiAgentProperties.getMultiAgent().getMaxSteps(), 1));

        boolean simpleRecommendationRequest = isSimpleRecommendationRequest(request);
        boolean structuredOnly = request.getIntentPlan() != null
                && request.getIntentPlan().only(IntentType.PLACE_DISCOVERY)
                && request.getIntentPlan().city() != null
                && request.getIntentPlan().category() != null
                && request.getIntentPlan().scene() == null
                && !request.getIntentPlan().nearMe();
        boolean structuredToolUsed = false;
        boolean terminateNudgeSent = false;

        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(promptProvider.systemPrompt()));
        if (request.getHistoryMessages() != null && !request.getHistoryMessages().isEmpty()) {
            messages.addAll(request.getHistoryMessages());
        }
        messages.add(new UserMessage(promptProvider.buildUserPrompt(request)));

        int blankResponseCount = 0;
        recordTrace(execution, toolLogs, observer, 0, AgentLoopStatus.IDLE, "AgentLoop 初始化完成", List.of());
        for (int step = 1; step <= execution.getMaxSteps(); step++) {
            execution.setTotalSteps(step);
            recordTrace(execution, toolLogs, observer, step, AgentLoopStatus.THINKING, "第 " + step + " 轮开始思考", List.of());
            ChatResponse response;
            try {
                response = chatModel.call(new Prompt(messages, buildLoopOptions(request)));
            }
            catch (Exception ex) {
                log.warn("AgentLoop thinking failed at step={}", step, ex);
                execution.setStatus(AgentLoopStatus.ERROR);
                execution.setErrorMessage("模型思考阶段失败：" + ex.getMessage());
                execution.setFinalAnswer("抱歉，当前多轮推理过程中模型调用失败，请稍后重试。"
                        + (StringUtils.hasText(execution.getErrorMessage()) ? "（" + execution.getErrorMessage() + "）" : ""));
                recordTrace(execution, toolLogs, observer, step, AgentLoopStatus.ERROR, execution.getErrorMessage(), List.of());
                return execution;
            }

            AssistantMessage assistantMessage = response.getResult().getOutput();
            messages.add(assistantMessage);
            accumulateTokenUsage(execution, response);
            if (!assistantMessage.hasToolCalls()) {
                if (structuredOnly && !structuredToolUsed) {
                    execution.setStatus(AgentLoopStatus.FINISHED);
                    execution.setFinalAnswer("当前尚未查询到该城市和分类的地点资料，无法给出有依据的推荐。请稍后重试。");
                    return execution;
                }
                String answer = assistantMessage.getText();
                if (!StringUtils.hasText(answer)) {
                    blankResponseCount++;
                    if (step < execution.getMaxSteps()) {
                        recordTrace(execution, toolLogs, observer, step, AgentLoopStatus.THINKING,
                                "模型返回空内容，追加约束后重试，第 " + blankResponseCount + " 次空轮次", List.of());
                        messages.add(new UserMessage(promptProvider.blankResponseRetryPrompt()));
                        continue;
                    }
                    execution.setStatus(AgentLoopStatus.ERROR);
                    execution.setErrorMessage("模型连续返回空内容，未返回可执行工具，也未产出最终答案。");
                    execution.setFinalAnswer("抱歉，当前多轮推理连续多轮没有产出可用结果，请换一种问法再试。");
                    recordTrace(execution, toolLogs, observer, step, AgentLoopStatus.ERROR, execution.getErrorMessage(), List.of());
                    return execution;
                }
                execution.setStatus(AgentLoopStatus.FINISHED);
                execution.setFinalAnswer(answer);
                recordTrace(execution, toolLogs, observer, step, AgentLoopStatus.FINISHED, "模型直接给出最终答案", List.of());
                return execution;
            }

            List<String> toolNames = assistantMessage.getToolCalls().stream().map(AssistantMessage.ToolCall::name).toList();
            recordTrace(execution, toolLogs, observer, step, AgentLoopStatus.EXECUTING, "模型请求执行工具", toolNames);

            TerminateDecision terminateDecision = extractTerminateDecision(assistantMessage.getToolCalls());
            if (terminateDecision != null && assistantMessage.getToolCalls().size() == 1) {
                if (structuredOnly && !structuredToolUsed) {
                    execution.setStatus(AgentLoopStatus.FINISHED);
                    execution.setFinalAnswer("当前尚未查询到该城市和分类的地点资料，无法给出有依据的推荐。请稍后重试。");
                    return execution;
                }
                execution.setStatus(AgentLoopStatus.FINISHED);
                execution.setTerminatedByTool(true);
                execution.setFinalAnswer(terminateDecision.answer());
                recordTrace(execution, toolLogs, observer, step, AgentLoopStatus.FINISHED,
                        StringUtils.hasText(terminateDecision.reason()) ? terminateDecision.reason() : "terminate 工具结束任务",
                        List.of("terminate"));
                return execution;
            }

            List<ToolResponseMessage.ToolResponse> toolResponses = new ArrayList<>();
            for (AssistantMessage.ToolCall toolCall : assistantMessage.getToolCalls()) {
                if ("terminate".equals(toolCall.name())) {
                    continue;
                }
                ToolCallback toolCallback = toolRegistry.getToolCallback(toolCall.name());
                if (toolCallback != null && !allowedTool(request, toolCall.name())) {
                    execution.setStatus(AgentLoopStatus.ERROR);
                    execution.setErrorMessage("意图计划不允许调用工具：" + toolCall.name());
                    execution.setFinalAnswer("当前无法安全完成这次工具查询，请换一种问法再试。");
                    return execution;
                }
                if (toolCallback == null) {
                    execution.setStatus(AgentLoopStatus.ERROR);
                    execution.setErrorMessage("收到未注册工具调用：" + toolCall.name());
                    execution.setFinalAnswer("抱歉，当前多轮推理请求了未注册工具，任务已中止。");
                    recordTrace(execution, toolLogs, observer, step, AgentLoopStatus.ERROR, execution.getErrorMessage(), List.of(toolCall.name()));
                    return execution;
                }
                if ("searchShopsByCityAndCategory".equals(toolCall.name())
                        && request.getIntentPlan() != null) {
                    List<String> mismatches = structuredPlanMismatches(toolCall.arguments(), request);
                    if (!mismatches.isEmpty()) {
                        execution.setStatus(AgentLoopStatus.ERROR);
                        execution.setErrorMessage("地点工具参数与已校验的用户条件不一致；字段：" + String.join(",", mismatches));
                        execution.setFinalAnswer("当前未能按你提供的城市和分类可靠查询地点，请重新说明筛选条件。");
                        return execution;
                    }
                }
                try {
                    String responseData = toolCallback.call(toolCall.arguments(), new ToolContext(Map.of(
                            ToolContext.TOOL_CALL_HISTORY, List.copyOf(messages)
                    )));
                    toolResponses.add(new ToolResponseMessage.ToolResponse(toolCall.id(), toolCall.name(), responseData));
                    ToolExecutionLog toolLog = new ToolExecutionLog(toolCall.name(), truncatePayload(responseData));
                    toolLogs.add(toolLog);
                    if ("searchShopsByCityAndCategory".equals(toolCall.name())) structuredToolUsed = true;
                    appMetrics.recordToolCall(toolCall.name());
                    notifyToolExecuted(observer, toolLog);
                } catch (Exception ex) {
                    log.warn("AgentLoop tool execution failed for tool={}", toolCall.name(), ex);
                    execution.setStatus(AgentLoopStatus.ERROR);
                    execution.setErrorMessage("工具执行失败：" + toolCall.name() + " - " + ex.getMessage());
                    execution.setFinalAnswer("抱歉，当前多轮推理在执行工具时失败，请稍后重试。"
                            + (StringUtils.hasText(execution.getErrorMessage()) ? "（" + execution.getErrorMessage() + "）" : ""));
                    recordTrace(execution, toolLogs, observer, step, AgentLoopStatus.ERROR, execution.getErrorMessage(), List.of(toolCall.name()));
                    return execution;
                }
            }

            if (!toolResponses.isEmpty()) {
                messages.add(new ToolResponseMessage(toolResponses));
                if (simpleRecommendationRequest && !terminateNudgeSent) {
                    messages.add(new UserMessage(promptProvider.simpleRecommendationFinishPrompt(request)));
                    terminateNudgeSent = true;
                }
            }
        }

        execution.setStatus(AgentLoopStatus.ERROR);
        execution.setErrorMessage("AgentLoop 超过最大步数限制：" + execution.getMaxSteps());
        execution.setFinalAnswer("抱歉，当前任务在 " + execution.getMaxSteps() + " 轮内仍未完成，已主动停止以避免无限循环。你可以补充更明确的条件后再试。");
        recordTrace(execution, toolLogs, observer, execution.getMaxSteps(), AgentLoopStatus.ERROR, execution.getErrorMessage(), List.of());
        return execution;
    }

    private ChatOptions buildLoopOptions(AgentLoopRequest request) {
        return OpenAiChatOptions.builder()
                .internalToolExecutionEnabled(false)
                .parallelToolCalls(false)
                .toolCallbacks(toolRegistry.getToolCallbacks().stream()
                        .filter(callback -> allowedTool(request, callback.getToolDefinition().name())).toList())
                .build();
    }

    private boolean allowedTool(AgentLoopRequest request, String name) {
        if (request.getIntentPlan() == null) return true;
        if ("terminate".equals(name)) return true;
        if (request.getIntentPlan().only(IntentType.GENERAL_PHOTOGRAPHY)) return false;
        if (request.getIntentPlan().only(IntentType.PLACE_DISCOVERY)
                && request.getIntentPlan().city() != null
                && request.getIntentPlan().category() != null
                && request.getIntentPlan().scene() == null
                && !request.getIntentPlan().nearMe()) {
            return "searchShopsByCityAndCategory".equals(name);
        }
        return true;
    }

    private List<String> structuredPlanMismatches(String arguments, AgentLoopRequest request) {
        try {
            JsonNode args = objectMapper.readTree(arguments);
            if (args == null || !args.isObject()) return List.of("arguments_json");
            var plan = request.getIntentPlan();
            List<String> mismatches = new ArrayList<>();
            if (plan.city() == null || !plan.city().equals(args.path("city").asText())) mismatches.add("city");
            if (plan.category() == null || !plan.category().equals(args.path("category").asText())) mismatches.add("category");
            if (plan.area() == null
                    ? args.hasNonNull("area") && !args.path("area").asText().isBlank()
                    : !plan.area().equals(args.path("area").asText())) mismatches.add("area");
            if (args.path("topN").isMissingNode() || args.path("topN").isNull()
                    ? plan.topN() != 5 : args.path("topN").asInt(-1) != plan.topN()) mismatches.add("topN");
            return mismatches;
        } catch (Exception e) {
            return List.of("arguments_json");
        }
    }

    private void accumulateTokenUsage(AgentLoopExecution execution, ChatResponse response) {
        try {
            var usage = response.getMetadata().getUsage();
            if (usage == null) {
                return;
            }
            if (usage.getPromptTokens() != null) {
                execution.setPromptTokens(execution.getPromptTokens() + usage.getPromptTokens());
            }
            if (usage.getCompletionTokens() != null) {
                execution.setCompletionTokens(execution.getCompletionTokens() + usage.getCompletionTokens());
            }
        } catch (Exception e) {
            log.warn("统计 Agent token 用量失败，忽略: {}", e.getMessage());
        }
    }

    private boolean isSimpleRecommendationRequest(AgentLoopRequest request) {
        if (request == null || !StringUtils.hasText(request.getPrompt())) {
            return false;
        }
        if (request.getShopId() != null) {
            return false;
        }
        String normalized = request.getPrompt()
                .replace('，', ' ')
                .replace('。', ' ')
                .replace('？', ' ')
                .replace('！', ' ')
                .trim();

        String[] heavyToolKeywords = {
                "精确路线", "导航", "怎么去", "地铁", "打车", "步行", "离我多远", "实时天气", "下雨吗", "今天温度",
                "当前地点", "这个地点", "地点ID", "当前店铺", "这家店", "店铺ID", "商家ID",
                "开放时间", "营业时间", "门票", "费用", "收费", "券", "押金", "租期", "库存"
        };
        for (String keyword : heavyToolKeywords) {
            if (normalized.contains(keyword)) {
                return false;
            }
        }

        String[] simpleKeywords = {
                "摄影", "拍照", "拍摄", "人像", "动物", "风景", "人文", "街拍", "夜景", "日落", "构图", "光线",
                "推荐", "周末", "攻略", "行程", "一日游", "去哪拍"
        };
        int hits = 0;
        for (String keyword : simpleKeywords) {
            if (normalized.contains(keyword)) {
                hits++;
            }
            if (hits >= 2) {
                return true;
            }
        }
        return false;
    }


    private TerminateDecision extractTerminateDecision(List<AssistantMessage.ToolCall> toolCalls) {
        for (AssistantMessage.ToolCall toolCall : toolCalls) {
            if (!"terminate".equals(toolCall.name())) {
                continue;
            }
            try {
                JsonNode node = objectMapper.readTree(toolCall.arguments());
                String answer = node.path("answer").asText("");
                String reason = node.path("reason").asText("");
                if (StringUtils.hasText(answer)) {
                    return new TerminateDecision(answer, reason);
                }
            }
            catch (Exception e) {
                log.warn("Failed to parse terminate tool arguments: {}", toolCall.arguments(), e);
                return null;
            }
        }
        return null;
    }

    private void recordTrace(AgentLoopExecution execution,
                             List<ToolExecutionLog> toolLogs,
                             AgentLoopObserver observer,
                             int step,
                             AgentLoopStatus status,
                             String detail,
                             List<String> toolNames) {
        execution.setStatus(status);
        AgentLoopTrace trace = new AgentLoopTrace();
        trace.setStep(step);
        trace.setStatus(status);
        trace.setDetail(detail);
        trace.getToolNames().addAll(toolNames);
        execution.getTraces().add(trace);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("step", step);
        payload.put("status", status.name());
        payload.put("detail", detail);
        if (!toolNames.isEmpty()) {
            payload.put("toolNames", toolNames);
        }
        toolLogs.add(new ToolExecutionLog("agentLoop." + status.name().toLowerCase(), payload));
        notifyTrace(observer, trace);
    }

    private void notifyTrace(AgentLoopObserver observer, AgentLoopTrace trace) {
        try {
            observer.onTrace(trace);
        } catch (Exception ex) {
            log.warn("AgentLoop observer trace callback failed", ex);
        }
    }

    private void notifyToolExecuted(AgentLoopObserver observer, ToolExecutionLog toolLog) {
        try {
            observer.onToolExecuted(toolLog);
        } catch (Exception ex) {
            log.warn("AgentLoop observer tool callback failed", ex);
        }
    }

    private String truncatePayload(String payload) {
        if (!StringUtils.hasText(payload) || payload.length() <= 1200) {
            return payload;
        }
        return payload.substring(0, 1200) + "...";
    }

    private record TerminateDecision(String answer, String reason) {
    }
}
