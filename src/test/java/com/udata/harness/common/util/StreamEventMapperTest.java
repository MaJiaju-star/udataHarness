package com.udata.harness.common.util;

import com.udata.harness.common.support.ToolCallStreamEvent;
import org.junit.jupiter.api.Test;
import org.noear.snack4.ONode;
import org.noear.solon.Utils;
import org.noear.solon.ai.AiUsage;
import org.noear.solon.ai.agent.AgentSession;
import org.noear.solon.ai.agent.session.InMemoryAgentSession;
import org.noear.solon.ai.agent.react.ReActResponse;
import org.noear.solon.ai.agent.react.ReActTrace;
import org.noear.solon.ai.agent.react.RunEndEvent;
import org.noear.solon.ai.agent.react.intercept.HITLTask;
import org.noear.solon.ai.agent.react.task.ReasonDeltaEvent;
import org.noear.solon.ai.agent.react.task.ReasonEndEvent;
import org.noear.solon.ai.agent.react.task.ReasonStartEvent;
import org.noear.solon.ai.harness.agent.TaskTalent;
import org.noear.solon.ai.harness.agent.TaskWrapEvent;
import org.noear.solon.ai.chat.ChatResponse;
import org.noear.solon.ai.chat.event.ChatEvent;
import org.noear.solon.ai.chat.event.ChatEventDefault;
import org.noear.solon.ai.chat.event.ChatEventType;
import org.noear.solon.ai.chat.message.AssistantMessage;
import org.noear.solon.ai.chat.message.ChatMessage;
import org.noear.solon.ai.chat.tool.ToolCall;
import org.noear.solon.ai.chat.tool.ToolResult;
import org.noear.solon.ai.agent.react.task.ToolCallEndEvent;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证后端与 React 前端之间的 HITL SSE 事件契约。
 */
class StreamEventMapperTest {
    @Test void structuredToolErrorsRemainErrorsWithoutAThrownException() {
        ChatMessage result = ChatMessage.ofTool(ToolResult.error("read failed"), "read", "read-1", false);
        ToolCallEndEvent end = new ToolCallEndEvent(new ReActTrace(), "read-1", "read",
                Collections.emptyMap(), result, true, null, 10);
        ONode event = ONode.ofJson(StreamEventMapper.map(end));
        assertEquals("read failed", event.get("error").getString());
        assertEquals("read-1", event.get("callId").getString());
    }

    @Test
    void exposesReviewDiffButNotInternalFileVersionMetadata() {
        ToolResult result = ToolResult.success("edited");
        result.metas().put("editDiff", Collections.singletonMap("patch", "-old\n+new\n"));
        result.metas().put("sourceHash", "internal-version");
        ChatMessage observation = ChatMessage.ofTool(result, "edit", "call-edit", false);
        ToolCallEndEvent finished = new ToolCallEndEvent(new ReActTrace(), "call-edit", "edit",
                Collections.emptyMap(), observation, false, null, 10);
        String json = StreamEventMapper.map(finished);
        ONode event = ONode.ofJson(json);
        assertEquals("-old\n+new\n", event.get("editDiff").get("patch").getString());
        assertFalse(json.contains("sourceHash"));
        assertFalse(json.contains("internal-version"));
        ChatMessage restored = ChatMessage.fromJson(ChatMessage.toJson(observation));
        assertTrue(restored.getMetadata().containsKey("editDiff"));
    }

    @Test
    void identifiesOnlyTheSuspendedReasonAsReplay() {
        ReActTrace trace = new ReActTrace();
        String reasonId = trace.getCurrentTurnId();
        ReasonStartEvent originalReason = new ReasonStartEvent(trace, "system");

        assertTrue(StreamEventMapper.isReasonReplay(originalReason, reasonId));
        assertFalse(StreamEventMapper.isReasonReplay(originalReason, "another-reason"));
        assertFalse(StreamEventMapper.isReasonReplay(originalReason, null));
    }

    @Test
    void mapsReasonStartWithoutAssistantText() {
        ReasonStartEvent reasonStart = new ReasonStartEvent(new ReActTrace(), "system");

        ONode event = ONode.ofJson(StreamEventMapper.map(reasonStart));

        assertEquals("reason_start", event.get("type").getString());
        assertFalse(event.hasKey("content"));
    }

