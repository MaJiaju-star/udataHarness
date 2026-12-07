package com.udata.harness.common.util;

import com.udata.harness.common.support.ToolCallStreamEvent;
import org.noear.snack4.ONode;
import org.noear.solon.Utils;
import org.noear.solon.ai.AiUsage;
import org.noear.solon.ai.agent.AgentEvent;
import org.noear.solon.ai.agent.AgentSession;
import org.noear.solon.ai.agent.trace.Metrics;
import org.noear.solon.ai.agent.react.RunEndEvent;
import org.noear.solon.ai.agent.react.RunStartEvent;
import org.noear.solon.ai.agent.react.task.ReasonDeltaEvent;
import org.noear.solon.ai.agent.react.task.ReasonEndEvent;
import org.noear.solon.ai.agent.react.task.ReasonStartEvent;
import org.noear.solon.ai.agent.react.task.ToolCallEndEvent;
import org.noear.solon.ai.agent.react.task.ToolCallStartEvent;
import org.noear.solon.ai.harness.agent.TaskWrapEvent;
import org.noear.solon.ai.agent.react.intercept.HITLTask;
import org.noear.solon.ai.chat.event.ChatEventType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 将 Solon AI AgentEvent 转换成前端稳定的 JSON 事件协议。
 *
 * <p>映射层隔离框架类型和 UI 协议；未知 Event 降级为通用 chunk 事件，避免框架
 * 增加事件类型时导致前端解析失败。</p>
 */
public final class StreamEventMapper {
    private StreamEventMapper() {
    }

    /**
     * 构造会话首事件，告知前端本次运行的 sessionId。
     *
     * @param sessionId 会话标识
     * @return 序列化后的 SSE 事件 JSON
     */
    public static String session(String sessionId) {
        Map<String, Object> event = base("session", null);
        event.put("sessionId", sessionId);
        return ONode.serialize(event);
    }

    /**
     * 构造错误事件。
     *
     * @param message 错误描述
     * @return 序列化后的 SSE 事件 JSON
     */
    public static String error(String message) {
        Map<String, Object> event = base("error", null);
        event.put("message", message);
        return ONode.serialize(event);
    }

    /**
     * 将单个挂起任务包装为审批事件。
     *
     * @param task 待审批任务
     * @return 序列化后的 SSE 事件 JSON
     */
    public static String hitl(HITLTask task) {
        return hitl(Utils.asList(task));
    }

    /**
     * 将同一轮批量挂起的工具调用合并成一张审批事件。
     *
     * <p>顶层保留第一项的旧字段以兼容已有前端；新前端应读取 tasks，并将所有
     * callUuid 一并提交，保证 Harness 恢复前整批调用都已有明确决策。</p>
     *
     * @param tasks 同一轮挂起的全部任务
     * @return 序列化后的 SSE 事件 JSON
     */
    public static String hitl(List<HITLTask> tasks) {
        Map<String, Object> event = base("hitl", null);
        List<Map<String, Object>> items = new ArrayList<>();
        if (tasks != null) {
            for (HITLTask task : tasks) {
                if (task != null) {
                    items.add(hitlTask(task));
                }
            }
        }
        if (!items.isEmpty()) {
            Map<String, Object> first = items.get(0);
            event.put("callUuid", first.get("callUuid"));
            event.put("toolName", first.get("toolName"));
            event.put("args", first.get("args"));
            event.put("comment", first.get("comment"));
        }
        event.put("tasks", items);
        event.put("count", items.size());
        return ONode.serialize(event);
    }

