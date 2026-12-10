package com.luminawalk.ai.agent.loop;

import com.luminawalk.ai.agent.intent.IntentPlan;
import com.luminawalk.ai.dto.ScenePlaceSearchResultDTO;
import com.luminawalk.ai.dto.ShopSearchResultDTO;
import com.luminawalk.ai.dto.ShopToolDTO;
import com.luminawalk.ai.tool.DianPingAgentTools;
import com.luminawalk.component.AgentLoopObserver;
import com.luminawalk.component.AppMetrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/** Dispatches validated place conditions without asking the model to generate them again. */
@Slf4j
@Component
@RequiredArgsConstructor
public class PlaceDiscoveryPipeline {

    private final DianPingAgentTools tools;
    private final AppMetrics appMetrics;

    public AgentLoopExecution execute(IntentPlan plan, List<ToolExecutionLog> toolLogs, AgentLoopObserver observer) {
        AgentLoopExecution execution = new AgentLoopExecution();
        String toolName = plan.scene() == null ? "searchShopsByCityAndCategory" : "searchPlacesByCityAndScene";
        trace(execution, observer, 1, AgentLoopStatus.EXECUTING, "按已校验条件查询地点", toolName);
        try {
            String answer;
            Object toolResult;
            if (plan.scene() == null) {
                ShopSearchResultDTO result = tools.searchShopsByCityAndCategory(
                        plan.city(), plan.category(), plan.area(), plan.topN());
                toolResult = result;
                answer = structuredAnswer(plan, result);
            } else {
                ScenePlaceSearchResultDTO result = tools.searchPlacesByCityAndScene(
                        plan.city(), plan.scene(), plan.category(), plan.area(), plan.topN());
                toolResult = result;
                answer = sceneAnswer(plan, result);
            }
            ToolExecutionLog logEntry = new ToolExecutionLog(toolName, toolResult);
            toolLogs.add(logEntry);
            appMetrics.recordToolCall(toolName);
            notifyTool(observer, logEntry);
            execution.setFinalAnswer(answer);
            trace(execution, observer, 2, AgentLoopStatus.FINISHED, "地点查询已完成", toolName);
        } catch (Exception ex) {
            log.warn("Place discovery failed for tool={}", toolName, ex);
            execution.setErrorMessage("地点查询执行失败：" + ex.getClass().getSimpleName());
            execution.setFinalAnswer("地点资料查询暂时失败，请稍后重试。");
            trace(execution, observer, 2, AgentLoopStatus.ERROR, execution.getErrorMessage(), toolName);
        }
        execution.setTotalSteps(1);
        return execution;
    }

    private String structuredAnswer(IntentPlan plan, ShopSearchResultDTO result) {
        if ("NO_MATCH".equals(result.status())) {
            return "当前平台地点库没有符合「" + safe(plan.city()) + " · " + safe(plan.category())
                    + areaSuffix(plan.area()) + "」的记录。";
        }
        if (!"OK".equals(result.status())) {
            return "本次地点查询未得到可靠结果：" + safe(result.notice());
        }
        StringBuilder answer = new StringBuilder("平台地点库中找到「")
                .append(safe(plan.city())).append(" · ").append(safe(plan.category()))
                .append(areaSuffix(plan.area())).append("」本次返回 ").append(result.shops().size())
                .append(" 条记录（按地点 ID 排序）：\n");
        appendShops(answer, result.shops());
        if ("POPULAR".equals(plan.sort())) {
            answer.append("\n当前没有可核验的热度排序依据，以上顺序不代表“最热门”。");
        }
        appendDemoNotice(answer, result.shops());
        return answer.toString();
    }