    @Test
    void marksThinkingEndAsFinished() {
        ChatEvent thinkingEnd = ChatEventDefault.of(ChatEventType.THINKING_END).build();
        ReasonDeltaEvent reason = new ReasonDeltaEvent(new ReActTrace(), thinkingEnd);

        ONode event = ONode.ofJson(StreamEventMapper.map(reason));

        assertEquals("thinking", event.get("type").getString());
        assertTrue(event.get("finished").getBoolean());
    }

    @Test
    void doesNotExposeSyntheticHitlTextInEitherPermissionMode() {
        for (String marker : new String[]{"高危操作，需要人工介入确认。", "等待自定义工具授权"}) {
            AgentSession session = InMemoryAgentSession.of("hitl-placeholder");
            session.pending(true, marker);
            ReActTrace trace = new ReActTrace() {
                @Override public AgentSession getSession() { return session; }
            };
            trace.setFinalAnswer(marker, true);
            for (ChatEvent chatEvent : new ChatEvent[]{
                    ChatEventDefault.of(ChatEventType.TEXT_DELTA).text(marker).build(),
                    ChatEventDefault.of(ChatEventType.TEXT_END).build()}) {
                ONode event = ONode.ofJson(StreamEventMapper.map(new ReasonDeltaEvent(trace, chatEvent)));
                assertEquals("reason_interrupted", event.get("type").getString());
                assertFalse(event.hasKey("content"));
                assertEquals(trace.getCurrentTurnId(), event.get("reasonId").getString());
            }
            // Real model text remains visible, including when it happens to quote the same sentence.
            session.pending(false, null);
            ONode realText = ONode.ofJson(StreamEventMapper.map(new ReasonDeltaEvent(trace,
                    ChatEventDefault.of(ChatEventType.TEXT_DELTA).text(marker).build())));
            assertEquals("text", realText.get("type").getString());
            assertEquals(marker, realText.get("content").getString());
        }
    }

    @Test
    void pendingTraceDoesNotHideUnrelatedModelTextOrThinking() {
        AgentSession session = InMemoryAgentSession.of("hitl-real-content");
        session.pending(true, "等待授权");
        ReActTrace trace = new ReActTrace() {
            @Override public AgentSession getSession() { return session; }
        };
        trace.setFinalAnswer("等待授权", true);
        ONode event = ONode.ofJson(StreamEventMapper.map(new ReasonDeltaEvent(trace,
                ChatEventDefault.of(ChatEventType.TEXT_DELTA).text("真正的模型正文").build())));
        assertEquals("text", event.get("type").getString());
        assertEquals("真正的模型正文", event.get("content").getString());
        ReasonDeltaEvent thinkingEnd = new ReasonDeltaEvent(trace,
                ChatEventDefault.of(ChatEventType.THINKING_END).build());
        assertEquals("thinking", ONode.ofJson(StreamEventMapper.map(thinkingEnd)).get("type").getString());
    }

    @Test
    void marksAccumulatedTextFromToolCallReasonAsReplayCandidate() {
        AssistantMessage toolCallMessage = (AssistantMessage) ChatMessage.fromJson(
                "{\"role\":\"assistant\","
                        + "\"content\":\"好的，我先读取文件并分析数据。\","
                        + "\"toolCalls\":[{\"id\":\"call-1\",\"name\":\"read\","
                        + "\"arguments\":{\"file_path\":\"data.csv\"}}]}");
        ReasonEndEvent toolCallReason = new ReasonEndEvent(
                new ReActTrace(), streamingResponse(), toolCallMessage, 10L);

        ONode event = ONode.ofJson(StreamEventMapper.map(toolCallReason));

        assertTrue(toolCallReason.isToolCalls());
        assertEquals("text_replay", event.get("type").getString());
        assertEquals("好的，我先读取文件并分析数据。", event.get("content").getString());
    }

    @Test
    void preservesThinkingWhenToolCallFinishesInTheSameChunk() {
        AssistantMessage toolCallMessage = (AssistantMessage) ChatMessage.fromJson(
                "{\"role\":\"assistant\","
                        + "\"toolCalls\":[{\"id\":\"call-2\",\"name\":\"bash\","
                        + "\"arguments\":{\"command\":\"python analyze.py\"}}]}");
        AssistantMessage thinkingWithToolCall = new AssistantMessage(
                "",
                "我需要根据第一次工具结果继续分析。",
                toolCallMessage.getToolCalls(),
                null);
        ReasonEndEvent reason = new ReasonEndEvent(
                new ReActTrace(), streamingResponse(), thinkingWithToolCall, 10L);

        ONode event = ONode.ofJson(StreamEventMapper.map(reason));

        assertTrue(reason.isToolCalls());
        assertEquals("thinking", event.get("type").getString());
        assertEquals("我需要根据第一次工具结果继续分析。", event.get("content").getString());
    }

