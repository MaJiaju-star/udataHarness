import assert from "node:assert/strict";
import test from "node:test";
import {findToolStreamIndex, findToolExecutionIndex, completeToolCall} from "../src/toolStream.js";
import {toolStatus} from "../src/toolSummary.js";

test("Claude nameless argument deltas reuse the named placeholder even if stream IDs differ", () => {
    const tools = [{callId: "stream-msg:0:idx:2", providerCallId: "toolu-a", name: "read", streamId: "msg:0:idx:2"}];
    assert.equal(findToolStreamIndex(tools, {callId: "toolu-a", streamId: "msg:0:2"}), 0);
    assert.equal(findToolStreamIndex(tools, {callId: "toolu-a", streamId: "msg:0:idx:2", toolName: "read"}), 0);
    assert.equal(tools.length, 1);
});

test("parallel same-name calls are matched by provider identity rather than name or index collision", () => {
    const tools = [
        {callId: "a", providerCallId: "toolu-a", streamId: "msg:0:0", name: "read"},
        {callId: "b", providerCallId: "toolu-b", streamId: "msg:0:1", name: "read"}
    ];
    assert.equal(findToolStreamIndex(tools, {callId: "toolu-b", streamId: "msg:0:0"}), 1);
    assert.equal(findToolStreamIndex(tools, {callId: "a"}), 0);
    assert.equal(findToolStreamIndex(tools, {streamId: "msg:0:1"}), 1);
    assert.equal(findToolStreamIndex(tools, {}), -1);
    assert.equal(findToolStreamIndex(tools, {streamId: "unknown", callId: "unknown"}), -1);
    assert.equal(findToolStreamIndex(tools, {streamId: "msg:0:0", callId: "toolu-new"}), -1);
});

test("out-of-order completions leave other parallel calls running and retain errors", () => {
    const tools = [
        {callId: "g", name: "grep", running: true, executionStarted: true},
        {callId: "r1", providerCallId: "provider-r1", name: "read", running: true, executionStarted: true},
        {callId: "r2", name: "read", running: true, executionStarted: true}
    ];
    for (const event of [
        {callId: "r2", content: "second read", durationMs: 5},
        {callId: "provider-r1", error: "read timed out", durationMs: 50}
    ]) {
        const index = findToolExecutionIndex(tools, event);
        tools[index] = completeToolCall(tools[index], event);
    }
    assert.equal(toolStatus(tools[0]).kind, "running");
    assert.equal(toolStatus(tools[1]).kind, "error");
    assert.equal(toolStatus(tools[2]).kind, "success");
    assert.equal(tools[2].output, "second read");
    assert.equal(findToolExecutionIndex(tools, {callId: "unknown"}), -1);
    assert.equal(findToolExecutionIndex(tools, {}), 0);
});