    private String sceneAnswer(IntentPlan plan, ScenePlaceSearchResultDTO result) {
        String target = safe(plan.city()) + (plan.category() == null ? "" : " · " + safe(plan.category()))
                + areaSuffix(plan.area());
        if ("NO_CITY_CANDIDATES".equals(result.status())) {
            return "当前平台地点库没有符合「" + target + "」的地点记录，无法核实哪里适合拍「"
                    + safe(plan.scene()) + "」。";
        }
        if ("NO_SCENE_EVIDENCE".equals(result.status())) {
            return "当前平台在「" + target + "」的地点资料及关联笔记中，未找到明确提及「"
                    + safe(plan.scene()) + "」的证据，无法据此核实哪里适合拍摄。";
        }
        if (!"OK".equals(result.status())) {
            return "本次场景查询未得到可靠结果：" + safe(result.notice());
        }
        StringBuilder answer = new StringBuilder("平台在「").append(target).append("」本次返回 ")
                .append(result.hits().size()).append(" 条明确提及「").append(safe(plan.scene()))
                .append("」的地点记录（仅为待核实候选）：\n");
        for (int i = 0; i < result.hits().size(); i++) {
            ScenePlaceSearchResultDTO.Hit hit = result.hits().get(i);
            ShopToolDTO shop = hit.shop();
            answer.append(i + 1).append(". ").append(safe(shop.getName()))
                    .append("（地点 ID ").append(shop.getShopId());
            if (shop.getArea() != null && !shop.getArea().isBlank()) {
                answer.append("，商圈：").append(safe(shop.getArea()));
            }
            answer.append("；证据：").append(evidenceLabel(hit)).append("）\n");
        }
        answer.append("资料提及场景不等于实地适合拍摄，开放与拍摄许可仍需核实。");
        appendDemoNotice(answer, result.hits().stream().map(ScenePlaceSearchResultDTO.Hit::shop).toList());
        return answer.toString();
    }

    private void appendShops(StringBuilder answer, List<ShopToolDTO> shops) {
        for (int i = 0; i < shops.size(); i++) {
            ShopToolDTO shop = shops.get(i);
            answer.append(i + 1).append(". ").append(safe(shop.getName()))
                    .append("（地点 ID ").append(shop.getShopId());
            if (shop.getArea() != null && !shop.getArea().isBlank()) {
                answer.append("，商圈：").append(safe(shop.getArea()));
            }
            answer.append("）\n");
        }
    }

    private void appendDemoNotice(StringBuilder answer, List<ShopToolDTO> shops) {
        long demoCount = shops.stream().filter(this::isDemo).count();
        if (demoCount == 0) return;
        if (demoCount == shops.size()) {
            answer.append("\n以上均为虚构演示地点，不能当作真实可到访推荐。");
        } else {
            answer.append("\n名称标注“演示”的记录为虚构数据，不能当作真实可到访推荐。");
        }
    }

    private boolean isDemo(ShopToolDTO shop) {
        return shop.getName() != null && shop.getName().contains("演示")
                || shop.getAddress() != null && shop.getAddress().contains("虚构演示");
    }

    private String evidenceLabel(ScenePlaceSearchResultDTO.Hit hit) {
        return switch (hit.evidenceType()) {
            case "SHOP_NAME" -> "地点名称（ID " + hit.evidenceId() + "）";
            case "SHOP_AREA" -> "商圈字段（地点 ID " + hit.evidenceId() + "）";
            case "SHOP_ADDRESS" -> "地址字段（地点 ID " + hit.evidenceId() + "）";
            case "BLOG_TITLE" -> "关联摄影笔记标题（笔记 ID " + hit.evidenceId() + "）";
            case "BLOG_CONTENT" -> "关联摄影笔记正文（笔记 ID " + hit.evidenceId() + "）";
            default -> "来源 ID " + hit.evidenceId();
        };
    }

    private String areaSuffix(String area) {
        return area == null || area.isBlank() ? "" : " · " + safe(area);
    }

    private String safe(String value) {
        return value == null ? "" : value.replace('\n', ' ').replace('\r', ' ').trim();
    }

    private void trace(AgentLoopExecution execution, AgentLoopObserver observer, int step,
                       AgentLoopStatus status, String detail, String toolName) {
        execution.setStatus(status);
        AgentLoopTrace trace = new AgentLoopTrace();
        trace.setStep(step);
        trace.setStatus(status);
        trace.setDetail(detail);
        trace.getToolNames().add(toolName);
        execution.getTraces().add(trace);
        try {
            observer.onTrace(trace);
        } catch (Exception ex) {
            log.warn("Place discovery trace observer failed", ex);
        }
    }

    private void notifyTool(AgentLoopObserver observer, ToolExecutionLog logEntry) {
        try {
            observer.onToolExecuted(logEntry);
        } catch (Exception ex) {
            log.warn("Place discovery tool observer failed", ex);
        }
    }
}