    @Test
    void mapsHitlSuspensionAsPendingInsteadOfError() {
        AgentSession session = InMemoryAgentSession.of("pending-session");
        session.pending(true, "高危操作，需要人工介入确认。");
        ReActTrace trace = new ReActTrace();
        trace.setFinalAnswer("高危操作，需要人工介入确认。");
        ReActResponse response = new ReActResponse(
                session,
                trace,
                ChatMessage.ofAssistant("高危操作，需要人工介入确认。"));

        ONode event = ONode.ofJson(StreamEventMapper.map(new RunEndEvent(trace, response)));

        assertEquals("run_pending", event.get("type").getString());
        assertFalse(event.hasKey("content"));
    }

    @Test
    void mapsEveryTaskInBatchWithStableCallUuid() {
        HITLTask first = new HITLTask(
                "call-1", "bash", Utils.asMap("command", "node --version"), "需要确认");
        HITLTask second = new HITLTask(
                "call-2", "bash", Utils.asMap("command", "python --version"), "需要确认");

        ONode event = ONode.ofJson(StreamEventMapper.hitl(Utils.asList(first, second)));

        assertEquals("hitl", event.get("type").getString());
        assertEquals(2, event.get("count").getInt());
        assertEquals("call-1", event.get("callUuid").getString());
        assertEquals("call-1", event.get("tasks").get(0).get("callUuid").getString());
        assertEquals("call-2", event.get("tasks").get(1).get("callUuid").getString());
        assertEquals("bash", event.get("tasks").get(1).get("toolName").getString());
    }

    @Test
    void mapsToolArgumentDeltasWithStableStreamId() {
        ReActTrace trace = new ReActTrace();
        ToolCall shard = new ToolCall("0", "provider-call", "read", "{\"file_", null);
        ChatEvent chatEvent = ChatEventDefault.of(ChatEventType.TOOL_CALL_ARGS_DELTA)
                .responseId("response-1")
                .step(0)
                .toolCallId("provider-call")
                .toolCall(shard)
                .text("{\"file_")
                .build();

        ONode event = ONode.ofJson(StreamEventMapper.map(new ToolCallStreamEvent(trace, chatEvent)));

        assertEquals("tool_args_delta", event.get("type").getString());
        assertEquals("response-1:0:0", event.get("streamId").getString());
        assertEquals("read", event.get("toolName").getString());
        assertEquals("{\"file_", event.get("content").getString());
    }

    @Test
    void anthropicBlockStartDeltaAndCoreEndShareOneStreamIdentity() {
        ReActTrace trace = new ReActTrace();
        ToolCall tool = new ToolCall("idx:2", "toolu-abc", "read", "{\"file_path\":\"a.java\"}", null);
        ChatEvent start = ChatEventDefault.of(ChatEventType.TOOL_CALL_START)
                .responseId("msg-claude").step(0).index(2).toolCallId("toolu-abc").toolCall(tool).build();
        // Anthropic input_json_delta has a block index and call ID, but no ToolCall/name.
        ChatEvent delta = ChatEventDefault.of(ChatEventType.TOOL_CALL_ARGS_DELTA)
                .responseId("msg-claude").step(0).index(2).toolCallId("toolu-abc").text("{\"file_path\":").build();
        // Core-generated end has ToolCall.index=idx:2 and no explicit event index.
        ChatEvent end = ChatEventDefault.of(ChatEventType.TOOL_CALL_END)
                .responseId("msg-claude").step(0).toolCallId("toolu-abc").toolCall(tool)
                .text("{\"file_path\":\"a.java\"}").build();
        String expected = "msg-claude:0:2";
        for (ChatEvent event : new ChatEvent[]{start, delta, end}) {
            Map<String, Object> mapped = StreamEventMapper.mapData(new ToolCallStreamEvent(trace, event));
            assertEquals(expected, mapped.get("streamId"));
            assertEquals("toolu-abc", mapped.get("callId"));
        }
        ChatEvent another = ChatEventDefault.of(ChatEventType.TOOL_CALL_ARGS_DELTA)
                .responseId("msg-claude").step(0).index(3).toolCallId("toolu-other").text("{}").build();
        assertNotEquals(expected, new ToolCallStreamEvent(trace, another).getStreamId());
    }