    /**
     * 将单个挂起任务转换为前端字段。
     *
     * @param task 待审批任务
     * @return 含 callUuid/toolName/args/comment 的字段映射
     */
    private static Map<String, Object> hitlTask(HITLTask task) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("callUuid", task.getCallUuid());
        item.put("toolName", task.getToolName());
        item.put("args", task.getArgs());
        item.put("comment", task.getComment());
        return item;
    }

    /**
     * 判断 Event 是否是 HITL 恢复时对挂起前 Reason 的重放。
     *
     * <p>Solon Flow 从 ToolCall 节点恢复时可能再次发射上一 Reason 的事件；
     * {@code reasonId} 保持不变。只过滤 Reason 事件，不影响同一次恢复中新生成的
     * ToolCall 事件和具有新 reasonId 的模型文本。</p>
     *
     * @param event 当前事件
     * @param suspendedReasonId 挂起前的 reasonId，为空表示无挂起
     * @return 属于重放时返回 true
     */
    public static boolean isReasonReplay(AgentEvent event, String suspendedReasonId) {
        if (suspendedReasonId == null) {
            return false;
        }
        if (event instanceof ReasonStartEvent) {
            ReasonStartEvent reason = (ReasonStartEvent) event;
            return suspendedReasonId.equals(reason.getReasonId());
        }
        if (event instanceof ReasonDeltaEvent) {
            ReasonDeltaEvent reason = (ReasonDeltaEvent) event;
            return suspendedReasonId.equals(reason.getReasonId());
        }
        return event instanceof ReasonEndEvent
                && suspendedReasonId.equals(((ReasonEndEvent) event).getReasonId());
    }

    /**
     * 将框架事件映射为前端事件 JSON。
     *
     * @param agentEvent 框架事件
     * @return 序列化后的 SSE 事件 JSON
     */
    public static String map(AgentEvent agentEvent) {
        return ONode.serialize(mapData(agentEvent));
    }

    /** Map one event before serialization so the same fields can be persisted for audit. */
    public static Map<String, Object> mapData(AgentEvent agentEvent) {
        return mapEvent(agentEvent);
    }

    /**
     * 将框架事件映射为可继续补充上下文字段的结构化对象。
     *
     * @param agentEvent 框架事件
     * @return 结构化事件字段映射
     */
    private static Map<String, Object> mapEvent(AgentEvent agentEvent) {
        //1. 子智能体事件先解包子事件，再叠加 task 上下文。
        if (agentEvent instanceof TaskWrapEvent) {
            return mapTaskEvent((TaskWrapEvent) agentEvent);
        }

        //2. 按具体事件类型分派映射规则；未知类型降级为通用 chunk。
        String type = agentEvent.getClass().getSimpleName();
        Map<String, Object> event = base("chunk", agentEvent);

        if (agentEvent instanceof com.udata.harness.common.support.WorkspaceInstructionsEvent) {
            event.put("type", "project_instructions");
            event.putAll(((com.udata.harness.common.support.WorkspaceInstructionsEvent) agentEvent).getStatus());
        } else if (agentEvent instanceof RunStartEvent) {
            event.put("type", "run_start");
        } else if (agentEvent instanceof RunEndEvent) {
            RunEndEvent runEnd = (RunEndEvent) agentEvent;
            if (runEnd.getResponse().getSession().isPending()) {
                event.put("type", "run_pending");
            } else if (runEnd.isAbnormal()) {
                event.put("type", "error");
                event.put("message", runEnd.getText());
            } else {
                event.put("type", "run_end");
            }
            putRunMetrics(event, runEnd.getMetrics());
        } else if (agentEvent instanceof ToolCallStreamEvent) {
            mapToolStreamEvent(event, (ToolCallStreamEvent) agentEvent);
        } else if (agentEvent instanceof ToolCallStartEvent) {
            ToolCallStartEvent action = (ToolCallStartEvent) agentEvent;
            event.put("type", "tool_start");
            event.put("callId", action.getCallId());
            event.put("toolName", action.getToolName());
            event.put("args", action.getArgs());
            if (action.hasMeta("fileOperation")) {
                event.put("fileOperation", action.getMeta().get("fileOperation"));
            }
        } else if (agentEvent instanceof ToolCallEndEvent) {
            ToolCallEndEvent observation = (ToolCallEndEvent) agentEvent;
            event.put("type", "tool_end");
            event.put("callId", observation.getCallId());
            event.put("toolName", observation.getToolName());
            event.put("args", observation.getArgs());
            event.put("durationMs", observation.getDurationMs());
            if (observation.getResult() != null) {
                // 只传 UI 所需字段，文件版本等其他内部元数据保持不可见。
                for (String key : new String[]{"editDiff", "bashOutput"}) {
                    Object value = observation.getResult().getMetadata().get(key);
                    if (value instanceof Map) event.put(key, value);
                }
            }
            if (observation.getError() != null) {
                event.put("error", observation.getError().getMessage());
            } else if (observation.isError()) {
                event.put("error", Utils.isNotEmpty(observation.getText())
                        ? observation.getText() : "Tool execution failed");
            }
        } else if (agentEvent instanceof ReasonStartEvent) {
            ReasonStartEvent reason = (ReasonStartEvent) agentEvent;
            event.put("type", "reason_start");
            event.put("reasonId", reason.getReasonId());
        } else if (agentEvent instanceof ReasonDeltaEvent) {
            ReasonDeltaEvent reason = (ReasonDeltaEvent) agentEvent;
            AgentSession session = reason.getTrace().getSession();
            // ReAct appends synthetic TEXT_DELTA/TEXT_END events when HITL suspends.
            // Full permission auto-approves only after this segment finishes, so these
            // events must not appear as model prose in either permission mode.
            if (reason.getTrace().isAbnormal() && session != null && session.isPending()
                    && (reason.getChatEvent().is(ChatEventType.TEXT_END)
                    || (reason.getChatEvent().is(ChatEventType.TEXT_DELTA)
                    && Utils.isNotBlank(session.getPendingReason())
                    && session.getPendingReason().equals(reason.getText())))) {
                event.put("type", "reason_interrupted");
                event.put("reasonId", reason.getReasonId());
                event.put("finished", true);
                return event; // Do not let the generic text fallback reintroduce the marker.
            }
            event.put("type", reason.isThinking() ? "thinking" : "text");
            event.put("reasonId", reason.getReasonId());
            event.put("finished", reason.getChatEvent().is(ChatEventType.THINKING_END));
        } else if (agentEvent instanceof ReasonEndEvent) {
            ReasonEndEvent reason = (ReasonEndEvent) agentEvent;
            boolean hasThinking = Utils.isNotBlank(reason.getThinking());
            event.put("type", hasThinking ? "thinking" : "text_replay");
            event.put("reasonId", reason.getReasonId());
            event.put("finished", true);
            event.put("toolCalls", reason.isToolCalls());
            if (hasThinking) {
                event.put("content", reason.getThinking());
            }
            if (reason.getResponse() != null) {
                putUsage(event, reason.getResponse().getUsage(), "model_call");
            }
        } else {
            event.put("chunkType", type);
        }

        //3. 未显式设置 content 的事件统一回填文本，便于前端统一渲染。
        if (!event.containsKey("content")
                && agentEvent.hasText()
                && !(agentEvent instanceof RunEndEvent)) {
            event.put("content", agentEvent.getText());
        }
        return event;
    }

    /**
     * 解包子智能体事件，并保留父任务、子任务及内部事件类型。
     *
     * <p>前端以 taskId 聚合并行输出，subtype 则复用主智能体已有的文本、思考和
     * 工具事件语义，避免把多个子智能体的流式内容混成一段文本。</p>
     *
     * @param taskEvent 子智能体包装事件
     * @return 含父/子任务标识与 subtype 的事件字段映射
     */
    private static Map<String, Object> mapTaskEvent(TaskWrapEvent taskEvent) {
        Map<String, Object> event = mapEvent(taskEvent.getRealEvent());
        String subtype = String.valueOf(event.get("type"));
        String parentRunId = taskEvent.getParentRunId();
        String taskId = taskEvent.getTaskId();
        String subagentId = (parentRunId == null ? taskEvent.getRunId() : parentRunId)
                + ":" + (taskId == null ? taskEvent.getRunId() : taskId);
        event.put("type", "subagent_event");
        event.put("subtype", subtype);
        event.put("parentRunId", parentRunId);
        event.put("childRunId", taskEvent.getRunId());
        event.put("taskId", taskId);
        event.put("subagentId", subagentId);
        event.put("taskIndex", taskEvent.getTaskIndex());
        event.put("agentName", taskEvent.getTaskAgentName());
        event.put("description", taskEvent.getTaskDescription());
        event.put("multitask", taskEvent.isMultitask());
        return event;
    }

    /**
     * 将一次模型调用返回的真实 Token 用量写入 SSE 事件。
     *
     * @param event 目标事件字段映射
     * @param usage Token 用量；为空时不做写入
     * @param scope 用量作用域标识（如 model_call）
     */
    private static void putUsage(Map<String, Object> event, AiUsage usage, String scope) {
        if (usage == null) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("promptTokens", usage.promptTokens());
        data.put("thinkTokens", usage.thinkTokens());
        data.put("completionTokens", usage.completionTokens());
        data.put("totalTokens", usage.totalTokens());
        data.put("cacheCreationInputTokens", usage.cacheCreationInputTokens());
        data.put("cacheReadInputTokens", usage.cacheReadInputTokens());
        event.put("usageScope", scope);
        event.put("usage", data);
    }

    /**
     * 仅传递运行耗时。框架 Metrics 含子代理用量，不能作为主 Agent 的 Token 汇总。
     * 主 Agent 用量由独立 model_call 明细累计，避免结束时混入子代理消耗。
     *
     * @param event 目标事件字段映射
     * @param metrics 运行指标；为空时不做写入
     */
    private static void putRunMetrics(Map<String, Object> event, Metrics metrics) {
        if (metrics == null) {
            return;
        }
        event.put("usageScope", "run");
        event.put("durationMs", metrics.getTotalDuration());
    }

    /**
     * 将模型工具参数流映射为前端可增量消费的事件。
     *
     * @param event 目标事件字段映射
     * @param toolStream 工具参数流事件
     */
    private static void mapToolStreamEvent(Map<String, Object> event, ToolCallStreamEvent toolStream) {
        if (toolStream.getEventType() == ChatEventType.TOOL_CALL_START) {
            event.put("type", "tool_args_start");
        } else if (toolStream.getEventType() == ChatEventType.TOOL_CALL_ARGS_DELTA) {
            event.put("type", "tool_args_delta");
        } else {
            event.put("type", "tool_args_end");
        }
        event.put("streamId", toolStream.getStreamId());
        event.put("callId", toolStream.getCallId());
        event.put("toolName", toolStream.getToolName());
    }

    /**
     * 构造事件公共字段（type、timestamp、runId、agentName）。
     *
     * @param type 事件类型
     * @param agentEvent 源事件，可为 null
     * @return 已填充公共字段的事件映射
     */
    private static Map<String, Object> base(String type, AgentEvent agentEvent) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", type);
        event.put("timestamp", System.currentTimeMillis());
        if (agentEvent != null) {
            event.put("runId", agentEvent.getRunId());
            event.put("agentName", agentEvent.getAgentName());
        }
        return event;
    }
}
