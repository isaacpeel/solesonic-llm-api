package com.solesonic.model.push;

/**
 * How often the viewer should report itself again while the chat stays visible. The server owns
 * the interval, so it always sits inside the presence time to live.
 */
public record PushPresenceResponse(long heartbeatSeconds) {
}