    @Test
    void mapsWrappedSubagentEventWithTaskContext() {
        ReActTrace parentTrace = new ReActTrace();
        ChatEvent textDelta = ChatEventDefault.of(ChatEventType.TEXT_DELTA)
                .text("正在分析后端模块")
                .build();
        ReasonDeltaEvent childEvent = new ReasonDeltaEvent(new ReActTrace(), textDelta);
        TaskTalent.MultiTaskOp task = new TaskTalent.MultiTaskOp();
        task.index = 2;
        task.agent_name = "explore";
        task.description = "分析后端模块";
        TaskWrapEvent wrapped = new TaskWrapEvent(
                parentTrace, "task-2", task, true, childEvent);

        ONode event = ONode.ofJson(StreamEventMapper.map(wrapped));

        assertEquals("subagent_event", event.get("type").getString());
        assertEquals("text", event.get("subtype").getString());
        assertEquals("task-2", event.get("taskId").getString());
        assertEquals(2, event.get("taskIndex").getInt());
        assertEquals("explore", event.get("agentName").getString());
        assertEquals("分析后端模块", event.get("description").getString());
        assertEquals("正在分析后端模块", event.get("content").getString());
        assertTrue(event.get("multitask").getBoolean());

        TaskWrapEvent sameAgentSecondTask = new TaskWrapEvent(
                parentTrace, "task-3", task, true, childEvent);
        ONode secondEvent = ONode.ofJson(StreamEventMapper.map(sameAgentSecondTask));
        assertNotEquals(
                event.get("subagentId").getString(),
                secondEvent.get("subagentId").getString());
    }

    @Test
    void mapsModelUsageButOnlyTimingFromMixedRunMetrics() {
        AiUsage usage = new AiUsage(100, 20, 40, 160, 8, 60, null);
        ChatResponse response = (ChatResponse) Proxy.newProxyInstance(
                ChatResponse.class.getClassLoader(),
                new Class<?>[]{ChatResponse.class},
                (proxy, method, args) -> {
                    if ("getUsage".equals(method.getName())) return usage;
                    if ("isFinished".equals(method.getName())) return true;
                    return method.getReturnType() == boolean.class ? false : null;
                });
        ReasonEndEvent reason = new ReasonEndEvent(
                new ReActTrace(), response, ChatMessage.ofAssistant("完成"), 10L);
        ONode reasonEvent = ONode.ofJson(StreamEventMapper.map(reason));

        assertEquals(100, reasonEvent.get("usage").get("promptTokens").getInt());
        assertEquals(60, reasonEvent.get("usage").get("cacheReadInputTokens").getInt());

        AgentSession session = InMemoryAgentSession.of("metrics-session");
        ReActResponse runResponse = new ReActResponse(
                session, new ReActTrace(), ChatMessage.ofAssistant("完成"));
        runResponse.getMetrics().setPromptTokens(100);
        runResponse.getMetrics().setThinkTokens(20);
        runResponse.getMetrics().setCompletionTokens(40);
        runResponse.getMetrics().setTotalTokens(140);
        runResponse.getMetrics().setCacheCreationInputTokens(5);
        runResponse.getMetrics().setCacheReadInputTokens(60);
        runResponse.getMetrics().setTotalDuration(2000);
        ONode runEvent = ONode.ofJson(StreamEventMapper.map(new RunEndEvent(
                runResponse.getTrace(), runResponse)));

        assertEquals(2000, runEvent.get("durationMs").getInt());
        // Framework metrics may include child Agents; never publish them as main usage.
        assertEquals("run", runEvent.get("usageScope").getString());
        assertFalse(runEvent.hasKey("usage"));
        assertFalse(runEvent.hasKey("tokensPerSecond"));
    }

    private ChatResponse streamingResponse() {
        return (ChatResponse) Proxy.newProxyInstance(
                ChatResponse.class.getClassLoader(),
                new Class<?>[]{ChatResponse.class},
                (proxy, method, args) -> method.getReturnType() == boolean.class ? false : null);
    }
}
