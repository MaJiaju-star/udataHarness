// Match provider call identity before transport stream identity. Some providers
// omit tool names on deltas or change index formatting between stream phases.
export function findToolStreamIndex(tools, event) {
    if (event.callId) {
        const index = tools.findIndex(tool => tool.providerCallId === event.callId || tool.callId === event.callId);
        if (index >= 0) return index;
    }
    return event.streamId ? tools.findIndex(tool => tool.streamId === event.streamId
        && (!event.callId || !tool.providerCallId || tool.providerCallId === event.callId)) : -1;
}

// Execution events can finish out of order, including several calls to the same tool.
export function findToolExecutionIndex(tools, event) {
    return event.callId
        ? tools.findIndex(tool => tool.callId === event.callId || tool.providerCallId === event.callId)
        : tools.findIndex(tool => tool.running);
}

export function completeToolCall(tool, event) {
    return {...tool, running: false, generating: false, durationMs: event.durationMs,
        output: event.error || event.content, error: Boolean(event.error),
        editDiff: event.editDiff, bashOutput: event.bashOutput};
}
