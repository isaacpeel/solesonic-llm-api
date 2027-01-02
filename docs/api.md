# API Documentation

This document provides an overview of the Solesonic LLM API endpoints and how to interact with them.

## API Base URL

The API is available at:
- **Local Development**: `http://localhost:8080`
- **With Context Path**: `http://localhost:8080/{BASE_URI}` (when the `BASE_URI` environment variable is set)
- **Production**: Varies based on deployment (typically HTTPS on port 8443)

## Authentication

The API uses OAuth2 with JWT for authentication. All requests in production require a valid JWT token in the Authorization header:

```
Authorization: Bearer <your-jwt-token>
```

For local development, authentication may be more relaxed depending on configuration.

---

## Streaming Chat API

All chat creation and continuation happens over Server-Sent Events (SSE). There is no non-streaming chat creation endpoint.

`{userId}` must be the subject of the bearer token, and `{chatId}` must name a chat that user owns —
otherwise `403`. An unknown `{chatId}` is `404`.

A user with no [model access key](#model-access-keys) is refused by both send endpoints with `403`
and a JSON body, before anything is persisted — no chat, no message, no `RUN_STARTED`:

```json
{ "code": "LLM_KEY_MISSING", "message": "Model access isn't configured for your account. Ask an administrator." }
```

A key removed while a turn is already running ends that turn with `RUN_ERROR` code `LLM_KEY_MISSING`.

### Start Streaming Chat

- **Endpoint**: `POST /streaming/chats/users/{userId}`
- **Produces**: `text/event-stream`
- **Path Parameters**:
  - `userId` (UUID): The user starting the chat
- **Request Body**: `ChatRequest`

### Continue Streaming Chat

- **Endpoint**: `PUT /streaming/chats/{chatId}/users/{userId}`
- **Produces**: `text/event-stream`
- **Path Parameters**:
  - `chatId` (UUID): The existing chat session to continue
  - `userId` (UUID): The user continuing the chat
- **Request Headers**:
  - `Last-Event-ID` (optional, deprecated): Replays instead of starting a turn, exactly as the
    resume endpoint does, including its status codes. Kept for clients that already do this; new
    clients should use `GET .../stream`, which needs no request body.
- **Request Body**: `ChatRequest`

### Resume a Stream

- **Endpoint**: `GET /streaming/chats/{chatId}/users/{userId}/stream`
- **Produces**: `text/event-stream`
- **Request Headers**:
  - `Last-Event-ID` (optional): the `id:` of the last frame the client received. Also accepted as
    `?lastEventId=` for debuggability; the header wins when both are present. Omitted, or `0`,
    replays the whole retained stream.

Replays every buffered frame after the cursor — progress frames included, so a client's step log
survives — then continues live through the terminal frame (`RUN_FINISHED` or `RUN_ERROR`). Resuming never re-runs a turn: generation and
persistence are already independent of any listener, so this is purely a second view of work that
is happening regardless.

| Status | Meaning |
|--------|---------|
| `200` | Replaying, then live through the terminal frame |
| `204` | The turn finished and the cursor already covers every frame of it |
| `400` | `Last-Event-ID` is not a stream id — see the id format below |
| `403` | The chat is not the caller's |
| `404` | No such chat |
| `410` | The buffer expired, or the cursor predates the oldest retained frame (replaying would leave a gap) |

Every non-`200` is decided before the response is committed, so it arrives immediately rather than
as a stream that never produces anything. On `404` or `410` the fallback is `GET /chats/{chatId}`,
which returns the persisted turn.

Frames are retained for `redis.stream.retention-seconds` (default 900) past a chat's most recent
frame, on a sliding expiry.

### Cancel a Streaming Turn

- **Endpoint**: `POST /streaming/chats/{chatId}/users/{userId}/cancel`

Stops a turn in flight. The same ownership rule as every other streaming endpoint applies:
`{userId}` must be the caller, and `{chatId}` must be a chat that user owns.

| Status | Meaning |
|--------|---------|
| `202` | A cancel signal was sent. The turn is still finishing asynchronously |
| `204` | Nothing to cancel — the turn already finished, or this chat never streamed |
| `403` | The chat is not the caller's |
| `404` | No such chat |

This endpoint only confirms the signal was sent — it does not wait for the turn to actually stop.
The outcome arrives the same way every other frame does: on the already-open stream, or on a
`GET .../stream` resume, as `TEXT_MESSAGE_END` (when the assistant had started a message), a
`CUSTOM` event named `cancel`, then `RUN_FINISHED` whose `result` carries a `SYSTEM` "Chat canceled."
message. Content the model had already streamed before the cancel lands is not persisted; only that
system message is. See [Delete a Chat](#delete-a-chat) — unlike a delete, this is the way to
actually stop a turn rather than merely disown it.

### Event IDs

Every frame carries an `id:` — a Redis stream entry id of the form
`<millisecondsSinceEpoch>-<sequence>`, for example `1754062831251-1`. Ids increase monotonically
within a chat (not just within a turn) and are what `Last-Event-ID` expects back, verbatim.

Treat them as opaque strings. **Do not parse one as an integer** — `parseInt` silently discards the
sequence half, collapsing every frame emitted in the same millisecond onto one cursor value and
dropping frames on resume. To compare two ids, split on `-` and compare the halves numerically,
most significant first.

`0` is the "from the beginning" sentinel and is never the id of a real frame.

### Keepalives

While a stream is in flight and nothing has been sent for `redis.stream.keepalive-seconds`
(default 15), the server writes an SSE comment:

```
: keepalive

```

A turn that is still thinking emits no bytes at all, which is what mobile radios, load balancers
and proxies reap. Per the SSE spec a line beginning with `:` is a comment; keepalives carry no
`id:` and no `data:`, and must not advance a client's resume cursor.

Streaming responses also set `Cache-Control: no-cache` and `X-Accel-Buffering: no`, the latter so
an nginx in front of the API does not buffer away the frames whose value is in arriving early.

### Stream Event Types

Every frame is an [AG-UI](https://docs.ag-ui.com) event. The event type is sent twice: as the SSE
`event:` field, and as `type` inside the JSON `data:`, so a client that dispatches on either works.
A turn is one AG-UI run, with `threadId` = the chat id.

| Event | Description |
|-------|-------------|
| `RUN_STARTED` | First frame of every turn. `input.messages[0]` is the persisted user message — see below |
| `TEXT_MESSAGE_START` | The assistant's reply begins. Carries `messageId` and `role: "assistant"`, and `metadata` when the reply has a sound to play — see below |
| `TEXT_MESSAGE_CONTENT` | Incremental assistant response text, in `delta` |
| `TEXT_MESSAGE_END` | The assistant's reply is complete |
| `TOOL_CALL_START` / `TOOL_CALL_ARGS` / `TOOL_CALL_END` | An MCP tool is asking the user something — see [elicitation.md](elicitation.md) |
| `CUSTOM` `name: "progress"` | A long-running step started — an MCP tool, or the vision pass on one attached image |
| `CUSTOM` `name: "attachment"` | Terminal outcome for one attached image or document — see below |
| `CUSTOM` `name: "image"` | An image generated during this turn, by reference — see below |
| `CUSTOM` `name: "model3d"` | A 3D model was started, or has ended, by reference — see [3D Models](#3d-models) |
| `ACTIVITY_SNAPSHOT` | A tool's result as a card: `messageId` (the card's own id), `activityType` and `content` — see [Activity Cards](#activity-cards) |
| `CUSTOM` `name: "pipeline"` | A deploy run was started or reported on, by reference — see [Deploy Runs](#deploy-runs) |
| `CUSTOM` `name: "failure"` | A failure notification — the same `message`/`code` `RUN_ERROR` carries, plus `occurredAt` and, when the turn was traced, `traceId` — see [Trace ID](#trace-id) |
| `CUSTOM` `name: "cancel"` | The turn was cancelled; `RUN_FINISHED` follows |
| `RUN_FINISHED` | Terminal. `result` is the structured chat response — see below |
| `RUN_ERROR` | Terminal. `message` is user-facing; `code` is one of a closed set — see below. No `RUN_FINISHED` follows |

A turn that a restart of the API cuts off is finished when the API starts again: `RUN_FINISHED`, whose message is the text
written so far and a note that the app restarted. A client that resumes the stream gets it like any other ending.

A turn ends with exactly one of `RUN_FINISHED` or `RUN_ERROR`. `CUSTOM` values are the payloads
documented below, unchanged — only the envelope moved.

`messageId` on the `TEXT_MESSAGE_*` frames is a wire id for the streamed reply. It is **not** the
id of the persisted assistant row, which the chat memory writes on its own; read that from history.

**One deliberate departure from AG-UI.** AG-UI's native human-in-the-loop mechanism is an
interrupt: the run finishes with an interrupt outcome, and the client starts a new run to resume.
This API does not do that. An elicitation is streamed as a tool call inside the still-running turn,
the MCP tool call that asked stays parked, and the answer is a separate `POST` that resumes it in
place — the SSE connection stays open and no new run starts. That is what keeps resume-by-cursor,
keepalives and mid-turn image frames working across an elicitation. It is not an oversight.

### RUN_ERROR / failure Codes

`code` on both `RUN_ERROR` and the `failure` `CUSTOM` event is one of:

| Code | Meaning | What a client should do |
|------|---------|--------------------------|
| `timeout` | Generation did not finish inside the turn's deadline | Retry |
| `UPSTREAM_UNAVAILABLE` | The model server, an MCP server, or an integration it called failed in a way that may succeed on a retry | Retry |
| `RATE_LIMITED` | An upstream is throttling | Back off, then retry |
| `TOOL_FAILURE` | An MCP or local tool call failed mid-turn — Jira, Google, image generation, or the RAG pipeline | Retry; if it keeps failing, the underlying tool is broken |
| `RECONNECT_REQUIRED` | An integration's grant is gone or was never given | Nothing a retry fixes — the user must reconnect that integration |
| `VALIDATION` | The request itself was malformed or rejected before any generation was attempted | Nothing to retry — fix the request |
| `CONTEXT_LENGTH_EXCEEDED` | The conversation — history, retrieved documents, and attachments combined — exceeds the model's context window | Nothing to retry as-is — start a new conversation, or remove an attachment or some earlier messages |
| `STREAM_UNAVAILABLE` | The durable Redis stream this response is built from failed to read; the turn itself may still be running | Reconnect via `GET .../stream` to resume — see [Resume a Stream](#resume-a-stream) |
| `LLM_KEY_MISSING` | The user has no model access key, so no model may be called for them — see [Model Access Keys](#model-access-keys). The message is fixed and safe to show | Nothing a retry fixes — an administrator has to register a key |
| `internal` | Anything else | Retry; if it keeps failing, it is a server bug |

`timeout` and `internal` are lowercase for backward compatibility — they predate this table. Every
other code is upper snake case.

### image Event Payload

Emitted when a turn generates an image — `/generate_image`, or the model calling the tool itself.
It is sent as `CUSTOM` with `name: "image"`; its `value` is a `GeneratedImageSummary`, identical
in shape to the `complete` frame of [explicit generation](#image-generation):

```json
{
  "imageId": "7c2f...",
  "chatMessageId": null,
  "imageUrl": "/izzybot/images/7c2f...",
  "prompt": "a small red lighthouse",
  "model": "FLUX.1-schnell",
  "seed": 8339331079448168597,
  "width": 1024,
  "height": 1024,
  "steps": 4,
  "elapsedSeconds": 6.1,
  "fileSizeBytes": 1502931,
  "created": "2026-07-31T16:40:14Z"
}
```

Never bytes. The image data stops at the API boundary and is fetched separately from `imageUrl`.

The frame is emitted from the tool result, which lands before the model has written its first word,
so it always arrives ahead of `TEXT_MESSAGE_CONTENT` and well ahead of `RUN_FINISHED`. `chatMessageId` is `null` here —
the assistant turn it belongs to has not been written yet — and is filled in by the time the same
image appears in history.

The same references are repeated on the `RUN_FINISHED` result as `message.generatedImages`, so a client
that reconnected mid-stream and missed this frame still finalizes the turn with the image on it.
De-duplicate by `imageId`.

### Sounds on TEXT_MESSAGE_START

An A2A agent can send a sound to play with its reply (the Family Feud theme on a new game). The
reply's start frame then carries AG-UI `metadata` under the namespaced key `solesonic/sound`;
a frame without a sound has no `metadata` field at all:

```json
{
  "type": "TEXT_MESSAGE_START",
  "messageId": "…",
  "role": "assistant",
  "metadata": {
    "solesonic/sound": {
      "cueId": "sound-…",
      "soundId": "<sha256 hex of the bytes>",
      "cue": "theme",
      "playOnce": true,
      "source": { "type": "url", "value": "/izzybot/sounds/<soundId>", "mimeType": "audio/mpeg" }
    }
  }
}
```

`source` has AG-UI's `PartSource` shape, and `value` is context-relative like `imageUrl`. `cueId`
identifies this one cue — play each `cueId` once — while `soundId` identifies the clip, which is the
same every game, so never de-duplicate on it. Only the cue travels on the stream; the bytes are
fetched from `source.value`, and the clip is written to Redis in the background, so a fetch made the
instant the frame arrives can `404` once — retry it once, then stay silent.

#### Fetch a Sound

`GET /sounds/{soundId}` — any signed-in user. A sound is the same for every user and its id is only
learned from a stream the caller could read, so there is no ownership check.

| Status | Meaning |
|--------|---------|
| `200` | The clip, with its stored `Content-Type` (always `audio/*`), `ETag: "<soundId>"` and `Cache-Control: max-age=31536000, private, immutable` — the id is the hash of the bytes |
| `404` | Unknown, malformed or expired id. A clip is kept for `solesonic.a2a.sound.ttl` (7 days) after it was last cued |

### RUN_FINISHED Event Payload

```json
{
  "type": "RUN_FINISHED",
  "threadId": "0a4b...",
  "runId": "5d1e...",
  "result": { ... }
}
```

`result` is the structured chat response:

```json
{
  "id": "0a4b...",
  "message": {
    "id": "7f3c...",
    "chatId": "0a4b...",
    "messageType": "ASSISTANT",
    "message": "...",
    "generatedImages": [],
    "responseMetadata": {
      "model": "qwen3-8b",
      "id": "chatcmpl-abc123",
      "createdAt": "2026-08-27T19:22:45Z",
      "finishReason": "stop",
      "modelCalls": 1,
      "promptTokens": 1042,
      "completionTokens": 259,
      "totalTokens": 1301,
      "tokensPerSecond": 222.23,
      "promptMillis": 130.079,
      "predictedMillis": 4232.71,
      "totalMillis": 4362.789,
      "cachedPromptTokens": 7,
      "promptTokensEvaluated": 4,
      "predictedTokensGenerated": 227,
      "draftTokens": 192,
      "draftAcceptedTokens": 164,
      "routedModel": "qwen3.5-9b"
    },
    "responseMetadataCalls": [
      {
        "model": "qwen3-8b",
        "id": "chatcmpl-abc123",
        "createdAt": "2026-08-27T19:22:45Z",
        "finishReason": "stop",
        "promptTokens": 1042,
        "completionTokens": 259,
        "totalTokens": 1301,
        "tokensPerSecond": 222.23,
        "promptMillis": 130.079,
        "predictedMillis": 4232.71,
        "predictedPerSecond": 61.2,
        "cachedPromptTokens": 7,
        "promptTokensEvaluated": 4,
        "promptPerTokenMillis": 12.456,
        "promptPerSecond": 80.284,
        "predictedTokensGenerated": 227,
        "predictedPerTokenMillis": 5.674,
        "draftTokens": 192,
        "draftAcceptedTokens": 164,
        "liteLlm": {
          "callId": "e58baedb-3369-48d3-b889-98df98eb431f",
          "modelName": "qwen3.5-9b",
          "modelApiBase": "http://izzy-bot:8585/v1",
          "attemptedRetries": 0,
          "attemptedFallbacks": 0,
          "responseDurationMillis": 1930.898,
          "overheadDurationMillis": 14.345
        }
      }
    ]
  }
}
```

`responseMetadata` lives on `message`, not on the envelope — it is a genuine column on `chat_message`
(`response_metadata jsonb`), so it persists and comes back on every later read of this message,
including `GET /chats/{chatId}` history.

Every field is the model server's own accounting for the turn, copied verbatim and named after the
field it comes from. Nothing here is measured or derived by this API, so these are the server's
numbers, not an approximation of them.

- `model` is the model that actually answered, as the server named it. **A message no longer carries
  a top-level `model` field** — that column held the user's configured preference at save time, which
  is what was asked for rather than what ran, and it was stamped even onto messages no model
  produced. Read `responseMetadata.model` instead.
- `id` is the server's own completion id, and `createdAt` its timestamp for the response.
- `finishReason` is why generation stopped — `stop` for a normal completion, `tool_calls` for a turn
  that ended by calling a tool, `length` for one cut off at the token limit. It is the *last* model
  call's reason, which is the turn's.
- **The counts are the whole turn's, not one model call's.** A turn that calls a tool runs the model
  again after every tool result, and each of those round trips reports its own usage; what you get is
  the sum, with `modelCalls` saying how many went into it. `modelCalls` is 1 for an ordinary turn.
- `promptTokens` and `completionTokens` are input and output tokens; `totalTokens` is the server's
  own total, not necessarily the sum of the other two — a server that reports cached or reasoning
  tokens counts them there.
- `promptMillis` and `predictedMillis` are milliseconds spent on prompt evaluation and on generation.
  **These two are a llama.cpp extension**, taken from the non-standard `timings` object llama-server
  adds to its final response; against any other OpenAI-compatible server they are simply absent.
  Neither covers retrieval, vision description, or anything else the turn did around the model call.
- `totalMillis` is the turn's own measured wall-clock time, and is **not** simply
  `promptMillis + predictedMillis`. When a call went through a LiteLLM-style proxy it prefers the
  proxy's own measured response time (network hop and routing overhead included) over llama.cpp's
  self-reported timings, which cover only the server's own generation work. It falls back to
  `promptMillis + predictedMillis` when the call was not proxied, and is absent when neither source
  reported anything.
- `cachedPromptTokens` is how many prompt tokens were served from the model server's own prompt
  cache rather than freshly evaluated. It is the one count here that is not llama.cpp-specific — it
  is read from the standard `usage.prompt_tokens_details.cached_tokens` field when a server reports
  it, falling back to llama.cpp's `timings.cache_n` only when that is absent.
- `promptTokensEvaluated` and `predictedTokensGenerated` are llama.cpp's own token counts for the
  turn (`timings.prompt_n` / `timings.predicted_n`), summed across round trips the same way
  `promptTokens`/`completionTokens` are. They can differ slightly from those portable counts —
  `promptTokensEvaluated` excludes cache hits, while `promptTokens` includes them.
- `draftTokens` and `draftAcceptedTokens` are speculative-decoding stats (`timings.draft_n` /
  `timings.draft_n_accepted`): how many tokens a draft model proposed for the turn, and how many the
  main model kept. Both are absent unless the server is llama.cpp running with a draft model
  configured. This API does not compute an acceptance rate — divide the two yourself if you want one.
- `routedModel` is the model a LiteLLM-style proxy actually routed the turn to, which `model` cannot
  answer: a request against a model group reports the group that was asked for (`auto-model`), not
  what served it. **This one is not from the response body** — it is taken from the proxy's
  `x-litellm-model-name` response header, so it is absent against a server that is not behind such a
  proxy. When several round trips were routed differently it is the *last* call's, which is the one
  that produced the answer being read.
- `tokensPerSecond` is the generation rate a LiteLLM-style proxy reports in the final streamed usage
  chunk (`usage.tokens_per_second`), copied verbatim. **It is not a sum and it is not computed here**:
  it is the value from the last model call that reported one, which is the call that produced the
  answer being read. It is absent when no call in the turn carried the field — any server not behind
  such a proxy, and non-streamed calls, which the proxy never adds it to. Display this value
  directly; do not derive a rate from `completionTokens` and `predictedMillis`, which are not
  comparable behind a proxy.

`responseMetadataCalls` is the per-round-trip breakdown behind `responseMetadata`'s summed totals —
one entry per model call, so a tool-calling turn has several and an ordinary turn has exactly one.
Every field mirrors its counterpart on `responseMetadata` for that single call, plus fields that only
make sense per call and are never summed onto the totals:

- `predictedPerSecond` and `promptPerSecond` are llama.cpp's own measured throughput for that one
  call — generation and prompt-evaluation tokens per second, respectively. `promptPerTokenMillis` and
  `predictedPerTokenMillis` are the same measurements inverted (milliseconds per token). All four are
  llama.cpp-only and absent against any other server.
- `tokensPerSecond` here is that one call's proxy-reported rate, so a tool-calling turn shows each
  round trip's. It is a different measurement from llama.cpp's `predictedPerSecond`; both can be
  present on the same call and neither stands in for the other.
- `liteLlm` is present only when the call went through a LiteLLM-style proxy, taken from its
  `x-litellm-*` response headers rather than the response body: `callId` is the proxy's own call id
  (the join key to LiteLLM's spend logs), `modelName`/`modelApiBase` are what actually served the
  call, `attemptedRetries`/`attemptedFallbacks` count the proxy's own retry/fallback behavior, and
  `responseDurationMillis`/`overheadDurationMillis` are what `responseMetadata.totalMillis` prefers
  over llama.cpp's self-reported timings when both are available.

`responseMetadata` and `responseMetadataCalls` are both `null` on any message the model server never
reported on:

- `USER` and `SYSTEM` messages, including the `SYSTEM` message a cancelled turn writes in place of an
  answer.
- `ASSISTANT` messages for turns that never called a chat model — an A2A agent delegation is handled
  entirely by the remote agent, which has no token accounting to report.
- `ASSISTANT` messages for turns that ended before the model reported any usage.

Treat both objects as optional, and every field within either as nullable — a model server that
reports less than the documented set leaves the missing fields out, `liteLlm` itself is absent on any
call not made through a proxy, and messages persisted before a given field existed carry only what
could be carried forward.

#### Trace ID

`traceId` on an `ASSISTANT` message is the trace of the request that produced it: 32 lowercase hex
characters, the id HyperDX finds the trace by. It is on the `RUN_FINISHED` message and on every later
read of the message, in private and shared chats, and is copied when a private chat is shared. An
agent turn that asked the user something saves several assistant messages, all with the same
`traceId`.

A failed turn has no assistant message to carry it, so `traceId` is in the `failure` event's `value`
and in `progressData` on the `SYSTEM` message that records the failure. The key is left out when there
is no trace.

It is `null` on `USER` and `SYSTEM` messages (a cancelled turn's notice included), on replies written by
a scheduled job, on messages saved before the field existed, and when the request was not traced or its
trace was not sampled. Everyone who can read a message gets its `traceId`: it only identifies a trace, and
opening one needs access to HyperDX.

### RUN_STARTED Event Payload

```json
{
  "type": "RUN_STARTED",
  "threadId": "0a4b...",
  "runId": "5d1e...",
  "input": {
    "threadId": "0a4b...",
    "runId": "5d1e...",
    "messages": [
      { "id": "7f3c...", "role": "user", "content": "Your message here" }
    ],
    "tools": []
  }
}
```

`threadId` is the chat id. `input.messages[0].id` is the id of the user message persisted at the
start of the turn. Clients that uploaded attachments (see [Chat Attachments](#chat-attachments)) use
it to associate them with the rendered message.

### attachment Event Payload

Sent as `CUSTOM` with `name: "attachment"`; its `value` is:

```json
{
  "attachmentId": "3f9a...",
  "chatId": "0a4b...",
  "described": true,
  "reason": null,
  "indexed": false,
  "extractionReason": null,
  "chunkCount": null
}
```

One event shape covers both kinds of attachment, because a client renders one attachment chip either
way. An **image** moves `described`/`reason` and leaves the document fields empty. A **document**
moves `indexed`/`extractionReason`/`chunkCount` and leaves `described` at `false` with a `null`
`reason`.

The attachment pass opens with a `progress` event per attachment and closes with an `attachment`
event per attachment (both `CUSTOM`). Guarantees a client can rely on:

- **Exactly one `attachment` event per id in `ChatRequest.attachmentIds`** — including attachments
  skipped before any work started, and ones the server could not resolve at all. A client never
  has to interpret a missing event.
- **Always before `RUN_FINISHED`**, so the event lands while the assistant message is still streaming.
- **Decided before the model runs.** On a plain chat message (no slash command, no agent) a decision
  model reads the message first. A request to create or edit an image from the attachments sends them
  to image generation without describing them (`NOT_NEEDED`); anything else describes them as before.

Nothing else in the turn distinguishes a handled attachment from a skipped one: a skipped attachment
still produces a normal answer, just one written as though nothing were attached.

When `described` is `false` on an image, `reason` is one of a closed set:

| Reason | Meaning |
|--------|---------|
| `VISION_TIMEOUT` | The vision model was reachable but did not answer in time, most often a cold model load |
| `VISION_UNAVAILABLE` | The vision host could not be reached, or returned an error |
| `IMAGE_TOO_LARGE` | The image exceeds `solesonic.llm.vision.max-image-bytes` |
| `IMAGE_UNREADABLE` | The vision model returned nothing usable, or the attachment could not be loaded |
| `EXCEEDED_IMAGE_LIMIT` | More images were attached to one message than the vision pass describes |
| `NOT_NEEDED` | Not a failure. Nothing needed to read the image: the send took a tool route (`/generate_image` or an MCP tool command), which uses the image itself, or it was a plain chat message asking to create or edit an image from it, which sends it to image generation as a reference. No vision call was made. Render it as a neutral chip, not an error. It is never persisted, so the image stays undescribed and a later turn can still read it |

`reason` is `null` when `described` is `true`. Unlike `progress`, these events are not persisted as
`SYSTEM` chat messages — the durable form of the same signal is `described` on the attachment
summary in chat history.

When `indexed` is `false` on a document, `extractionReason` is one of its own closed set:

| Reason | Meaning |
|--------|---------|
| `DOCUMENT_TOO_LARGE` | The document exceeds `solesonic.llm.attachment.document.max-size-bytes` |
| `DOCUMENT_UNREADABLE` | The file could not be parsed, or parsed to no text — an encrypted PDF, or a scan carrying images rather than text |
| `EMBEDDING_UNAVAILABLE` | The embedding model could not be reached, so the extracted text could not be indexed |
| `EXCEEDED_DOCUMENT_LIMIT` | More documents were attached to one message than the extraction pass indexes |

`chunkCount` says how many retrievable chunks the document became, and is `null` whenever `indexed`
is `false`. The durable form of this signal is `indexed` on the attachment summary in chat history.

### ChatRequest Body

```json
{
  "chatMessage": "Your message here",
  "commands": ["/ask"],
  "attachmentIds": ["3f9a...", "b721..."],
  "model": "openai/gpt-4o"
}
```

- `commands` (optional): slash commands to invoke for this turn. Recorded on the persisted user
  message as `commands`. A setting command such as [`/model`](#model-built-in-setting-command) is
  `400 Bad Request` here — it is applied through REST, never sent.
- `model` (optional, **create only**): the model a new chat starts on, for a pick made before the
  chat existed. Validated against the live list before the SSE response starts — `400
  UNKNOWN_MODEL` or `503 MODEL_LIST_UNAVAILABLE`, the same bodies as
  [Select a Model](#select-a-model), and no chat is created. On
  [Continue Streaming Chat](#continue-streaming-chat) it is `400`: an existing chat changes model
  only through `PUT /chats/{chatId}/model`. Omitted, the chat uses the default.
- `attachmentIds` (optional): ids returned by `POST /attachments`. Every id must be one the caller
  uploaded and has not already sent, otherwise the turn is rejected with `409 Conflict` and no
  message is persisted.

### Submit Elicitation Response

When an MCP tool issues an elicitation, the stream carries it as an AG-UI tool call
(`TOOL_CALL_START` → `TOOL_CALL_ARGS` → `TOOL_CALL_END`) whose `toolCallId` is the elicitation id.
The client answers with the AG-UI `ToolMessage` for that tool call. The turn stays open meanwhile.

- **Endpoint**: `POST /streaming/chats/{chatId}/{elicitationId}/elicitation-response`
- **Path Parameters**:
  - `chatId` (UUID): The active chat session. Must belong to the caller
  - `elicitationId` (UUID): The `toolCallId` from `TOOL_CALL_START`
- **Request Body** — an AG-UI `ToolMessage`. `content` is a JSON *string*, as AG-UI defines it,
  holding a flat object: the `action` plus the form values keyed by `requestedSchema` property name:
```json
{
  "id": "b8e2...",
  "role": "tool",
  "toolCallId": "9c41...",
  "content": "{\"action\":\"accept\",\"assigneeAccountId\":\"70121:629f...\"}"
}
```
- **Action values**: `accept`, `decline`, `cancel` (case-insensitive)
- **Forwarded to the MCP tool**: on `accept`, only the values whose keys the elicitation's
  `requestedSchema.properties` named; nothing on `decline`/`cancel`. See [elicitation.md](elicitation.md).
- **Responses**:
  - `200 OK` - Response accepted
  - `400 Bad Request` - `toolCallId` does not match `{elicitationId}`, or `content` names no known action
  - `404 Not Found` - The chat does not exist or is not the caller's

See [elicitation.md](elicitation.md) for full architecture and examples.

### cURL Example

```bash
curl -N -X POST "http://localhost:8080/streaming/chats/users/${USER_ID}" \
  -H "Content-Type: application/json" \
  -d '{
    "chatMessage": "Create a Jira issue for adding dark mode support",
    "model": "qwen2.5:7b"
  }'
```

### JavaScript Example

```typescript
const eventSource = new EventSource(`${baseUrl}/streaming/chats/users/${userId}`);

eventSource.addEventListener('TEXT_MESSAGE_CONTENT', (event) => {
  console.log('Text chunk:', JSON.parse(event.data).delta);
});

eventSource.addEventListener('TOOL_CALL_ARGS', async (event) => {
  const { toolCallId, delta } = JSON.parse(event.data);
  const elicitation = JSON.parse(delta);
  // Render elicitation.message / elicitation.requestedSchema, collect the answer, then:
  await fetch(`${baseUrl}/streaming/chats/${elicitation.chatId}/${toolCallId}/elicitation-response`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      id: crypto.randomUUID(),
      role: 'tool',
      toolCallId,
      content: JSON.stringify({ action: 'accept' })
    })
  });
});

eventSource.addEventListener('RUN_FINISHED', (event) => {
  console.log('Chat complete:', JSON.parse(event.data).result);
  eventSource.close();
});

eventSource.addEventListener('RUN_ERROR', (event) => {
  console.error('Chat failed:', JSON.parse(event.data).message);
  eventSource.close();
});
```

---

## Chat History API

These endpoints retrieve existing chat history. They do not create or send messages.

### Get All Chats for a User

`{userId}` must be the authenticated subject — otherwise `403`.

- **Endpoint**: `GET /chats/users/{userId}`
- **Path Parameters**:
  - `userId` (UUID): The user whose chats to retrieve
- **Query Parameters**:
  - `page` (int, default `0`): Zero-based page index
  - `size` (int, default `20`, max `100`): Page size
  - `ungrouped` (boolean, default `false`): Return only the conversations that are not filed under a
    [group](#conversation-groups)
  - `q` (string, optional): [Search](#searching-chat-history) the user's chats. Absent or blank is the
    plain listing, unchanged
- **Response**: A page of chat objects — hand-placed conversations first, in the order the user
  arranged them, then everything else newest first (`timestamp` descending, `id` as a tiebreaker).
  See [Move a Chat](#move-a-chat)
- **Errors**: `400` when `q`, once trimmed, is 1 character or longer than 200

`ungrouped` is opt-in, and omitting it returns every chat the user owns, grouped ones included — what
every existing client already receives. It exists for a client that renders group sections above this
list: without it, every grouped conversation appears twice, and filtering them out client-side leaves
`totalElements` and `totalPages` describing more rows than the client will render, so an infinite
scroll stalls whenever a whole page filters away to nothing. With `ungrouped=true` the counters cover
only the ungrouped chats, and the page shape, message hydration, and ordering rule are otherwise
identical.

Parameters are bounded rather than rejected: a negative `page` is treated as `0`, a `size` above the
`spring.data.web.pageable.max-page-size` limit is capped at it, and scrolling past the last page
returns an empty `content` array instead of an error. A `sort` parameter is accepted by the resolver
but ignored: the ordering is fixed by the repository query, so that pages cannot overlap or skip a chat.

```json
{
  "content": [
    {
      "id": "...",
      "userId": "...",
      "timestamp": "...",
      "name": "Trip planning",
      "chatGroupId": null,
      "sortOrder": null,
      "groupSortOrder": null,
      "chatMessages": []
    }
  ],
  "page": {
    "size": 20,
    "number": 0,
    "totalElements": 137,
    "totalPages": 7
  }
}
```

For infinite scroll, request `page = 0, 1, 2, …` and stop when `page.number + 1 >= page.totalPages`.
The ordering is deterministic, so pages never overlap or skip a chat.

#### Searching chat history

With `q`, the page holds only the chats whose `name`, or any `USER`/`ASSISTANT` message, contains
`q` ignoring case. `SYSTEM` and `TOOL` messages are never searched: they hold elicitation JSON, tool
output and progress data rather than conversation text.

- **Grouped and ungrouped together.** A search covers every conversation the user owns, so a match
  inside a collapsed group is still found; each result keeps its `chatGroupId`. `ungrouped=true`
  still narrows it.
- **Ordered by time, not by hand-placed position**: `timestamp` descending, `id` as a tiebreaker.
  Results are a timeline, so a client can group them by day as pages arrive.
- **Filtered in the query**, so `page.totalElements` and `totalPages` count exactly the rows
  returned, and no result is `totalElements: 0`.
- **Same shape.** Each chat is unchanged, `chatMessages` included, plus one `match` field:

```json
"match": {
  "chatMessageId": "…",
  "messageType": "ASSISTANT",
  "timestamp": "2026-10-24T09:14:40.2-06:00",
  "snippet": "…set up the unifi POE switch so that the …",
  "highlightStart": 13,
  "highlightLength": 5
}
```

- `match` is the newest `USER`/`ASSISTANT` message containing `q`, and `null` when only the chat's
  name matched. It is omitted entirely on a request without `q`.
- `snippet` is plain text on one line: at most 80 characters, not counting ellipses, starting at
  most 12 characters before the hit (moved forward to a word boundary when one is in range).
  Newlines, carriage returns and tabs become spaces one for one. It is prefixed with `…` when the
  message continues before it and suffixed with `…` when it continues after. Markdown is left as is;
  render it as text, never as HTML.
- `highlightStart` and `highlightLength` are **UTF-16 offsets into `snippet`**, counted after the
  `…` prefix — the same indices a JavaScript string uses. A query longer than the snippet highlights
  only what fits.
- In the rare case Postgres matched a character Java does not fold the same way, `match` is `null`
  rather than pointing at the wrong text. The chat is still in the results.

### Get a Specific Chat

- **Endpoint**: `GET /chats/{chatId}`
- **Path Parameters**:
  - `chatId` (UUID): The chat session to retrieve
- **Response**: Complete chat object with message history

Scoped to the caller exactly as [Rename a Chat](#rename-a-chat) is: a chat that does not exist, or
is not owned by the caller, is `404`.

### Rename a Chat

- **Endpoint**: `PUT /chats/{chatId}/name`
- **Path Parameters**:
  - `chatId` (UUID): The chat session to rename
- **Request Body**: `ChatRenameRequest` — `{ "name": "..." }`
- **Response**: The updated chat object

The caller's identity comes only from the bearer token (`UserRequestContext`, resolved from the JWT
subject), never from a request parameter, so there is no `userId` to supply or spoof. A chat that
does not exist, or is not owned by the caller, is `404`. A blank name or one over 255 characters is
`400`.

### Move a Chat

- **Endpoint**: `PUT /chats/{chatId}/order`
- **Path Parameters**:
  - `chatId` (UUID): The conversation to move
- **Request Body**: `ChatOrderRequest` — `{ "position": 0 }`
- **Response**: The updated chat object, carrying its new `sortOrder`

Moves a conversation within the caller's whole list, independently of any group it is filed under —
a move here never disturbs a group's ordering, and a move inside a group never disturbs this one.

`position` is a **zero-based index among the conversations that have already been placed by hand**,
which are the prefix of the list. Everything else follows in `timestamp` order. This is what keeps
manual ordering additive: a conversation nobody has moved sorts exactly as it did before, and a
newly created one still appears at the top of the timestamp-ordered part rather than at the bottom
of the list.

| Body | Effect |
|---|---|
| `{"position": 0}` | Move to the head of the list |
| `{"position": n}` | Move to index `n`; a position past the end of the placed conversations appends, since a drag into the timestamp-ordered part means "last" |
| `{"position": null}` | Unplace the conversation — it returns to `timestamp` ordering |

A move renumbers the placed conversations densely from zero. **Do not treat `sortOrder` as an index
into the rendered list**: deleting a placed conversation, or moving one out of a group, leaves a gap
that stays until the next move closes it, so the values can read `0, 1, 3`. Only their relative
order is meaningful. To place something *after* the chat currently showing `3`, send the target's
index in the list you are rendering, not `4`.

A negative position is `400`. A chat that does not exist, or is not owned by the caller, is `404`.

A `PUT` because it is idempotent: sending the same position twice leaves the list in the same
arrangement.

### Delete a Chat

- **Endpoint**: `DELETE /chats/{chatId}`
- **Path Parameters**:
  - `chatId` (UUID): The conversation to delete
- **Response**: `204 No Content`

Deletes the conversation and everything stored under it — every message, the attachments bound to
those messages, and the images generated inside it — as one transaction. Nothing is recoverable
afterwards, and there is no soft-delete or trash. Attachments the caller uploaded but never sent are
untouched; they belong to no conversation and are swept on their own schedule.

Deleting a conversation also **forgets everything learned from it**: every [memory](#user-memory)
evidenced only by its messages is deleted, and a memory it superseded is restored. A memory another
surviving conversation also supports is kept.

A chat that does not exist, or is not owned by the caller, is `404`, so a repeated delete is `404`
rather than `204`. Groups are unaffected: deleting the last conversation in a group leaves an empty
group, not a deleted one.

Deleting a conversation does not cancel a turn that is already streaming. Generation is deliberately
independent of any listener, so a turn in flight runs to completion and writes a message that lands
on a conversation that no longer exists — unreachable from every read path, but written. Wait for
`RUN_FINISHED` before deleting, or send [Cancel a Streaming Turn](#cancel-a-streaming-turn) first.

### Delete a Chat Message

- **Endpoint**: `DELETE /chats/{chatId}/messages/{messageId}`
- **Path Parameters**:
  - `chatId` (UUID): The conversation the message belongs to
  - `messageId` (UUID): The message to delete
- **Response**: `204 No Content`

Deletes one message and everything stored under it — its own attachments and the images generated
on its turn — as one transaction. Nothing is recoverable afterwards, and there is no soft-delete.
Deleting a `USER` or `ASSISTANT` message does not delete the other side of the turn; delete both ids
if the whole exchange should go. Whatever [memory](#user-memory) that message alone evidenced is
forgotten with it, the same way deleting a whole chat forgets it.

A chat that does not exist, or is not owned by the caller, is `404`. A `messageId` that does not
belong to `chatId` is also `404`, the same as one that does not exist at all.

A `SYSTEM` message (progress, a failure, a cancellation or an elicitation prompt) can't be deleted on
its own: it is `409`, and nothing is deleted.

Deleting the in-flight `USER` message of a turn that is still streaming is not guarded against, the
same as [Delete a Chat](#delete-a-chat): wait for `RUN_FINISHED` first, or send
[Cancel a Streaming Turn](#cancel-a-streaming-turn).

---

## Chat Model Selection

Which chat model a conversation uses — the endpoints behind [`/model`](#model-built-in-setting-command).
The model list is the OpenAI-compatible endpoint's `GET /models`, asked live on every call with the
caller's own [model access key](#model-access-keys), so it lists exactly the models that key may use;
it is never cached. A caller with no key is `403` `LLM_KEY_MISSING` on the list and on a selection.

A selection applies to every later turn of the chat that reaches the main chat model — plain
messages and MCP-prompt commands. Tool commands, A2A agents and the vision, ETL and RAG-task models
are unaffected.

Failures carry a real status and a coded body:

```json
{ "code": "UNKNOWN_MODEL", "message": "The model gpt-5 is not offered." }
```

| Code | Status | Meaning |
|---|---|---|
| `UNKNOWN_MODEL` | `400` | The name is blank or not offered by the endpoint. Nothing is stored |
| `MODEL_LIST_UNAVAILABLE` | `503` | The model list could not be fetched. Nothing is stored |

A chat that does not exist, or is not the caller's, is `404` on all three operations.

### List Models

- **Endpoint**: `GET /chats/models`
- **Query Parameters**:
  - `chatId` (UUID, optional): include this chat's state. Omit for a chat that does not exist yet
- **Response**: `200 OK`

```json
{
  "models": [
    { "id": "openai/gpt-4o", "ownedBy": "openai" },
    { "id": "qwen3:8b", "ownedBy": "library" }
  ],
  "defaultModel": "qwen3-8b",
  "selectedModel": "openai/gpt-4o",
  "activeAgent": null
}
```

- `models`: the endpoint's list, in its own order and spelling.
- `defaultModel`: what a chat with no selection uses.
- `selectedModel`: the chat's selection, or `null` when it follows the default, when no `chatId` was
  given, or when the selection cannot be read. Mark `selectedModel ?? defaultModel` as current.
- `activeAgent`: the A2A agent whose task waits for the user in the chat, or `null`. While one does, messages go to it, so a
  selection takes effect only once its task is done.

### Select a Model

- **Endpoint**: `PUT /chats/{chatId}/model`
- **Request Body**: `{"model": "OpenAI/GPT-4o"}`
- **Response**: `200 OK` — the list response without `models`:

```json
{ "defaultModel": "qwen3-8b", "selectedModel": "openai/gpt-4o", "activeAgent": null }
```

The name is matched exactly but case-insensitively against the live list, and the endpoint's own
spelling is stored. `/` and `:` are ordinary characters in a model id. Idempotent. Selecting the
default by name pins it; to follow the default as it changes, reset instead.

### Reset to the Default

- **Endpoint**: `DELETE /chats/{chatId}/model`
- **Response**: `204 No Content`, also when nothing was selected

---

## Conversation Groups

Optional, user-owned sections a conversation can be filed under. Grouping is entirely additive: a
chat belongs to at most one group, every chat starts ungrouped, and nothing about a conversation
changes when it is filed or unfiled. Each chat carries its membership as a read-only `chatGroupId`
wherever a chat is returned — `null` when it is ungrouped.

An ungrouped chat that uses the deploy tools is filed under its owner's `Deployments` group, which is
created the first time.

Like [Rename a Chat](#rename-a-chat), these endpoints take no `userId`: the caller's identity comes
only from the bearer token. A group or a chat that does not exist, or that belongs to another user,
is `404` in both cases — the endpoints do not confirm that an id exists to someone who cannot read
it.

Their own path rather than a segment of `/chats`, because `/chats/{chatId}` takes a UUID and a
literal segment underneath it would be matched as a chat id.

### Create a Group

- **Endpoint**: `POST /chatgroups`
- **Request Body**: `ChatGroupRequest` — `{ "name": "..." }`
- **Response**: `201 Created`, a `Location` header, and the created group

```json
{
  "id": "b8f1...",
  "userId": "0c31...",
  "name": "Work",
  "sortOrder": null,
  "timestamp": "2026-08-23T16:40:14Z"
}
```

The name is trimmed. A blank name or one over 255 characters is `400`. Names are not required to be
unique — two groups may share one, and are ordered against each other by id so a listing never
reshuffles.

A new group starts unplaced — `sortOrder` is `null` — so it is listed by name until a client places
it with [Update a Group](#update-a-group).

### Update a Group

- **Endpoint**: `PUT /chatgroups/{chatGroupId}`
- **Request Body**: `ChatGroup` — the group itself, not a request record:
  `{ "name": "...", "sortOrder": 0 }`
- **Response**: The updated group

A pure update of the two fields a group's owner controls: its `name` and its `sortOrder`, the rank it
holds among the caller's sections. The body is the same object the group is returned as, so `id`,
`userId` and `timestamp` may be sent and are ignored — all three are read-only on the wire, and
ownership comes from the bearer token while the id comes from the path.

**A full update, not a patch.** Both writable fields are taken as sent, so a body that omits
`sortOrder` unplaces the group and returns it to name ordering. Send the group as you want it to end
up, not the part of it you changed.

`sortOrder` is a **rank, not an index** — it is stored exactly as sent, and unlike a chat's position
no other row is renumbered. Gaps and duplicates are both legal; a listing breaks a tie by name and
then by id, so two groups sharing a rank never swap places between requests. A client rearranging
several sections states each one with its own `PUT`. `null` unplaces the group. A negative rank is
`400`.

The same name validation `create` applies: the name is trimmed, and a blank one or one over 255
characters is `400`. Names stay non-unique — giving a group a name another group already carries is a
success.

Ownership is resolved before the body is validated, so a bad name or a negative rank sent for a group
the caller does not own is `404` rather than `400`: the endpoint does not tell a caller the difference
between "your body was wrong" and "that group is not yours". Nothing else about the group changes —
its membership, the sort orders of the chats filed under it, and its `timestamp` are all untouched.

### List Groups

- **Endpoint**: `GET /chatgroups`
- **Response**: Every group the caller owns — hand-placed sections first by `sortOrder`, then the
  rest by name, with the id as a final tiebreaker

A group nobody has placed sorts by name exactly as it did before ordering existed, which is what
keeps a newly created one among those rather than at the top of the arrangement.

### Get a Group

- **Endpoint**: `GET /chatgroups/{chatGroupId}`
- **Response**: The group

### Get the Conversations in a Group

- **Endpoint**: `GET /chatgroups/{chatGroupId}/chats`
- **Query Parameters**:
  - `page` (int, default `0`): Zero-based page index
  - `size` (int, default `20`, max `100`): Page size
- **Response**: A page of chat objects, in the same shape and ordered on the same rule as
  [`GET /chats/users/{userId}`](#get-all-chats-for-a-user) — hand-placed conversations first, then
  the rest newest first, with messages hydrated. The position read here is `groupSortOrder`, the
  group's own ordering, not the `sortOrder` the whole list uses. A `sort` parameter is accepted by
  the resolver but ignored, for the same reason it is there.

### Add a Conversation to a Group

- **Endpoint**: `PUT /chatgroups/{chatGroupId}/chats/{chatId}`
- **Response**: `204 No Content`

A `PUT` because it is idempotent: filing a conversation that is already in this group is a success,
and leaves the position it holds there alone. Filing one that is in another group moves it, since a
chat carries at most one group, and clears its `groupSortOrder` — a position in the group it just
left describes nothing.

### Move a Conversation within a Group

- **Endpoint**: `PUT /chatgroups/{chatGroupId}/chats/{chatId}/order`
- **Request Body**: `ChatOrderRequest` — `{ "position": 0 }`
- **Response**: The updated chat object, carrying its new `groupSortOrder`

The same rules as [Move a Chat](#move-a-chat) — zero-based index among the placed conversations,
`null` to unplace, `400` on a negative position, and the same warning against reading
`groupSortOrder` as an index — applied to this group's own ordering. The conversation's place in the
caller's whole list is untouched.

A chat that is not in this group is `404`: a position in a group the conversation is not filed under
describes nothing, and accepting one would leave the client's picture of the sidebar wrong.

### List the Recipe Cards in the Catalog

- **Endpoint**: `GET /catalog/recipes`
- **Response**: The `messageId` of each `recipe` card in the caller's recipe group, `["..."]`; empty when they
  have no such group

### Add a Recipe Card to the Catalog

- **Endpoint**: `POST /catalog/recipes`
- **Request Body**: `RecipeCatalogRequest` — `{ "chatId": "...", "cardId": "..." }`, where `cardId` is the
  card's `messageId`
- **Response**: `204 No Content`

Copies a `recipe` [activity card](#activity-cards) into a new conversation, named after the recipe, in the
caller's recipe group: their group named "Recipes" or "Recipe", in any case, or a new "Recipes" group when
they have neither. Adding a card that is already in the group changes nothing. A chat that is not the
caller's, or a card that is not a recipe in it, is `404`.

### Remove a Conversation from a Group

- **Endpoint**: `DELETE /chatgroups/{chatGroupId}/chats/{chatId}`
- **Response**: `204 No Content`

Ungroups the conversation; the chat and its messages are untouched, and its `groupSortOrder` is
cleared along with the membership. A chat that is not in this group is `404` rather than a silent
success — the client's picture of where the conversation lives is wrong, and reporting the removal
as done would leave it wrong.

To delete the conversation itself rather than unfile it, use
[`DELETE /chats/{chatId}`](#delete-a-chat). To delete the group rather than one of its members, use
[`DELETE /chatgroups/{chatGroupId}`](#delete-a-group) — the two live on adjacent paths and are the
pair most easily confused.

### Delete a Group

- **Endpoint**: `DELETE /chatgroups/{chatGroupId}`
- **Path Parameters**:
  - `chatGroupId` (UUID): The group to delete
- **Response**: `204 No Content`

**Deletes the section, never the conversations filed under it.** Every chat in the group survives and
becomes ungrouped: `chatGroupId` and `groupSortOrder` are both cleared, since a position inside a
group that no longer exists describes nothing. Each chat's `sortOrder` — its place in the caller's
*whole* list — is left alone; the two orderings are independent, and a deleted group says nothing
about the sidebar.

All of it is one transaction, so the group is gone and its chats are ungrouped, or nothing happened.

A group that does not exist, or is not owned by the caller, is `404`, so a repeated delete is `404`
rather than `204` — the same rule [`DELETE /chats/{chatId}`](#delete-a-chat) follows. Other groups are
unaffected.

Not to be confused with [`DELETE /chatgroups/{chatGroupId}/chats/{chatId}`](#remove-a-conversation-from-a-group),
which unfiles a single conversation and leaves the group standing.

---

## Model Access Keys

Each user's own model-server key (a LiteLLM virtual key, created in LiteLLM's own admin UI). Every
model call made for the user carries it instead of the shared service key, so spend, budgets and
model access are the user's. A user without one gets no model call at all — see
[Streaming Chat API](#streaming-chat-api) and `LLM_KEY_MISSING`. Rules: [Security](security.md#per-user-model-keys).

Every endpoint requires the `llm-key-admin` role. The key is write-only: no response carries it, and
only its last four characters are kept in the clear, as `keyHint`.

### UserLlmKeySummary

```json
{
  "userId": "4f6c…",
  "username": "sam",
  "keyHint": "9f2a",
  "created": "2026-10-26T15:04:05Z",
  "updated": "2026-10-26T15:04:05Z",
  "updatedBy": "a1b2…"
}
```

`username` is `null` for a user who has not signed in since profiles were recorded. `created` is when
the user first got a key; `updated` and `updatedBy` say when, and by whom, it was last set.

Failures carry a real status and a coded body, like the model selection endpoints:

| Code | Status | Meaning |
|---|---|---|
| `INVALID_LLM_KEY` | `400` | Malformed (under 12 or over 512 characters, or with whitespace or non-ASCII), the shared service key, or refused by the model server. Nothing is stored |
| `LLM_KEY_VALIDATION_UNAVAILABLE` | `503` | The model server could not be reached to check the key. Nothing is stored |
| `LLM_KEY_MISSING` | `403` | Returned by the chat endpoints, not these: the caller has no key |

### List Keys

- **Endpoint**: `GET /llm-keys`
- **Query Parameters**: `page`, `size` (default 50)
- **Response**: `200 OK`, a page of `UserLlmKeySummary`, most recently changed first

### Get a User's Key

- **Endpoint**: `GET /llm-keys/{userId}`
- **Response**: `200 OK` with a `UserLlmKeySummary`, or `404` when the user has no key

### Register or Replace a User's Key

- **Endpoint**: `PUT /llm-keys/{userId}`
- **Request Body**: `{"apiKey": "sk-…"}`
- **Response**: `200 OK` with the `UserLlmKeySummary`

The key is trimmed and then checked by asking the model server for its model list with it; only a
key the server accepts is stored. Idempotent: putting the same key again only moves `updated`.

### Remove a User's Key

- **Endpoint**: `DELETE /llm-keys/{userId}`
- **Response**: `204 No Content`, or `404` when the user had no key

The user loses model access on their next call. Their memories, documents and chats are untouched.

---

## Model Catalog Management

These endpoints manage the application's catalog of model configurations stored in the database —
the set a user's model preference draws its options from. It is a plain CRUD catalog: nothing here
queries a model server. An OpenAI-compatible server serves whichever single model it was launched
with, so "which models are installed" is a deployment fact rather than a live query.

Every endpoint requires the `model-admin` role.

### List All Models

- **Endpoint**: `GET /models`
- **Response**: Array of `LlmModel` objects

### Get a Specific Model

- **Endpoint**: `GET /models/{id}`
- **Path Parameters**:
  - `id` (UUID): The model record ID
- **Response**: `LlmModel` object

### Create a Model Record

- **Endpoint**: `POST /models`
- **Request Body**: `LlmModel`
- **Response**: The created `LlmModel`

### Update a Model Record

- **Endpoint**: `PUT /models/{id}`
- **Path Parameters**:
  - `id` (UUID): The model record to update
- **Request Body**: `LlmModel`
- **Response**: The updated `LlmModel`

### Delete a Model Record

- **Endpoint**: `DELETE /models/{id}`
- **Path Parameters**:
  - `id` (UUID): The model record to delete
- **Response**: `204 No Content`

---

## Document and Ingested Data

Ingested documents live in three independently CRUD-complete collections, one per scope. Which
collection a document is in **is** its scope — there is no `scope` parameter on any request, and no
way to create a document at the wrong scope.

| Collection | Retrievable by | Who may read | Who may write |
|---|---|---|---|
| `/documents/global` | everyone | any authenticated user | `rag-admin` role |
| `/users/{userId}/documents` | the user | the user named in the path | the user named in the path |
| `/chats/documents` | one conversation | the uploader | the uploader |

A chat document has two origins and one collection. It arrives either by being
[attached to a message](#chat-attachments), which indexes it inline on that turn, or by being
uploaded to `/chats/documents?chatId=…`, which queues it like any other document. Both are listed,
renamed, refreshed and deleted through the same endpoints; `documentSource` tells them apart —
`CHAT` for a document that came in on a message, `USER` for one uploaded to the conversation.

### Entitlements, and the `scope` field

A document records **who may retrieve it** and **who may manage it** as separate grants, rather than
as a single scope. That is what makes the chat collection the *uploader's* rather than the
conversation's: a chat document is retrievable by the conversation and managed by whoever uploaded
it, so "every document I have ever uploaded to any chat" becomes one query.

| Principal | Retrievable by | Written by |
|-------|----------------|------------|
| `global` | every user, in every conversation | `POST /documents/global`, `POST /documents/global/uri`, Confluence ingestion |
| `user:<userId>` | one user, in all of their conversations | `POST /users/{userId}/documents`, `POST /users/{userId}/documents/uri`, promotion |
| `chat:<chatId>` | one conversation | attaching a document to a chat message, `POST /chats/documents?chatId=…` |

A chat turn searches these in order of precedence — **conversation, then user, then global** — over a
shared result budget. The most specific takes what it can, the next takes what is left, so a document
attached to the conversation is both preferentially included and ranked ahead of the shared knowledge
base rather than competing with it on similarity alone.

> **`scope` is deprecated.** It is still returned, derived from the retrieve grants, so no client
> breaks — but a document can now be granted to more than one principal, and one value cannot
> describe that. Where several apply the narrowest is reported (`CHAT` > `USER` > `GLOBAL`). **Read
> `entitlements` instead**, which is the full list.

### IngestedDocumentSummary

Every endpoint below that returns a document returns this shape. The stored file content is never
part of it.

```json
{
  "id": "uuid",
  "fileName": "handbook.pdf",
  "contentType": "application/pdf",
  "fileSizeBytes": 20481,
  "documentSource": "USER",
  "scope": "GLOBAL",
  "chatId": null,
  "entitlements": ["global"],
  "chatName": null,
  "documentStatus": "COMPLETED",
  "created": "2026-09-02T12:00:00Z",
  "updated": "2026-09-02T12:04:00Z"
}
```

`documentSource` is one of `USER`, `CONFLUENCE`, `URI`, `CHAT`. `documentStatus` is one of `QUEUED`,
`IN_PROGRESS`, `PREPARING`, `TOKEN_SPLITTING`, `KEYWORD_ENRICHING`, `METADATA_ENRICHING`,
`COMPLETED`, `FAILED`, `REPLACED`. `fileSizeBytes` is `0` for a URI document that has not been
fetched yet — its size is not known until the fetch happens — and for a document that came in as a
chat attachment, whose bytes live on the attachment row rather than here.

- **`entitlements`** lists every principal that may retrieve the document: `global`,
  `user:<userId>`, `chat:<chatId>`. This is the field to read.
- **`scope`** is derived from that list and **deprecated**; see above.
- **`chatId`** is where the document *came from*, not where it may be retrieved. A document promoted
  out of a conversation clears it, which is what lets the promoted copy outlive the conversation
  being deleted.
- **`chatName`** is the conversation's display name, so a cross-chat listing can label its rows
  rather than showing a bare id. Null for a document that came from no conversation.

### Shared documents — `/documents/global`

Reads are open to any authenticated user: these documents are already retrievable by everyone
through RAG, so the listing shows only what the assistant already answers from. **Every write
requires the `rag-admin` role** and answers `403` without it.

| Method | Path | Authorization | Response |
|---|---|---|---|
| `POST` | `/documents/global` | `rag-admin` | `201` + `Location`, `IngestedDocumentSummary` |
| `POST` | `/documents/global/uri` | `rag-admin` | `202` + `Location`, `IngestedDocumentSummary` |
| `GET` | `/documents/global` | any authenticated user | `200`, paginated |
| `GET` | `/documents/global/{id}` | any authenticated user | `200`, `IngestedDocumentSummary` |
| `PATCH` | `/documents/global/{id}` | `rag-admin` | `200`, `IngestedDocumentSummary` |
| `DELETE` | `/documents/global/{id}` | `rag-admin` | `204` |
| `POST` | `/documents/global/{id}/refresh` | `rag-admin` | `202`, `IngestedDocumentSummary` |

- **Upload** takes `multipart/form-data` with a `file` field. De-duplication by file name applies
  within this collection only — a `GLOBAL` upload whose name already exists returns the existing
  document rather than creating a second one.
- **URI ingestion** takes `{"uri": "https://..."}`. Only `http` and `https` are accepted. Re-ingesting
  a URI already in *this* collection supersedes the earlier document (`REPLACED`) and clears its
  chunks; a copy of the same URI in another collection is untouched.
- **`PATCH` renames, and only renames.** The body is `{"fileName": "new-name.pdf"}`; a blank or
  missing name is `400`. There is no content-replacement operation — re-running extraction over the
  stored content is what `refresh` is for, and different bytes are a different document.
- **`DELETE`** removes the document and its vector-store chunks together.
- **`refresh`** clears the chunks and re-queues the document for embedding.

### A user's own documents — `/users/{userId}/documents`

Identical operations, self-service. **Every method** checks the `{userId}` path segment against the
JWT subject and answers `403` when they differ — the same check `/users/{userId}/preferences` applies.

| Method | Path | Response |
|---|---|---|
| `POST` | `/users/{userId}/documents` | `201` + `Location`, `IngestedDocumentSummary` |
| `POST` | `/users/{userId}/documents/uri` | `202` + `Location`, `IngestedDocumentSummary` |
| `GET` | `/users/{userId}/documents` | `200`, paginated |
| `GET` | `/users/{userId}/documents/{documentId}` | `200`, `IngestedDocumentSummary` |
| `PATCH` | `/users/{userId}/documents/{documentId}` | `200`, `IngestedDocumentSummary` |
| `DELETE` | `/users/{userId}/documents/{documentId}` | `204` |
| `POST` | `/users/{userId}/documents/{documentId}/refresh` | `202`, `IngestedDocumentSummary` |

No de-duplication by file name applies here. Two users uploading `notes.pdf` have two separate
documents, and so do two users ingesting the same URI.

**`403` and `404` answer different questions.** A `403` means the path named someone other than the
caller — a value the caller supplied themselves, so there is nothing to conceal. A `404` means no
such document *in this collection*, which is the same answer whether it never existed or belongs to
someone else.

### Your chat documents — `/chats/documents`

Every document the caller has uploaded to any conversation. **The collection is the caller's, not the
conversation's** — a chat document is retrievable by the chat but managed by whoever uploaded it, so
the conversation is a filter on this collection rather than a segment of its path.

| Method | Path | Response |
|---|---|---|
| `POST` | `/chats/documents?chatId=…` | `201` + `Location`, `IngestedDocumentSummary` |
| `GET` | `/chats/documents` | `200`, paginated |
| `GET` | `/chats/documents/{documentId}` | `200`, `IngestedDocumentSummary` |
| `PATCH` | `/chats/documents/{documentId}` | `200`, `IngestedDocumentSummary` |
| `DELETE` | `/chats/documents/{documentId}` | `204` |
| `POST` | `/chats/documents/{documentId}/refresh` | `202`, `IngestedDocumentSummary` |
| `POST` | `/chats/documents/{documentId}/promote/user` | `200`, `IngestedDocumentSummary` |
| `POST` | `/chats/documents/{documentId}/promote/global` | `200`, `IngestedDocumentSummary` — `rag-admin` |

The caller is taken from the JWT subject, never from a path segment, so there is no `{userId}` here
that could disagree with the token.

- **`GET` spans every conversation by default.** `?chatId=` narrows to one; `?status=` filters on the
  latest status. `?status=FAILED` is the reason that filter exists — a document that did not index is
  otherwise invisible in every surface, and the user is never told their attachment failed.
- **The ownership failure is `404`, not `403`.** Authorization is the manage grant applied inside the
  query, so a document belonging to someone else is simply absent — the same answer
  `GET /chats/{chatId}` gives. Asking about someone else's conversation returns an empty page rather
  than a refusal.
- **`POST` is the one place a chat id is supplied**, and the one operation that checks the
  conversation belongs to the caller. It takes `multipart/form-data` with a `file` field and is
  **queued**, not indexed inline: it comes back `QUEUED` and becomes retrievable at `COMPLETED`. That
  is the one behavioural difference from attaching the same file to a message, where indexing happens
  on the turn because the user is waiting on the answer.
- **There is no `/uri` sibling.** A conversation's documents are the ones being discussed in it; a
  URI worth keeping past the conversation belongs in the user's own collection.
- **`DELETE` stops the retrieval and leaves the conversation alone.** A document that arrived on a
  message keeps its `chat_attachment` row, because that row is what the message displays — removing
  both is `DELETE /attachments/{attachmentId}`.
- **`refresh` works for either origin.** A document that came in as an attachment has no bytes of its
  own; the re-ingest re-reads them from the attachment, the same way a URI document is re-fetched.
- No de-duplication by file name applies here.

#### Promotion

Moves a document out of the conversation and into a wider audience. It is not a re-ingest: the
audience is a filter key, never part of the vectors, so the chunks are re-pointed in place rather
than re-embedded — there is no window in which the document is unretrievable.

- **`promote/user`** makes it retrievable in every one of the caller's conversations. Management does
  not change; the caller already manages it, which is how they were allowed to ask.
- **`promote/global`** puts it in the shared corpus and hands management to the `rag-admin` role, so
  the promoting admin keeps no personal grant. Two endpoints rather than one taking a target, because
  `@PreAuthorize` cannot express "admin only when the body says global".
- **The promoted document survives its origin conversation being deleted.** Promotion copies the
  bytes off the attachment and clears the chat provenance from the row and its chunks, so the
  teardown that follows a deleted chat no longer reaches it.
- **`409`** if the document is still ingesting — a promotion would race the chunk stamping it is
  rewriting — or, for `promote/global`, if a shared document of that name already exists. An upload
  de-duplicates by returning the existing row; a promotion cannot, because it already has a different
  one, and merging them would discard a document.

### Pagination

All three listing endpoints take `page` and `size` (default `20`) and return a `PagedModel`:

```json
{
  "content": [ { "id": "uuid", "fileName": "handbook.pdf" } ],
  "page": { "size": 20, "number": 0, "totalElements": 42, "totalPages": 3 }
}
```

A client-supplied `sort` is ignored. Ordering is newest-first and belongs to the query, because a
sort appended to it is either an unknown property or a perturbation that paging cannot rely on.

### Vector Search

- **Endpoint**: `POST /documents/data/search`
- **Request Body**: `VectorSearch` containing the query text
- **Response**: Array of matching document text excerpts ranked by similarity

The query is embedded on the caller's own model access key; a caller with none is `403`
`LLM_KEY_MISSING`.

### Process the Ingestion Queue

- **Endpoint**: `POST /documents/processQueue`
- **Authorization**: Requires `rag-admin` role
- **Description**: Drains whatever is queued now rather than waiting for the scheduled task. Carries
  no id and belongs to no collection — the work it starts is chunking and embedding against the ETL
  model, which is why it is gated.
- **Response**: `202 Accepted`

---

## User Preferences

`{userId}` must be the authenticated subject on all three endpoints below — otherwise `403`.

User preferences control per-user settings such as which catalog model to use for chat and the
similarity thresholds for RAG retrieval — one per retrieval tier (`chatSimilarityThreshold`,
`userSimilarityThreshold`, `globalSimilarityThreshold`), each optional: a null value falls back to
that tier's system default.

Stored OAuth tokens are **never serialized** on any of these endpoints. Connection state travels as
two booleans instead — `atlassianAuthentication` and `googleAuthentication` — which is what a client
should read to decide whether to show "connected" or a "connect" link:

```json
{
  "userId": "user-uuid-here",
  "model": "qwen3.5:9b",
  "chatSimilarityThreshold": 0.5,
  "userSimilarityThreshold": 0.75,
  "globalSimilarityThreshold": 0.75,
  "addressId": "address-uuid-here",
  "timeZone": "America/Chicago",
  "autoSpeak": false,
  "speechSpeed": 0.9,
  "atlassianAuthentication": true,
  "googleAuthentication": false,
  "created": "2026-08-11T16:55:00Z",
  "updated": "2026-08-11T16:55:00Z"
}
```

`addressId` is a plain foreign key to an [`Address`](#addresses) row — never a nested object. It is
set only by [`PUT /users/{userId}/preferences/{addressId}`](#link-address); the address's own fields
are read and written through `/addresses`, not through this resource.

`timeZone` is a plain IANA zone id string (e.g. `"America/Chicago"`), not a fixed UTC offset — this
is what lets it account for daylight saving time. It is optional; without one,
US Eastern (`America/New_York`) is used.

`PATCH` refuses anything that isn't a zone name, including a bare offset such as `+05:00`, with `400`.
`POST` and `PUT` don't check it; an unknown value counts as not saved when it is read, and a warning is
logged. Replies, agents and tools show dates and times in the zone. A shared chat uses its owner's zone.

`autoSpeak` says whether the client reads every new reply aloud, and `speechSpeed` is the playback rate,
from `0.5` to `1.5`; anything else is refused with `400`. A `POST` or `PUT` body without them keeps the
stored values.

Because tokens cannot round-trip, a `POST` or `PUT` body that omits them does **not** clear them —
the stored tokens are preserved. Disconnecting is an explicit action
([`POST /google/auth/revoke`](#revoke-access)), never a side effect of saving preferences.

### Get Preferences

- **Endpoint**: `GET /users/{userId}/preferences`
- **Path Parameters**:
  - `userId` (UUID): The user whose preferences to retrieve
- **Response**: `UserPreferences` object

### Create Preferences

- **Endpoint**: `POST /users/{userId}/preferences`
- **Path Parameters**:
  - `userId` (UUID)
- **Request Body**: `UserPreferences`
- **Response**: `201 Created` with the created `UserPreferences`

### Update Preferences

- **Endpoint**: `PUT /users/{userId}/preferences`
- **Path Parameters**:
  - `userId` (UUID)
- **Request Body**: `UserPreferences`
- **Response**: Updated `UserPreferences`

### Change Some Preferences

- **Endpoint**: `PATCH /users/{userId}/preferences`
- **Path Parameters**:
  - `userId` (UUID)
- **Request Body**: any of `timeZone`, `interestSuggestionsInChat`, `autoSpeak` and `speechSpeed`. Only the
  fields sent are changed
- **Response**: Updated `UserPreferences`
- **Errors**: `400` for a body with none of these fields, or with a value that isn't valid

### Link Address

- **Endpoint**: `PUT /users/{userId}/preferences/{addressId}`
- **Path Parameters**:
  - `userId` (UUID)
  - `addressId` (UUID): Must already exist — created via `POST /addresses`
- **Response**: Updated `UserPreferences`, with `addressId` set
- **Errors**: `404` if `addressId` does not name an existing address

---

## User Passkeys

### List Passkeys

- **Endpoint**: `GET /users/{userId}/passkeys`
- **Path Parameters**:
  - `userId` (UUID): Must be the authenticated subject
- **Response**: `200` with an array of `{id, label, createdAt}`, empty when the user has none. Key
  material is never returned.
- **Errors**: `403` for another user's id. If Keycloak cannot be read the request fails; an outage is
  never reported as an empty list.

Passkeys are added and removed on Keycloak's own pages, through the application-initiated actions
`webauthn-register-passwordless` and `delete_credential:<id>`. This API does neither.

---

## User Memory

Durable facts, preferences and standing instructions learned about a user from their own
conversations, and used to answer them better in later ones. A memory belongs to exactly one user:
no prompt or background job ever reads, writes or shows another user's, and through the API only that
user and members of the **`izzy-bot-admin`** Keycloak group can reach it.

`{userId}` must be the authenticated subject on every `/users/{userId}/memories` endpoint, unless the
caller is in `izzy-bot-admin` — otherwise `403`. An administrator uses these same endpoints, under
the same rules, to manage any user's memories, and every such call is logged with the
administrator's id. A `memoryId` that does not belong to `{userId}` is `404` whoever asks, the same
as one that does not exist.

Group membership is read from the access token's `groups` claim and checked as the
`GROUP_izzy-bot-admin` authority, so a role that merely shares the name does not pass.

Memories come from three places:

| `origin` | Created by |
|---|---|
| `INFERRED` | Background reflection over quiet conversations. Evidenced by the `USER` messages it was learned from |
| `REMEMBERED` | The `/remember` slash command. Evidenced by the message that issued it |
| `AUTHORED` | Written or edited through this API. Has no evidence, and reflection never changes it |

`kind` is `FACT`, `PREFERENCE` or `INSTRUCTION`; `status` is `ACTIVE` or `PENDING` (an inferred
preference or instruction stays pending until it has been seen in two conversations, and is removed
if that does not happen within `MEMORY_RETENTION_PENDING_DAYS`), or `SUPERSEDED` once a newer
memory replaced it. Only `ACTIVE` memories are put in front of the model, and only on plain chat
turns — never on slash-command tool turns, MCP prompt commands or turns delegated to an A2A agent.
Standing instructions are carried on every such turn; facts and preferences only when relevant to the
message and the conversation so far (see `MEMORY_RETRIEVAL_MODE` in
[configuration](configuration.md)).

Deleting a conversation or a message forgets what was learned from it — see
[Delete a Chat](#delete-a-chat).

| Method | Path | Who | Response |
|---|---|---|---|
| `GET` | `/users/{userId}/memories` | owner, `izzy-bot-admin` | paged `UserMemorySummary` |
| `POST` | `/users/{userId}/memories` | owner, `izzy-bot-admin` | `201` + `Location`, `UserMemorySummary` |
| `GET` | `/users/{userId}/memories/{memoryId}` | owner, `izzy-bot-admin` | `UserMemorySummary` |
| `PATCH` | `/users/{userId}/memories/{memoryId}` | owner, `izzy-bot-admin` | `UserMemorySummary` |
| `DELETE` | `/users/{userId}/memories/{memoryId}` | owner, `izzy-bot-admin` | `204` |
| `DELETE` | `/users/{userId}/memories` | owner, `izzy-bot-admin` | `204` |
| `GET` | `/memories` | `izzy-bot-admin` | paged `MemorySummary` — every user's |
| `GET` | `/memories/status` | `izzy-bot-admin` | `MemoryProcessingStatus` |
| `GET` | `/memories/reflections` | `izzy-bot-admin` | paged `ReflectionSummary` — every user's |
| `GET` | `/memory-categories` | `izzy-bot-admin` | list of `MemoryCategorySummary` |
| `POST` | `/memory-categories` | `izzy-bot-admin` | `201`, `MemoryCategorySummary` |
| `POST` | `/memory-categories/rename` | `izzy-bot-admin` | `204` |
| `POST` | `/memory-categories/merge` | `izzy-bot-admin` | `204` |

### UserMemorySummary

```json
{
  "id": "memory-uuid",
  "kind": "PREFERENCE",
  "origin": "INFERRED",
  "status": "ACTIVE",
  "content": "Prefers metric units",
  "confidence": 0.85,
  "created": "2026-10-01T09:00:00Z",
  "updated": "2026-10-01T09:00:00Z",
  "lastConfirmed": "2026-10-12T17:30:00Z",
  "chatIds": ["chat-uuid"],
  "categories": ["measurement.units"]
}
```

`chatIds` names the conversations a memory was learned from, so the panel can link back to them.
`categories` is what the memory is about, chosen by the memory model in the background, so it is empty
for a new memory until the categorising job has run. A category is stored without the memory's kind;
see [Memory Categories](#memory-categories).

### List a User's Memories

- **Endpoint**: `GET /users/{userId}/memories`
- **Query**: `page`, `size` (default `50`); a client-supplied `sort` is ignored
- **Response**: `PagedModel` of `UserMemorySummary` — active and pending memories, oldest first

```json
{
  "content": [ { "id": "memory-uuid", "content": "Prefers metric units" } ],
  "page": { "size": 50, "number": 0, "totalElements": 12, "totalPages": 1 }
}
```

### Get a Memory

- **Endpoint**: `GET /users/{userId}/memories/{memoryId}`
- **Response**: `UserMemorySummary`, or `404` for a superseded memory or one that is not `{userId}`'s

### Create a Memory

- **Endpoint**: `POST /users/{userId}/memories`
- **Request Body**: `{ "kind": "INSTRUCTION", "content": "Answer in British English" }`
- **Response**: `201 Created` with the `AUTHORED`, `ACTIVE` memory and its `Location`
- **Errors**: `400` when `kind` is missing or `content` is blank or longer than
  `solesonic.llm.memory.max-memory-characters`

### Edit a Memory

- **Endpoint**: `PATCH /users/{userId}/memories/{memoryId}`
- **Request Body**: `{ "content": "..." }`, `{ "kind": "FACT" }`, or both
- **Response**: the edited `UserMemorySummary`

An edited memory becomes `AUTHORED`, `ACTIVE`, confidence `1.0`, and loses its evidence: its text is
owned directly now, so deleting the conversation it was learned from no longer removes it, and
reflection never changes it. A superseded memory cannot be edited (`404`).

### Delete a Memory

- **Endpoint**: `DELETE /users/{userId}/memories/{memoryId}`
- **Response**: `204 No Content`

Removes that memory only. It is not re-learned from conversations already read, but can be learned
again if the user says it again.

### Delete All of a User's Memories

- **Endpoint**: `DELETE /users/{userId}/memories`
- **Response**: `204 No Content`

### List Every User's Memories

- **Endpoint**: `GET /memories` — `izzy-bot-admin` only
- **Query**: `userId` (optional), `username` (optional), `status` and `kind` (optional, repeatable:
  `?status=ACTIVE&status=PENDING`), `category` (optional, repeatable), `page` (from `0`), `size`
  (default `50`), and `sort` (repeatable, `property[,asc|desc]`)
- **Response**: paged `MemorySummary`, newest change first unless `sort` says otherwise
- **Errors**: `400` for a `sort` property outside `created`, `updated`, `lastConfirmed`,
  `confidence`, `kind`, `status`, `origin`, `userId`, or for an invalid `category`

`category` takes in everything under it: `category=tv` lists memories in `tv` and `tv.favorites`, but
not in `tvs`. A memory in several matching categories is listed once.

Left out, `status` and `kind` mean all values, so `SUPERSEDED` memories are listed too. Memories are
read-only here: one is changed through its owner's `/users/{userId}/memories/{memoryId}`.
`MemorySummary` is `UserMemorySummary` plus `userId`, `username`, `memoryKey` and `supersedes`.
Paged responses have the same `content` / `page` shape as the document listings.

`username` is the owner's identity-provider username (`preferred_username`), recorded from their
token on each request. It is absent for a user who has not signed in since it began being recorded.

The `username` query parameter narrows a listing to the user holding that username. It is matched
exactly but case-insensitively, after trimming. A username nobody holds — or one held by someone other
than the `userId` also given — is an empty page, never every user's rows. The same parameter works on
`GET /memories/reflections` and `GET /images/admin`. Sorting stays on `userId`.

```
GET /memories?status=ACTIVE&sort=userId,asc&sort=confidence,desc&page=0&size=25
```

### Memory Processing Status

- **Endpoint**: `GET /memories/status` — `izzy-bot-admin` only
- **Response**: `MemoryProcessingStatus`

```json
{
  "asOf": "2026-10-18T14:40:00Z",
  "reflection": {
    "enabled": true,
    "model": "qwen3.5-9b",
    "cron": "0 */5 * * * *",
    "batchSize": 5,
    "maxAttempts": 3,
    "idleMinutes": 30,
    "chatsByStatus": { "PENDING": 751, "IN_PROGRESS": 3, "COMPLETED": 553, "FAILED": 6 },
    "awaitingReflection": 760,
    "unseededChats": 0,
    "completedLastHour": 60,
    "lastCompleted": "2026-10-18T14:35:08Z"
  },
  "embedding": { "model": "qwen3-embedding", "cron": "0 * * * * *", "batchSize": 50, "embedded": 44, "stale": 0 },
  "injection": { "enabled": true, "retrievalMode": "RELEVANT" },
  "memoriesByStatus": { "PENDING": 1, "ACTIVE": 43, "SUPERSEDED": 1 },
  "users": [
    {
      "userId": "user-uuid",
      "username": "sam",
      "activeMemories": 25,
      "pendingMemories": 0,
      "supersededMemories": 0,
      "pendingChats": 639,
      "inProgressChats": 3,
      "completedChats": 293,
      "failedChats": 5,
      "lastReflected": "2026-10-18T14:35:08Z"
    }
  ]
}
```

- `awaitingReflection` — conversations with messages reflection has not read yet, whatever their
  status: a `COMPLETED` conversation that carried on is waiting again. This is the real backlog.
- `unseededChats` — conversations with messages but no reflection row yet; the next run adds them.
- `completedLastHour` — throughput. Reflection can finish at most `batchSize` conversations per
  `cron` firing, so at the defaults the ceiling is 60 an hour.
- `embedding.stale` — live memories with no current vector, which relevance retrieval cannot find
  until the embedding task catches up.
- `users` — one entry per user with a memory or a conversation queued for reflection. `username` is
  absent for a user with none recorded, as on `MemorySummary`.

### List Reflection Progress

- **Endpoint**: `GET /memories/reflections` — `izzy-bot-admin` only
- **Query**: `userId` (optional), `username` (optional), `status` (optional, repeatable), `page`, `size` (default `50`),
  `sort` (`updated`, `reflectedThrough`, `attempts`, `status`, `userId`)
- **Response**: paged `ReflectionSummary` — `chatId`, `userId`, `username`, `status`, `attempts`,
  `reflectedThrough`, `updated` — newest change first unless `sort` says otherwise

```
GET /memories/reflections?status=FAILED&sort=updated,desc
```

### Memory Categories

What memories are about, as dotted paths from general to specific, such as `tv.favorites`. The memory
model gives every active or pending memory one to five of them, and does so again when its text
changes. A path has 1 to 4 parts of letters, digits and hyphens, and at most 128 characters. A path and
everything under it is a *group*.

Paths are normalized before use: lower-cased, trimmed, spaces inside a part made hyphens, and a leading
kind (`fact.`) removed, because a category is stored without the kind and applies across all three.

All four endpoints are for `izzy-bot-admin` only. A refusal carries a `message` fit to show.

#### List Categories

- **Endpoint**: `GET /memory-categories`
- **Response**: every category of every user's memories, and every one an administrator added, by path

```json
[
  { "path": "tv.favorites", "kinds": ["FACT", "PREFERENCE"], "adminAdded": false },
  { "path": "work", "kinds": [], "adminAdded": true }
]
```

`kinds` are the kinds of the memories in exactly that category, superseded ones included. It is empty for
a category an administrator added that no memory has yet.

#### Add a Category

- **Endpoint**: `POST /memory-categories`
- **Request Body**: `{ "path": "tv.favorites" }`
- **Response**: `201 Created` with the `MemoryCategorySummary`
- **Errors**: `400` for an invalid path; `409` when it already exists, as a category or as a group

The model is offered an added category for every user's memories. One it made up itself is only offered
again to the user whose memory it is on.

#### Rename a Category

- **Endpoint**: `POST /memory-categories/rename`
- **Request Body**: `{ "from": "tv", "to": "television" }`
- **Response**: `204 No Content`
- **Errors**: `400` for an invalid path, for a `to` that is `from` or under it, or when something under
  `from` would no longer be a valid path; `404` when `from` does not exist; `409` when `to` does

Everything under `from` moves with it, for every user and kind.

#### Merge Categories

- **Endpoint**: `POST /memory-categories/merge`
- **Request Body**: `{ "from": "television", "to": "tv" }`
- **Response**: `204 No Content`
- **Errors**: `400` as for a rename; `404` when either does not exist

Memories in `from` and under it move to the matching path under `to`, without duplicates. **A merge
cannot be undone.** Categories an administrator added under `from` stay so only when `to` was itself
added by one. Renaming and merging change nothing else about a memory, its `updated` time included.

---

## Addresses

A generic postal address — `address`, `city`, `state`, `zip`, all optional. It carries no owner of
its own; ownership is derived entirely from whichever `UserPreferences` row has linked it via
`addressId` (see [Link Address](#link-address) above). The caller is taken from the authenticated
subject, never a path segment.

An address is invisible to `GET`/`PUT`/`DELETE` until it has been linked to the caller's own
preferences — `POST` returns the created address directly, so the id is available immediately, but
reading it back requires linking it first.

### Create Address

- **Endpoint**: `POST /addresses`
- **Request Body**: `Address` (`address`, `city`, `state`, `zip` — all optional strings)
- **Response**: `201 Created` with the created `Address`

### Get Address

- **Endpoint**: `GET /addresses/{addressId}`
- **Response**: `Address`
- **Errors**: `404` if `addressId` is not linked to the caller's own preferences

### Update Address

- **Endpoint**: `PUT /addresses/{addressId}`
- **Request Body**: `Address`
- **Response**: Updated `Address`
- **Errors**: `404` if `addressId` is not linked to the caller's own preferences

### Delete Address

- **Endpoint**: `DELETE /addresses/{addressId}`
- **Response**: `204 No Content`
- **Errors**: `404` if `addressId` is not linked to the caller's own preferences

Deleting an address nulls out `UserPreferences.addressId` at the database level
(`on delete set null`) rather than through application code.

---

## Slash Commands

**There are none at present.** MCP tools and prompts, agents, local tools and `model` can each be a slash command, but only
the ones named in `solesonic.llm.slash-commands.names` are listed or run, and that is empty. The one exception is `logs`,
which the client's "Analyze" button on an error message runs: it is in the list, and the client doesn't show it.

Slash commands are loaded from the connected MCP tool catalog and cached in Redis. The type-ahead endpoint powers command pickers in frontend clients.

### Type-Ahead Search

- **Endpoint**: `GET /slash/commands`
- **Query Parameters**:
  - `command` (string, optional): Prefix to filter commands. Omit to return all commands.
- **Response**: `SlashCommandCatalogResponse` containing a list of matching `SlashCommand` objects

### `/model` (built-in setting command)

`/model` is the one command not sourced from the MCP server. When it is named, it is in the catalog, first, so
it shows up in typeahead — but it is a **setting command**: the client applies it itself through
[Chat Model Selection](#chat-model-selection), and **never sends it as a chat message**. It produces
no turn, no message row, no SSE frames and no assistant response.

```json
{
  "commandType": "model",
  "command": "model",
  "name": "model",
  "description": "Choose the model this chat uses for its next messages",
  "argument": {
    "name": "model",
    "description": "The chat model to use",
    "required": true,
    "optionsPath": "/chats/models"
  }
}
```

- `argument` says what value the command takes and where its valid values come from. `optionsPath`
  is context-relative; append `?chatId=` when there is a chat. Only `/model` carries one today.
- A client recognises a setting command by `commandType: "model"`.
- Sending `commands: ["model"]` on either streaming endpoint is `400 Bad Request`, before anything
  is persisted.

### A2A agent commands (`/network` and others)

Every A2A agent the API discovered at startup is an `agent` command named after its card. Agents come
from LiteLLM's agent gateway (`A2A_LITELLM_BASE_URI`), which is where `/network` lives.

- An agent command chooses the agent for that message, with the chat id as the A2A `contextId`. While the agent's task is
  `input-required`, because it asked something or a game is on, the chat's next messages go to it with no command, for up to a day.
  Once the task is done, a message is routed by what it says; a follow-up such as "and yesterday?" goes back to the agent.
- While the agent works, its status lines (`Running query_sql…`) arrive as `progress` `CUSTOM` events,
  not as answer text. The answer arrives as ordinary `TEXT_MESSAGE_CONTENT`.
- A failed agent task ends the turn with `RUN_ERROR`.
- If the agent whose task is open was not discovered (LiteLLM was unreachable when the API started, for
  example), the turn ends with `RUN_ERROR` code `UPSTREAM_UNAVAILABLE` and the message
  `The <agent> agent is not available right now. Send your message again to continue without it.`
  Its task is closed first, so the next message is routed as usual.
- An agent registered in LiteLLM after the API started appears only after an API restart.
- **Streaming through LiteLLM is unverified.** The SDK streams when the card says
  `capabilities.streaming: true`. If the Java JSON-RPC transport cannot parse LiteLLM's `message/stream`
  response, un-tick streaming on the curated card in LiteLLM: the answer still arrives, as one chunk,
  without the progress events. Record the outcome here once it has been checked against the running
  gateway.

---

## Atlassian Authentication

These endpoints handle the OAuth2 authorization code flow for connecting a user's Atlassian account (Jira/Confluence).

### Get Authorization URI

- **Endpoint**: `GET /atlassian/auth/uri`
- **Response**: `AtlassianAuthLinkResponse` containing the URL the user should visit to authorize access

### OAuth Callback

- **Endpoint**: `GET /atlassian/auth/callback`
- **Query Parameters**:
  - `code` (string): The authorization code returned by Atlassian
- **Response**: `204 No Content`

### Get Accessible Resources

- **Endpoint**: `GET /atlassian/auth/accessible-resources`
- **Description**: Returns the Atlassian sites the authenticated user has access to
- **Response**: JSON string from the Atlassian API

---

## Atlassian Token Broker

The token broker provides short-lived Atlassian access tokens to MCP servers without exposing long-lived refresh tokens. Callers must hold the `token-mint-jira` role.

### Mint Token

- **Endpoint**: `POST /broker/atlassian/token`
- **Authorization**: Requires `token-mint-jira` role
- **Request Body**:
```json
{
  "subject_token": "user-uuid-here",
  "audience": "site-id-optional"
}
```
- **Response**:
```json
{
  "accessToken": "eyJ0eXAiOiJKV1QiLCJhbGciOiJSUzI1NiIs...",
  "expiresInSeconds": 3600,
  "issuedAt": "2025-09-03T16:55:00Z",
  "userId": "user-uuid-here",
  "siteId": "site-id-optional"
}
```

See [mcp-integration.md](mcp-integration.md) for the full token broker architecture and integration guide.

---

## Google Authentication

These endpoints handle the OAuth2 authorization code flow for connecting a user's Google account (Gmail).

### Get Authorization URI

- **Endpoint**: `GET /google/auth/uri`
- **Description**: Builds the Google consent URL. Always requests `access_type=offline` and `prompt=consent`, which is what makes Google return a refresh token.
- **Response**: `GoogleAuthLinkResponse` containing the URL the user should visit to authorize access

```json
{
  "uri": "https://accounts.google.com/o/oauth2/v2/auth?client_id=...&scope=..."
}
```

### OAuth Callback

- **Endpoint**: `GET /google/auth/callback`
- **Query Parameters**:
  - `code` (string): The authorization code returned by Google
- **Description**: Exchanges the code for tokens and stores them, encrypted, against the authenticated user. If Google returns no refresh token — which it does whenever the grant already existed — the previously stored one is kept rather than overwritten.
- **Response**: `204 No Content`

### Get Gmail Profile

- **Endpoint**: `GET /google/auth/profile`
- **Description**: Returns the connected mailbox's own profile. Useful as a post-connect check: a token exchange succeeds even when the Gmail API is not enabled for the project, and that misconfiguration shows up here rather than at connect time.
- **Response**: `application/json` — the Gmail API's own profile document, passed through unchanged

```json
{
  "emailAddress": "someone@example.com",
  "messagesTotal": 12043,
  "threadsTotal": 8871,
  "historyId": "992144"
}
```

### Revoke Access

- **Endpoint**: `POST /google/auth/revoke`
- **Description**: Revokes the grant at Google and deletes the stored token. Safe to call when nothing is connected.
- **Response**: `204 No Content`

### Google Error Responses

Every Google failure — on these endpoints and on the token broker — arrives as a failing status code
with a stable `code` to branch on. Google's own error text is logged, never returned.

```json
{
  "code": "RECONNECT_REQUIRED",
  "message": "Google access is no longer valid. Reconnect your Google account."
}
```

| Code | Status | Meaning |
|---|---|---|
| `RECONNECT_REQUIRED` | `400` | No token stored, or Google answered `invalid_grant` (revoked, expired, or a Testing-mode token past seven days). Retrying cannot fix it — send the user through `GET /google/auth/uri` again |
| `RATE_LIMITED` | `429` | Google is throttling. Back off and retry |
| `UPSTREAM_UNAVAILABLE` | `503` | Google, or the call to it, failed in a way a retry may fix |
| `INTERNAL` | `500` | Anything else |

Unlike the Atlassian endpoints, which render a failure as `200 OK` carrying a chat message, these are
plain REST: a success is `204` and a failure is a 4xx/5xx. A client can branch on the status line
alone.

---

## GitHub Authentication

The OAuth flow that connects a user's GitHub account. The MCP server's `github_*` tools act with it.

| Endpoint | Behavior |
|---|---|
| `GET /github/auth/uri` | Returns `{"uri": "..."}`, GitHub's consent page. Each call issues a new `state`, valid once, for 10 minutes and for this user only. Ask for the link when the user clicks Connect, not earlier. |
| `GET /github/auth/callback?code&state` | Checks the `state`, exchanges the code (PKCE, `S256`) and stores the encrypted token. `204`; `400` for a `state` that is unknown, expired, used or another user's. |
| `GET /github/auth/connection` | `{"connected": true, "login": "octocat"}`, checked at GitHub. Not connected: `{"connected": false, "login": null}`. `400 RECONNECT_REQUIRED` when GitHub no longer accepts the stored token. |
| `POST /github/auth/revoke` | Deletes the grant at GitHub, then the stored token. `204`, also when nothing is connected. If GitHub can't be asked, the connection stays and the answer is an error: try again. |

Errors have the same shape and codes as [Google's](#google-error-responses): `RECONNECT_REQUIRED` (`400`),
`RATE_LIMITED` (`429`), `UPSTREAM_UNAVAILABLE` (`503`) and `INTERNAL` (`500`).

---

## GitHub Token Broker

- **Endpoint**: `POST /broker/github/token`
- **Request and response**: as [Google's](#google-token-broker), except that `expiresInSeconds` is the time the token
  has **left**. A token with less than 10 minutes left is refreshed first.
- **Authorization**: `BrokerAccess`, provider `github`. With `solesonic.identity.broker=enforce`, only the user's own
  delegated token; otherwise also the `token-mint-github` role.

---

## Broker Attachments

Hands one of a user's own chat attachments to the MCP server, which uploads it to Jira as that user.

- **Endpoint**: `GET /broker/attachments/{attachmentId}`
- **Authorization**: only the user's token as the MCP server's broker client exchanged it: `azp` in
  `solesonic.identity.broker-clients` and audience `solesonic.identity.broker-audience`. This holds whatever
  `solesonic.identity.broker` is set to; the `token-mint-*` roles don't grant it. The user is the token's `sub`.
- **Response**: the file, with its stored `Content-Type`, `Content-Length` and its name in `Content-Disposition`.
- **Errors**:
  - `403`: any other token
  - `404`: no such attachment, or someone else's, including one in a shared chat
  - `422`: the file is empty, or its content isn't what its type says. The body is `{"message": "..."}`, written for
    the user. Text types accept any text. A truncated file with a valid header passes.

The jira agent learns the ids from the `solesonic/attachments` metadata of the A2A messages it is sent: a list of
`{id, fileName, contentType, sizeBytes}` for the files on the message being answered, or else on the newest earlier
message that had any. The 3D printing expert (`model3d`) gets the same list, to name the picture a model is made from. No
other agent gets it, and no file content passes through one.

---

## Google Token Broker

The token broker provides short-lived Google access tokens to MCP servers without exposing long-lived refresh tokens. Callers must hold the `token-mint-gmail` role.

### Mint Token

- **Endpoint**: `POST /broker/google/token`
- **Authorization**: Requires `token-mint-gmail` role
- **Request Body**:
```json
{
  "subject_token": "user-uuid-here"
}
```
- **Response**:
```json
{
  "accessToken": "ya29.a0AfB_byC...",
  "expiresInSeconds": 3599,
  "issuedAt": "2026-08-11T16:55:00Z",
  "userId": "user-uuid-here"
}
```

A user who has never connected Google, or whose grant has been revoked, produces a message telling them to re-consent — retrying will not fix it.

See [mcp-integration.md](mcp-integration.md) for the full token broker architecture and integration guide.

---

## Confluence Pages

These endpoints proxy to the Confluence REST API using the authenticated user's stored OAuth token.

### List Pages

- **Endpoint**: `GET /confluence/pages`
- **Response**: `ConfluencePagesResponse`

### Get a Page

- **Endpoint**: `GET /confluence/pages/{id}`
- **Path Parameters**:
  - `id` (string): Confluence page ID
- **Response**: `Page` object

### Create a Page

- **Endpoint**: `POST /confluence/pages`
- **Request Body**: `Page` object in Confluence storage format
- **Response**: `201 Created` with the created `Page`

### Update a Page

- **Endpoint**: `PUT /confluence/pages/{id}`
- **Path Parameters**:
  - `id` (string): Confluence page ID
- **Request Body**: `Page` object
- **Response**: Updated `Page`

### Delete a Page

- **Endpoint**: `DELETE /confluence/pages/{id}`
- **Path Parameters**:
  - `id` (string): Confluence page ID
- **Query Parameters**:
  - `purge` (boolean, default `false`): Permanently delete rather than move to trash
  - `draft` (boolean, default `false`): Delete the draft version
- **Response**: `204 No Content`

---

## Confluence Spaces

### List Spaces

- **Endpoint**: `GET /confluence/spaces`
- **Response**: `SpacesResponse`

### Get a Space

- **Endpoint**: `GET /confluence/spaces/{id}`
- **Path Parameters**:
  - `id` (string): Confluence space ID
- **Response**: `Space` object

### Create a Space

- **Endpoint**: `POST /confluence/spaces`
- **Request Body**: `Space` object
- **Response**: Created `Space`

---

## Health and Monitoring

### Health Check

- **Endpoint**: `GET /actuator/health`
- **Response**: Application health status
- **Use Case**: Monitoring, load balancer health checks

---

## Chat Attachments

Images and documents attached to a chat message. An attachment is uploaded **before** the message
exists — it is staged against the uploading user, then claimed by a message when the client names
its id in `ChatRequest.attachmentIds`. Staged attachments that are never sent are swept after
`solesonic.llm.attachment.staged-ttl`.

Upload size is bounded by `spring.servlet.multipart.max-file-size`. Accepted content types fall into
two groups, and which group a file lands in decides how the assistant reads it:

**Images** — `image/png`, `image/jpeg`, `image/gif`, `image/webp` — are described by a vision model,
and the description is put into the prompt as prose.

**Documents** — `application/pdf`, `text/plain`, `text/markdown`, `text/html`, `text/csv`,
`text/xml`, `application/xml`, `application/json`, `application/rtf`, the Microsoft Office types
(`application/msword`, `application/vnd.openxmlformats-officedocument.*`,
`application/vnd.ms-excel`, `application/vnd.ms-powerpoint`) and OpenDocument text/spreadsheet — are
extracted to text, split, and embedded into the vector store at **conversation scope**. Their
contents reach the model through retrieval rather than being pasted into the prompt, so a long
document costs context only for the passages that bear on the question. The model is told which
documents were attached; it is not shown them in full.

A document is indexed once, on the turn it is first sent, and stays retrievable for the rest of the
conversation. Deleting the attachment, or the chat, deletes its chunks with it.

### Upload an Attachment

- **Endpoint**: `POST /attachments`
- **Consumes**: `multipart/form-data`
- **Form Parameters**:
  - `file` (required): the image
  - `description` (optional): free text describing what the image contains
- **Response**: `201 Created`, `Location` header, and the attachment summary

```json
{
  "id": "3f9a...",
  "chatMessageId": null,
  "fileName": "screenshot.png",
  "description": "the login screen",
  "contentType": "image/png",
  "fileSizeBytes": 20481,
  "described": false,
  "descriptionFailureReason": null,
  "indexed": false,
  "extractionFailureReason": null
}
```

`chatMessageId` stays `null` until a message claims the attachment.

`description` is the note the uploader supplied — never model output. `described` says whether the
vision model produced a description of the image; it is `false` on a freshly staged attachment,
because the vision pass runs on the turn the attachment is sent. `descriptionFailureReason` carries
the same closed set of values as the [`attachment` stream event](#attachment-event-payload), and is
`null` both when the image was described and when it has not been through the vision pass yet. The
description text itself is not exposed: it is a paragraph of prose per image.

### Download an Attachment

- **Endpoint**: `GET /attachments/{attachmentId}`
- **Response**: raw image bytes with the stored content type, a strong `ETag`, and a long-lived
  `Cache-Control` — bytes never change once written, so repeat history loads revalidate rather than
  re-download.

### Delete an Attachment

- **Endpoint**: `DELETE /attachments/{attachmentId}`
- **Response**: `204 No Content`

Works whether or not the attachment has been claimed by a message. Deleting a claimed attachment
leaves the message itself intact.

### Attachments in Chat History

`GET /chats/{chatId}` and `GET /chats/users/{userId}` return each `ChatMessage` with an
`attachments` array of the same summary shape. Bytes are not included; fetch them from
`GET /attachments/{attachmentId}`.

`described` is the durable half of the `attachment` stream event: it survives a reload, so an old
conversation can still show that an image the assistant answered around was never actually read.
`indexed` is the same signal for a document — whether its text is actually retrievable, or whether
the assistant has been answering without it.

### Generated Images in Chat History

The same endpoints return each `ChatMessage` with a `generatedImages` array of
`GeneratedImageSummary` — the durable half of the [`image` stream event](#image-event-payload). An
assistant turn that generated no images carries an empty array.

This is what makes a reloaded conversation render its images without regenerating them. Bytes are
not included; fetch them from `GET /images/{imageId}`.

---

## Image Generation

Image generation through LiteLLM's OpenAI image routes (`/images/generations`, and `/images/edits`
when reference images are sent), served by the `solesonic-image-generation` service. The prompt is the
whole input surface: the image service chooses its workflow from the prompt, and size and the seed are
not caller-tunable.

Every call carries the caller's own [model access key](#model-access-keys). A user with no key is
refused with `403` `LLM_KEY_MISSING` before anything starts, the same as chat. Which users may make
images is LiteLLM's per-key model allowlist: a key that is not allowed the image models comes back as
`FORBIDDEN`.

There are two ways in, and the model never sees an image on either. The service returns the image as
base64, which the API decodes once, stores, and replaces with a reference; nothing downstream carries
the bytes.

1. **Explicit** — `POST /images`, below. The model is not involved at all.
2. **In a conversation** — the `/generate_image` slash command, or the model calling the
   `generate_image` tool itself. The tool stores the image and tells the model only its id, and that it
   cannot see it. The image reaches the client as an [`image` stream event](#image-event-payload) and as
   `message.generatedImages` on [`RUN_FINISHED`](#stream-event-types). It is persisted against the assistant
   turn, so [history](#generated-images-in-chat-history) renders it without regenerating.

### Reference Images

An image tool can be guided by images the user already has — "make this photo a watercolor". The
references are ordinary staged chat attachments (PNG, JPEG or WebP; GIF is not accepted), and the
model never handles them in either direction:

- **In a conversation**, nothing extra is sent. Image attachments on the send are passed to the image
  tool automatically when it is called that turn, by the slash command or by the model. The tool takes
  only a `prompt`; the model has no parameter to put image data in. An attachment that is not the
  caller's, is not an image, or is not a supported type is skipped, and the turn never fails over one.
  At most `IMAGE_MAX_REFERENCE_IMAGES` (16) are sent; if no workflow takes that many, the model is told
  so it can explain.
- **Explicitly**, by listing them on `POST /images` (below). That path is strict: every id must
  resolve and there may be at most 16, or the request is refused before any generation starts.

References go to the image service as `image[]` files with the prompt, and nothing else describes
them. Which counts are valid is decided by the service's workflows, by the number of images. The
image's `referenceAttachmentIds` records which attachments were used.

### List Image Tools

- **Endpoint**: `GET /images/tools`
- **Response**: `200`, the single image tool

```json
[
  {"name": "generate_image", "title": "Generate image", "description": "Generates an image ...",
   "referenceImageSlots": 16}
]
```

Always one entry. The image service chooses the workflow from the request itself.
`referenceImageSlots` is `IMAGE_MAX_REFERENCE_IMAGES`, the most reference images a request may carry.

### Generate an Image (streaming)

- **Endpoint**: `POST /images`
- **Produces**: `text/event-stream`
- **Body**: `{ "prompt": "a lighthouse on a cliff in a storm, dramatic lighting, photorealistic" }`
  - `tool` (deprecated): accepted and ignored. `generate_image` is always called.
  - `referenceAttachmentIds` (optional): at most 16 staged attachment ids to guide the image, in order —
    `{ "prompt": "the same scene as a watercolor", "referenceAttachmentIds": ["3f0c..."] }`. See
    [Reference Images](#reference-images).
- **Errors before the stream starts**: `403` `LLM_KEY_MISSING` for a caller with no model access key

The stream carries exactly one frame, either `complete` or `error`. The image service reports no
progress, so nothing precedes it.

```
event: complete
data: {"imageId":"7c2f...","chatMessageId":null,"imageUrl":"/izzybot/images/7c2f...","prompt":"a lighthouse ...",
       "model":"solesonic-image (izzy-bot)","seed":null,"width":1024,"height":1024,"steps":null,
       "elapsedSeconds":8.2,"fileSizeBytes":1502931,"created":"2026-07-31T16:40:14Z",
       "referenceAttachmentIds":[]}
```

Closing the stream does not cancel the generation. The image is still produced and stored, and can
be fetched by id afterwards.

The deadline is absolute: the admission wait plus `IMAGE_READ_TIMEOUT` (10 minutes) plus 30 seconds.
A stream that reaches it ends with `GENERATION_TIMEOUT`, but a generation still running upstream may
yet finish and appear in [`GET /images`](#list-my-images).

### Generate an Image (non-streaming)

- **Endpoint**: `POST /images/sync`
- **Response**: `201 Created`, `Location` header, and the same body as the `complete` frame

For scripts and tests. It blocks for the whole generation and reports failure as a status code
rather than as an in-band frame. Its own path rather than the streaming one negotiated by `Accept`,
because a client accepting any media type would match both handlers ambiguously.

### Download a Generated Image

- **Endpoint**: `GET /images/{imageId}`
- **Auth**: same bearer token as every other endpoint
- **Response**: raw image bytes, a strong `ETag` (the SHA-256 of the bytes), and a long-lived
  `Cache-Control` — an image never changes once written

Readable only by the user who generated it. The lookup is user-scoped, so another user's image is
**`404`, not `403`** — deliberately, so the endpoint does not confirm that an id exists to someone
who cannot read it.

Because it requires a header, a bare `<img src>` will not work: fetch with the token and hand the
result to the DOM as a blob URL. There are no pre-signed URLs — these are user-generated from
free-text prompts, and an unauthenticated URL would be a capability that outlives the session.

`imageUrl` on every payload is **context-relative** (`/izzybot/images/<uuid>`), not absolute, so it
stays correct behind a proxy that rewrites the host.

### Generated Image Metadata

- **Endpoint**: `GET /images/{imageId}/metadata`
- **Response**: the same body as the `complete` frame, without the bytes

For rendering an image that arrived long before the current page load. `prompt` and `seed` together
are the provenance record: the prompt is the image's `alt` text, and the seed is what lets someone
say *this specific image* when reporting a problem. Every field except `imageId`, `imageUrl`,
`prompt`, `fileSizeBytes`, and `created` may be `null`. The image service returns only a size, so
`model` is the model requested, `elapsedSeconds` is measured by this API, and `seed` and `steps` are
`null` on images generated through LiteLLM.

`GeneratedImageSummary` also carries `userId` (the owner) and `name` (a display name the owner has
set via [rename](#rename-an-image), distinct from `prompt`; `null` until renamed), and
`referenceAttachmentIds` — the attachments the image was guided by, in slot order, never `null` and
empty for a prompt-only image. Those attachments may since have been deleted with their chat; the ids
remain as provenance.

### Managing Generated Images

Self-service endpoints, scoped to the caller the same way `GET /images/{imageId}` is — no `{userId}`
path segment, since the identity comes from the bearer token.

#### List My Images

- **Endpoint**: `GET /images`
- **Query Parameters**: standard pagination (`page`, `size`; default size 20)
- **Response**: `200`, a page of `GeneratedImageSummary`, newest first

#### Rename an Image

- **Endpoint**: `PATCH /images/{imageId}`
- **Request Body**: `{ "name": "lighthouse in a storm" }`
- **Response**: `200`, the updated `GeneratedImageSummary`
- **Errors**: `400` if `name` is blank, `404` if the image is not the caller's

Rename only — the bytes, prompt, and every other field of a generated image are immutable once
written.

#### Delete an Image

- **Endpoint**: `DELETE /images/{imageId}`
- **Response**: `204 No Content`
- **Errors**: `404` if the image is not the caller's

Deletion is permanent and has no soft-delete. If the image was already shown in a past conversation
turn (`chatMessageId` set), it disappears from that turn's history retroactively — there is no
tombstone left behind.

### Admin: Every User's Images

These four endpoints require the **`image-admin`** role and act on any user's images, not just the
caller's — the same idiom `rag-admin` uses for the shared document corpus.

| Method | Endpoint | Notes |
|---|---|---|
| `GET` | `/images/admin` | Paginated, newest first. Optional `?userId=` or `?username=` narrows to one user's images |
| `GET` | `/images/admin/{imageId}` | Any image's bytes; same response and caching as `GET /images/{imageId}`. `404` if it does not exist |
| `PATCH` | `/images/admin/{imageId}` | Rename any image; same request/response shape as the self-service rename |
| `DELETE` | `/images/admin/{imageId}` | Delete any image; `204`, same retroactive-history caveat as above |

Each image on `GET /images/admin`, and the image `PATCH /images/admin/{imageId}` returns, also
carries `username`, the owner's identity-provider username, absent when none is recorded. No other
image response carries it.

### Image Generation Errors

Failures collapse onto a closed set of codes. The message is always user-safe; the underlying detail
from LiteLLM or the image service is logged rather than returned.

| Code | Status on `/images/sync` | Meaning |
|---|---|---|
| `INVALID_PROMPT` | `400` | The prompt was empty or the image service rejected it |
| `INVALID_REFERENCE_IMAGE` | `400` | A reference id is not one of the caller's PNG/JPEG/WebP attachments, more than 16 were sent, no image workflow accepts that many, or the image service rejected an image |
| `FORBIDDEN` | `403` | The caller's model key is not allowed the image models |
| `RATE_LIMITED` | `429` | Too many generations already in flight, or the caller's key is over its budget or rate limit — retry |
| `BACKEND_UNAVAILABLE` | `503` | The image service, or ComfyUI behind it, could not be reached |
| `GENERATION_TIMEOUT` | `504` | Generation did not finish within the deadline |
| `INTERNAL` | `500` | Anything else |

A caller with no model access key gets `403` with `LLM_KEY_MISSING` (see
[Model Access Keys](#model-access-keys)) instead, on both endpoints, before any generation starts.

On the streaming endpoint the same payload arrives as the terminal `error` frame, since the response
status is already committed by the time a generation can fail:

```
event: error
data: {"code":"GENERATION_TIMEOUT","message":"Image generation is taking longer than expected. Please try again."}
```

---

## Deploy Runs

When a deploy tool answers with a Woodpecker run (it started one, found one running, or was asked for a status), the run is
stored. A started run is sent at once as a `CUSTOM` event with `name: "pipeline"`, and so is a run that an earlier message
already shows. Any other run comes with `RUN_FINISHED`, unless it has ended and the same reply goes on to start a deploy: then
it is dropped, and only the new deploy is shown. Every `ChatMessage` has a `pipelineRuns` array. A chat has one
entry per run, on the turn that first named it. There is no endpoint that starts a deploy.

- **`GET /pipeline-runs/{pipelineRunId}/metadata`** — the reference with its latest state, for polling. Never cached. While the
  run goes on, or the deploy after it isn't started yet, it is read anew from the MCP server (`woodpecker_get_run`) as the caller, who needs `mcp-deploy-admin`; when
  that fails, the answer is the state last read. `404` for another user's run.

The turn that starts a deploy ends with its card: its message has no text, and the model isn't called after the tool.

A `PipelineRunSummary` is `{ pipelineRunId, chatId, chatMessageId, repositoryId, name, run, state, progress, activity, agents[] { name, state },
stages[] { name, state, done, total, startedAt, finishedAt }, branch, commit, url, started, finished, next { id, name, run, message, pipelineRunId } }`. `state` is Woodpecker's: `created`, `pending`, `running` or `blocked` while the run
goes on, then `success`, `failure`, `killed`, `canceled`, `skipped`, `error` or `declined`. `progress` is the share of the
run's steps that are done, and `activity` what it is doing, such as `Testing nba-agent`. A stage
is one step (`git`, `checkout`, `build`, `test`, `deploy`) of every agent in the run, `done` of `total` of them ended; `stages` is
null for older runs and until Woodpecker has created the steps.

`next` is the deploy that was approved to follow the run; the MCP server starts it once the run has succeeded. Until then its `run` is
null, and the client goes on polling the run after its end. A started one has its own entry on the same message, `pipelineRunId`. When it
wasn't started, `message` says why.

---

## 3D Models

Files for a 3D printer. They belong to the `solesonic-3d-generation` service, which has no public address: this API passes every
request under `/3d-models` on to it with the caller's own token, and the service decides what they may see. A model is always asked for
in a conversation, from the 3D printing expert (`model3d`); there is no endpoint that starts one. Two kinds are made:

- `sculpt`: a shape made from a picture, for its looks. The picture is an attachment on the message, or is
  made from the prompt. Sides the picture does not show are guessed.
- `part`: a functional object with exact dimensions, designed as CAD, of as many pieces as it needs.

Nothing is made until the user approves the expert's card. Each piece is its own model with its own files, all on the same turn. The
reference is sent as a `CUSTOM` event with `name: "model3d"` when a model starts and again when it ends, and every `ChatMessage` has a
`generated3dModels` array. While the service can't be reached a reference can be only `{"modelId": "..."}`; the client then polls for the rest.
A user can have one design being made at a time. When a model is ready the user also gets a push notification (`MODEL_3D_READY`).

- **`GET /3d-models/{modelId}/metadata`** — the reference with live progress, for polling. Never cached.
- **`GET /3d-models/{modelId}/content?format=stl`** — a finished file: `stl`, `3mf`, or `step` for a part.
  `422` for any other format, `409` while it is not ready, `404` when it has no such file.
- **`GET /3d-models/{modelId}/thumbnail`** — a PNG still of a finished model, drawn on first request. `409` while
  it is not ready, `404` when it cannot be drawn.
- **`GET /3d-models?page=0&size=20`** — the caller's own models, newest first, as a page.
- **`PATCH /3d-models/{modelId}`** — `{"name": "..."}` sets the display name.
- **`DELETE /3d-models/{modelId}`** — deletes the model and its files.

Another user's model is a `404` on all of these. The **`image-admin`** role can act on any user's models:

- **`GET /3d-models/admin?userId=&username=&page=0&size=20`** — every user's models, with `username`; either
  filter narrows it to one user.
- **`GET /3d-models/admin/{modelId}/content?format=stl`**, **`GET /3d-models/admin/{modelId}/thumbnail`**, **`PATCH /3d-models/admin/{modelId}`** and
  **`DELETE /3d-models/admin/{modelId}`** — as above, for any user's model.

```json
{
  "modelId": "7c2f...",
  "chatId": "a1b2...",
  "kind": "part",
  "prompt": "A 60 x 40 x 4 mm mounting plate with four 3.2 mm holes",
  "formats": ["stl", "3mf", "step"],
  "notes": [],
  "status": "completed",
  "progress": 100,
  "progressMessage": null,
  "errorCode": null,
  "errorMessage": null,
  "dimensionsMm": [60.0, 40.0, 4.0],
  "created": "2026-12-27T12:00:00Z",
  "completed": "2026-12-27T12:01:10Z",
  "userId": "d4e5...",
  "name": null,
  "username": null
}
```

`status` is `queued`, `in_progress`, `completed` or `failed`. `errorMessage` is safe to show for every
`errorCode`: `INVALID_PROMPT`, `INVALID_SIZE`, `INVALID_REFERENCE_IMAGE`, `RATE_LIMITED`,
`BACKEND_UNAVAILABLE`, `NOT_PRINTABLE`, `DESIGN_FAILED`, `GENERATION_FAILED`, `GENERATION_TIMEOUT`.

---

## Speech

`POST /speech` reads a short text aloud, on the caller's own [model access key](#model-access-keys). The voice
and model are set in the [configuration](configuration.md#speech-configuration); a body that names them, or a
speed, is not obeyed. The client sets the speed as it plays the clip.

- **Request Body**: `{"text": "..."}`, up to 1,000 characters
- **Response**: `200` with the clip as `audio/mpeg`, and `Cache-Control: no-store`

Failures have the body `{"code": "...", "message": "..."}`, with a message that is safe to show:

| Status | `code` | When |
|---|---|---|
| `400` | `INVALID_TEXT` | The text is blank or too long |
| `403` | `LLM_KEY_MISSING` | The caller has no model access key |
| `403` | `FORBIDDEN` | The caller's key may not use the speech model |
| `429` | `RATE_LIMITED` | The caller's key is over a limit |
| `503` | `UNAVAILABLE` | LiteLLM or the speech service can't be reached, or failed |
| `504` | `TIMEOUT` | The clip took too long |

The text is never logged.

## Push Notifications

Browser push (Chrome Web Push) for a user who is not looking: a turn finished or failed while no
client was reading its chat, or an elicitation is waiting for an answer. A waiting elicitation is
pushed once more, as a reminder, if it is still unanswered after `PUSH_ELICITATION_REMINDER_SECONDS`,
whether or not a client is reading. A cancelled turn is never pushed.

Chrome only (Android first; desktop Chrome works the same way). A subscription from any other push
service is refused. **No push ever carries conversation content**: no chat title, no message text, no
tool data.

Every endpoint requires a bearer token. A `{userId}` that is not the caller is a `404` on every method.
Failures carry a real status code and a body of `{"code": "…", "message": "…"}`.

### Get the VAPID Public Key

`GET /push/vapid-public-key`

```json
{ "publicKey": "BNdob4CMvKr3gKuFBgEvuKNLcvLj6Vh9NLyUdB-FXUCFR4rqn7cNZ9uc3_BD__G7pifMRrEq45qQxySV4cUeOKY" }
```

The base64url, 65-byte uncompressed P-256 point the browser passes as `applicationServerKey` to
`pushManager.subscribe`. `503 PUSH_DISABLED` when `PUSH_ENABLED=false`: the UI hides the feature. A key
different from the one a browser subscribed with means the deployment's keys were rotated, and that
browser has to subscribe again.

### List Subscriptions

`GET /users/{userId}/push-subscriptions` — `200`, newest first:

```json
[
  {
    "id": "6f1c…",
    "label": "Chrome on Android",
    "userAgent": "Mozilla/5.0 (Linux; Android 14) …",
    "created": "2026-10-20T12:00:00Z",
    "updated": "2026-10-20T12:00:00Z",
    "lastDelivered": null
  }
]
```

The endpoint and keys are **never** returned.

### Subscribe a Browser

`PUT /users/{userId}/push-subscriptions` — an idempotent upsert keyed on `subscription.endpoint`.

```json
{
  "subscription": {
    "endpoint": "https://fcm.googleapis.com/fcm/send/…",
    "expirationTime": null,
    "keys": { "p256dh": "…", "auth": "…" }
  },
  "label": "Chrome on Android"
}
```

- `subscription` is exactly `PushSubscription.toJSON()`. `label` is 1–128 characters.
- `user_agent` is taken from the request's `User-Agent` header, truncated to 256 characters, for display only.
- An endpoint already stored under another user moves to the caller: only the browser holding a
  subscription knows its endpoint and keys, so the user signed in on it last owns it.
- A user keeps at most 20 subscriptions; past that, the oldest are deleted. A browser still in use
  simply subscribes again.

| Status | Meaning |
|---|---|
| `201` | Created → `PushSubscriptionSummary` |
| `200` | Updated, including a move from another user → `PushSubscriptionSummary` |
| `400 UNSUPPORTED_BROWSER` | The endpoint's host is not an allowed push service (a Firefox endpoint, say) |
| `400 INVALID_SUBSCRIPTION` | A malformed URL or keys, or a missing or oversized label |
| `503 PUSH_DISABLED` | Push is switched off |

### Delete a Subscription

`DELETE /users/{userId}/push-subscriptions/{subscriptionId}` — `204`, or `404`. The UI deletes its row
before signing out.

### Send a Test Push

`POST /users/{userId}/push-subscriptions/{subscriptionId}/test` — one synchronous send that bypasses
preferences and presence.

| Status | Meaning |
|---|---|
| `204` | The push service accepted it |
| `410 SUBSCRIPTION_GONE` | The push service says the subscription is dead. The row has been deleted; subscribe again |
| `502 DELIVERY_FAILED` | Any other failure |
| `404` / `503 PUSH_DISABLED` | |

### Notification Preferences

`GET /users/{userId}/push-preferences` / `PUT /users/{userId}/push-preferences`

```json
{ "turnComplete": true, "elicitation": true, "interestOffers": true, "interestUpdates": true }
```

- `GET` with nothing stored returns all four `true`.
- `PUT` requires `turnComplete` and `elicitation`, non-null (`400 INVALID_PREFERENCES` otherwise), and
  answers `200` with what was stored.
- `interestOffers` and `interestUpdates` are **optional on `PUT`: absent means unchanged**. They came after
  clients that send only the first two, and a client that does not know about them must not switch
  them off by leaving them out.
- `jobUpdates` (job alerts from the jobs agent, `AGENT_UPDATE` pushes) follows the same rule: optional,
  absent means unchanged, `true` when nothing is stored. So does `scheduledActions` (`REMINDER` and
  `SCHEDULED_ACTION` pushes).
- Deliberately not part of `UserPreferences`: that endpoint is a full replace, and a client that does
  not send these fields would silently switch notifications off.

### Push Payload

What the service worker receives after decryption:

```json
{
  "version": 1,
  "type": "TURN_FINISHED",
  "title": "<solesonic.llm.bot.name>",
  "body": "Your reply is ready",
  "url": "/chat/<chatId>",
  "tag": "chat:<chatId>",
  "timestamp": "2026-10-20T12:00:00Z"
}
```

| `type` | `body` | `url` | `tag` |
|---|---|---|---|
| `TURN_FINISHED` | `Your reply is ready` | `/chat/<chatId>` | `chat:<chatId>` |
| `TURN_FAILED` | `Your request couldn't be completed` | `/chat/<chatId>` | `chat:<chatId>` |
| `ELICITATION_WAITING` | `A tool is waiting for your answer` | `/chat/<chatId>` | `elicitation:<elicitationId>` |
| `INTEREST_OFFER` | `I can keep you posted on something you're interested in` | `/interests/offers/<offerId>` | `interest-offer:<offerId>` |
| `INTEREST_UPDATE` | `There's news on one of your interests` | `/chat/<chatId>` | `interest:<agentId>` |
| `AGENT_UPDATE` | `There are new job matches` (agent `jobs`), else `An agent has an update for you` | `/chat/<chatId>` | `chat:<chatId>` |
| `REMINDER` | `You have a reminder` | `/chat/<chatId>` | `chat:<chatId>` |
| `SCHEDULED_ACTION` | `A scheduled action has run` | `/chat/<chatId>` | `chat:<chatId>` |
| `TEST` | `Notifications are working` | `/settings/notifications` | `test` |

- `url` is always a same-origin path.
- An unknown `type` must be displayed using `title` and `body` as given. `version` changes only on a
  breaking change.
- `actions` is optional and present only when there are actions, so every other payload is unchanged.
  Only `INTEREST_OFFER` carries any: `[{"action":"enable","title":"Enable"},{"action":"dismiss","title":"Not now"}]`.
  **Enable** opens `/interests/offers/<offerId>?intent=accept`, where the app shows what would be watched
  and asks for one tap; **Not now** just closes the notification. The service worker never calls an
  endpoint: it holds no token, and the lock screen deliberately does not name the topic.
- A turn or elicitation push is sent with `Urgency: high`, so an idle phone in Doze is woken for it. A
  turn's push lives 24 hours at the push service; an elicitation's only for as long as it can still be
  answered. Interest pushes are `Urgency: normal`: an offer lives `INTEREST_OFFER_TTL_DAYS`, an update 24
  hours, and a newer update for the same agent replaces one still queued. Neither is held back by
  presence.

### Push Error Codes

| Code | Status | Meaning |
|---|---|---|
| `PUSH_DISABLED` | `503` | `PUSH_ENABLED=false` |
| `UNSUPPORTED_BROWSER` | `400` | The subscription is not from an allowed push service |
| `INVALID_SUBSCRIPTION` | `400` | The subscription or its label is malformed |
| `INVALID_PREFERENCES` | `400` | A preference field is missing |
| `NOT_FOUND` | `404` | No such subscription, or the path names another user |
| `SUBSCRIPTION_GONE` | `410` | The browser is no longer subscribed; its row is gone |
| `DELIVERY_FAILED` | `502` | The push service did not accept a test push |

---

## Agent Updates (service to service)

`POST /agent-updates` lets an A2A agent (today only the jobs agent, `/jobs`) write a chat for a user and
have it pushed, the way a news interest does. It is never called with a user's token.

- **Auth:** a Keycloak client-credentials token whose `roles` claim holds `agent-notifier` (the
  `jobs-agent` client). Anything else is `403`.
- **Body** (`Content-Type: application/json`):

```json
{
  "userId": "<uuid>",
  "agent": "jobs",
  "title": "3 new jobs for you",
  "markdown": "## Startups\n- [Data Engineer at Acme](https://acme.example/careers/42) ...",
  "idempotencyKey": "jobs:alert:<alert id>",
  "groupName": "Jobs",
  "pinAgent": true
}
```

| Field | Rules |
|---|---|
| `userId` | Required. A user who has signed in at least once, else `404 USER_NOT_FOUND` |
| `agent` | Required. Must be in `AGENT_UPDATES_AGENTS` (default `jobs`), else `403 UNKNOWN_AGENT` |
| `title` | Required. Plain text; markup is stripped and it is cut to 120 characters |
| `markdown` | Required, at most 16 KB. Kept: plain markdown and inline `[text](https://...)` links. Removed: images, HTML, reference links, bare URLs, non-https links (only their label stays), email addresses |
| `idempotencyKey` | Required, 8 to 128 of `A-Z a-z 0-9 : . _ -`. Unique per agent |
| `groupName` | Optional. The user's chat group to file it in, created the first time; default `Jobs` for `jobs` |
| `card` | Optional. `{ activityType, content }`, as an agent sends one over A2A (see Activity Cards). Shown in place of `markdown`, which is shown when the card can't be |
| `pinAgent` | Optional. `true` notes the agent as the last to speak in the new chat (for 24 h), so a reply about the update goes to the agent with `contextId` = the chat id |

- **`201`** `{"chatId": "<uuid>", "updateId": "<uuid>", "duplicate": false}`: one chat holding one
  `ASSISTANT` message was written, and an `AGENT_UPDATE` push sent (if the user's `jobUpdates` is on).
- **`200`** `{..., "duplicate": true}`: the key was delivered before; this is that first chat, nothing
  new is written or pushed. A key first used for another user is `400`.
- **`429 RATE_LIMITED`**: more than `AGENT_UPDATES_MAX_PER_DAY` (default 10) updates for this user in
  the last 24 hours.
- **`400 INVALID_UPDATE`**: a missing or malformed field.

Errors are `{"errorCode": "...", "message": "..."}`; messages never repeat the update's content.

---

## Activity Cards

A tool, or an A2A agent, can show its result as a card, sent as an AG-UI `ACTIVITY_SNAPSHOT` while the turn runs and kept on the turn's assistant message:
`activities` on a `ChatMessage`, in history and on the `RUN_FINISHED` frame, is `[{ messageId, activityType, content }]`, or null. The
content comes from the tool or the agent's data, except where said below. A client ignores an `activityType` it doesn't know. A card can be the
whole reply: the message is then empty.

`activityType: "calendar"`, from `list_calendar_events`:

```
{ from, to, cutShort, events: [{ id, title, allDay, start, end, location?, guests: [], link? }] }
```

`from` and `to` are the days asked for, both included. `start` and `end` are the user's local time with its offset
(`2027-01-15T09:00:00-05:00`), or, for an all-day event, its first and last day (`2027-01-15`). `cutShort` means there were more than 50.

`activityType: "schedule"`, from an agent such as `nba`, as the whole reply:

```
{ title, timeZone, asOf, games: [{ id, start, timeSet, day, state: pre|in|post, status, away, home, venue, broadcasts: [], note }] }
away, home: { abbreviation, name, record, color, score, winner }
```

`start` and `asOf` are UTC, and `timeZone` is the user's. With `timeSet` false only `day`, the league's date, is known. `color` is a
hex colour without `#`. A text that isn't known is empty. Scores are as of `asOf`: the card isn't updated.

`GET /games/nba/{gameId}` has the details of a game on it, by its `id`, as they are now (at most 20 seconds old):

```
{ id, state: pre|in|post, status, asOf, away, home, series }
away, home: { abbreviation, score, winner, periods: [], leaders: [{ category, player, value }],
              injuries: [{ player, status, reason }], lastFive: [{ result, score, opponent, away }] }
```

`leaders` are the season's before the game and the game's own after its start. `injuries` are left out of a finished game, and
`lastFive`, newest first, is only there before one. `404` for a game that ESPN doesn't have, `502` when ESPN can't be read.

The other cards of an agent such as `nba`, each `{ title, season, asOf, ... }`. `player`, and `injuries` for a named player, can have a few sentences below; the others are
the whole reply, unless the agent lacks someone the question names:

```
standings:  conferences: [{ name, teams: [{ ...TEAM, seed, wins, losses, winPercent, gamesBehind, lastTen, streak, asked }] }]
player:     players: [{ id, name, jersey, position, team: TEAM, height, weight, age, experience, draft, birthplace,
                        stats: [{ ...STAT, career }], games: [{ day, away, opponent, result, score, stats: [STAT] }] }]
team-stats: teams: [{ ...TEAM, record, standing, stats: [STAT] }]
leaders:    categories: [{ name, leaders: [{ player, team: TEAM, value }] }]
injuries:   teams: [{ ...TEAM, players: [{ name, position, status, injury, returns, updated, note }] }]
TEAM: { abbreviation, name, color }    STAT: { label, name, value }
```

Values are display text, and `asOf` is UTC. `asked` marks a team the question names. Several `players` or `teams` are a comparison, of at
most 4. `games` are the last five, newest first, and `day` is the user's.
`injuries` can be the whole league's: `returns` is ESPN's estimate, a date like `updated`, or empty.

`activityType: "box-score"`, a live or finished game's, as the whole reply:

```
{ title, timeZone, asOf, id, day, start, state: in|post, status, venue, columns: [{ label, name }], away, home }
away, home: { ...TEAM, record, score, winner, periods: [], totals: [], didNotPlay: [],
              players: [{ name, position, starter, stats: [] }] }
```

`stats` and `totals` are in the order of `columns`. `start` and `asOf` are UTC and `day` is the user's. While the game is on, a client
keeps the card up to date with `GET /games/nba/{gameId}/box-score`, by its `id` (at most 20 seconds old):

```
{ id, state: in|post, status, asOf, columns: [{ label, name }], away, home }
away, home: { abbreviation, score, winner, periods: [], totals: [], players: [{ name, position, starter, stats: [] }], didNotPlay: [] }
```

`404` for a game without a box score yet, `502` when ESPN can't be read.

The cards of the other agents. A text that isn't known is empty, an unknown number is null, and `sources` is `[{ name, url }]`:

```
watch:         { title, country, titles: [{ name, year, kind: tv|movie, why, sources, status: available|paid|none|unchecked,
                 included: [], free: [], paid: [], url }] }
products:      { title, recommendation, products: [{ name, price, bestFor, pros: [], cons: [], specs: [{ name, value }], sources }] }
recipe:        { title, servings, time, ingredients: [{ amount, unit, item }], steps: [], tips: [], sources }
places:        { title, places: [{ name, area, price, knownFor, note, sources }] }
tour-dates:    { title, dates: [{ date, city, venue, note, sources }] }
itinerary:     { title, before: [{ text, sources }], days: [{ title, items: [{ time, text }] }], sources }
log-errors:    { title, since, errors: [{ service, type, message, count, previous, isNew, lastSeen, url }], truncated }
log-health:    { title, services: [{ service, records, errors, warnings, lastRecord }], restarts: [{ at, service }] }
log-timeline:  { title, bucket: minute|hour|day, services: [], points: [{ at, records, errors, warnings }] }
network-usage: { title, kind: devices|apps, from, to, rows: [{ name, detail, bytes, flows }], truncated }
issues:        { title, jql, first, total, issues: [{ key, url, summary, status, assignee, issueType, priority, updated }] }
pull-requests: { title, pullRequests: [{ repository, number, title, author, state, review, created, url }], notes: [] }
code-review:   { repository, number, title, url, commit, summary, findings: [{ file, problem, why }], notes: [] }
jobs:          { title, jobs: [{ number, title, url, company, size, location, mode, salary, why: [], updated }], question }
question:      { question, options: [], other }
```

`products`, `recipe`, `places`, `tour-dates`, `itinerary` and the suggestions in `watch` are written by a model from web pages, and
checked by the agent: it puts in the links itself, and leaves out an entry without a source. The others are data. A reply to a job names it
by its `number`. The `log-*` and `network-usage` cards have an answer in words below them.

`question` has the likely answers to what the reply asks, and comes from any agent that asks the user something, or from the chat model's
`ask_user` tool. The message's text has the whole question, so a client that doesn't know the card loses only the buttons; the card's
`question` is for its label. The run has ended: a client sends the option the user picks, word for word, as their next message, and with
`other` lets them type an answer too. Only the chat's latest reply can still be answered. It is not an
[elicitation](elicitation.md), which holds the run open for an approval or a form.

A card reaches the chat the same way when the chat model asks the experts itself (`ask_experts`).

An agent sends a card through the A2A extension `urn:solesonic:a2a:extension:activity:v1`, named in each message's `extensions`: an
artifact with one data part, `{ "activity": { "activityType", "content" } }`. Only the types above, without `calendar`, are accepted from an agent, up to 64 KB,
and not in a shared conversation.

## Scheduled Actions

Reminders and prompts that run later. They are created in chat, by the model's `schedule_action` tool; `list_scheduled_actions` and
`delete_scheduled_action` are its other two. A prompt is saved only once the user approves its card; a reminder is saved at once.
None of the three is offered in a shared conversation.

```
ScheduledActionSummary       { id, kind: REMINDER|PROMPT, title, instructions, startsAt, repeats: ONCE|DAILY|WEEKDAYS|WEEKLY|MONTHLY,
                               status: ACTIVE|PAUSED, nextRunAt, lastRunAt|null, lastChatId|null }
ScheduledActionUpdateRequest { title?, instructions?, startsAt?, repeats?, status? }       -- absent = unchanged
```

`startsAt` is a local time in the user's own zone, without an offset (`2027-01-15T07:00`).

| Method | Path | Behaviour |
|---|---|---|
| `GET` | `/users/{userId}/scheduled-actions` | The user's actions, next run first |
| `PATCH` | `/users/{userId}/scheduled-actions/{actionId}` | Changes it. A new time or repeat, or resuming, works out the next run again |
| `DELETE` | `/users/{userId}/scheduled-actions/{actionId}` | `204`. The chats it made stay |

- Each run writes a new chat and pushes. A one-time action is deleted once it has run.
- A prompt runs on the memory model with the user's own key. It can search the web and read the user's Gmail, each only if their roles
  allowed it when the action was last saved, and Gmail only while Google is connected. It can list their Google Calendar and Tasks if they
  granted those. It can't ask the experts or use Jira or GitHub.
- A failed prompt is tried 3 times, 5 minutes apart. Then a chat says so, and the next run stands.
- Errors: `404 ACTION_NOT_FOUND`, `400 INVALID_ACTION`, `409 ACTION_LIMIT_REACHED` (50 per user).

## Interest Agents

The application watches what memory learns about a user, notices a durable interest that public news
covers, and **offers** an agent that monitors it. Nothing is monitored until the user accepts. An
accepted news agent searches on its cadence and, when something new and relevant turns up, creates a
**new chat** holding a summary with numbered citations and a source list, and pushes
`INTEREST_UPDATE` with that chat's id. The chat is ordinary: the user can ask follow-up questions in it.

Every endpoint requires a bearer token. A `{userId}` that is not the caller is a `404` on every method,
as on the push endpoints. Failures carry a real status code and a body of `{"code": "…", "message": "…"}`.

### Wire shapes

```text
InterestOfferSummary       { id, agentType: "NEWS", label, rationale,
                             status: PENDING|ACCEPTED|DECLINED|EXPIRED|WITHDRAWN, created, expires }
InterestAgentSummary       { id, agentType, label, query, cadence: DAILY|WEEKLY, status: ACTIVE|PAUSED,
                             chatGroupId|null, nextRunAt, lastRunAt|null, lastUpdateAt|null,
                             lastFailureAt|null, failures, created }
InterestUpdateSummary      { id, agentId|null, label, chatId, itemCount, created }
InterestAcceptRequest      { cadence?: DAILY|WEEKLY }                  -- absent body or cadence = DAILY
InterestAgentUpdateRequest { label?, query?, cadence?, status? }       -- absent = unchanged
```

An offer never exposes its search query, topic key or the memories it came from.

### Endpoints

| Method | Path | Does |
|---|---|---|
| `GET` | `/users/{userId}/interest-offers` | Pending, unexpired offers (0 or 1). Lets the UI show a banner when push is off |
| `GET` | `/users/{userId}/interest-offers/{offerId}` | One offer, any status — the screen a push opens |
| `POST` | `/users/{userId}/interest-offers/{offerId}/accept` | `201` + `InterestAgentSummary`. Creates the agent and a chat group `News: <label>`; no chat. The first update arrives on the next news tick |
| `POST` | `/users/{userId}/interest-offers/{offerId}/decline` | `204`. The topic is not offered again for `INTEREST_DECLINE_COOLDOWN_DAYS` |
| `GET` | `/users/{userId}/interest-agents` | The user's agents, oldest first |
| `PATCH` | `/users/{userId}/interest-agents/{agentId}` | Changes `label`, `query`, `cadence`, `status`. Resuming a paused agent clears its failures and makes it due now |
| `DELETE` | `/users/{userId}/interest-agents/{agentId}` | `204`. Deletes the agent and its seen items; **keeps its chats, chat group and update rows** (`agentId` becomes null) |
| `POST` | `/users/{userId}/interest-agents/{agentId}/run` | `202` + `InterestAgentSummary`. Makes the agent due now; the next tick picks it up |
| `GET` | `/users/{userId}/interest-agents/{agentId}/updates?page=&size=` | The agent's updates, newest first (`Page<InterestUpdateSummary>`) |
| `GET` | `/users/{userId}/interest-updates/by-chat/{chatId}` | The update a chat came from, or `404` — how a chat screen knows to badge a news chat |

Accepting requires the caller's token to carry the `mcp-web-search` client role, the one the MCP
server's search tools check: background runs search on the application's own credentials, so this is
where the user's right to search is checked. `label` is at most 120 characters and `query` 400, each a
single line.

### Interest Error Codes

| Code | Status | Meaning |
|---|---|---|
| `OFFER_NOT_FOUND`, `AGENT_NOT_FOUND`, `UPDATE_NOT_FOUND` | `404` | No such row for this user, or the path names another user |
| `OFFER_ALREADY_DECIDED` | `409` | The offer was already accepted, declined, expired or withdrawn |
| `OFFER_EXPIRED` | `409` | The offer passed its expiry; it is now `EXPIRED` |
| `AGENT_LIMIT_REACHED` | `409` | The user already has `INTEREST_MAX_AGENTS_PER_USER` agents |
| `OFFER_WITHDRAWN` | `410` | None of the memories behind the offer is still live (or an agent already watches the topic); it is now `WITHDRAWN` |
| `INVALID_AGENT_UPDATE` | `400` | An empty or invalid edit, or a run of a paused agent |
| `NOT_PERMITTED` | `403` | The caller lacks the `mcp-web-search` role |
| `RUN_TOO_SOON` | `429` | The agent ran within `INTEREST_NEWS_MANUAL_RUN_COOLDOWN_MINUTES` |

### A news chat

One `ASSISTANT` message, rendered entirely by the server:

```markdown
## <headline>

*<label> · Oct 21, 2026 · 3 sources*

<summary, each citation a link: [[1]](https://…)>

### Sources

1. [<title>](https://…) — <host>
   <what it adds>
```

Every link in it was built from a search result; the model can only cite by number. The chat is named
`<label> · Oct 21` and filed in the agent's chat group while that group exists.

---

## Shared Sessions

Several users work with one A2A agent in one shared chat. Today a session has two participants, the inviter and
the invitee, and the agent must be one that `SHARED_SESSION_AGENTS` allows. The first use is the Family Feud agent,
but nothing here knows about games: the agent reports who it is waiting on and what it expects next.

A shared chat can only be reached through `/shared-sessions`. Every `/chats` and `/streaming/chats` endpoint
answers `404` for one. The caller always comes from the token, and a session or invite the caller doesn't belong
to is a `404`.

### Endpoints

| Method | Path | Result |
|---|---|---|
| `POST` | `/shared-sessions/invites` `{username, agentName, openingMessage?}` | `201 SessionInviteSummary`. The username matches exactly, ignoring case |
| `GET` | `/shared-sessions/invites?direction=incoming\|outgoing` | Pending invites, newest first |
| `GET` | `/shared-sessions/invites/{inviteId}` | One invite you sent or received |
| `POST` | `/shared-sessions/invites/{inviteId}/accept` | `201 SharedSessionSummary`. Creates the session and, if the invite has one, sends its opening message as you |
| `POST` | `/shared-sessions/invites/{inviteId}/decline` | `204` |
| `DELETE` | `/shared-sessions/invites/{inviteId}` | `204`. The inviter cancels |
| `GET` | `/shared-sessions?status=` | A page of `SharedSessionSummary`. Without `status`, sessions that still take messages (`ACTIVE`, `COMPLETED`) |
| `GET` | `/shared-sessions/{sessionId}` | `SharedSessionSummary` |
| `GET` | `/shared-sessions/{sessionId}/messages` | The whole transcript; each `USER` row carries `senderUserId` |
| `POST` | `/shared-sessions/{sessionId}/messages` `{text}` or `{promptAnswer: {elicitationId, action, content}}` | `202 {runId, messageId}`. The run streams on `/stream` |
| `GET` | `/shared-sessions/{sessionId}/stream` (`Last-Event-ID` or `?lastEventId=`) | SSE that follows every run, whoever started it |
| `POST` | `/shared-sessions/{sessionId}/cancel` | `202` signalled, `204` nothing running |
| `DELETE` | `/shared-sessions/{sessionId}` | `204`. You leave, which closes the session for everyone |

`openingMessage` is the text the session starts with. It is sent to the agent as the invitee once they accept. It
is agent-specific (the Feud screens send `new show` or `new main game`), optional, and limited to
`SHARED_SESSION_MAX_MESSAGE_CHARACTERS`.

### Wire shapes

```json
SharedSessionSummary {
  "id", "chatId", "agentName", "status": "ACTIVE|COMPLETED|CLOSED|EXPIRED",
  "participants": [{"userId", "seat": 0, "name": "Alex", "username", "left": false}],
  "turn": {"userIds": ["…"], "next": "answer", "over": false, "inputHiddenFrom": ["Sam"]} | null,
  "prompt": {"elicitationId", "message", "requestedSchema", "meta", "forUserIds": ["…"]} | null,
  "yourTurn": true, "runActive": false, "created", "updated"
}

SessionInviteSummary {
  "id", "inviterUserId", "inviterUsername", "inviterDisplayName",
  "inviteeUserId", "inviteeUsername", "inviteeDisplayName",
  "agentName", "openingMessage", "status": "PENDING|ACCEPTED|DECLINED|CANCELLED|EXPIRED", "sessionId",
  "created", "expires"
}
```

- **`turn`:** what the agent's last reply said about who it is waiting on.
  - `next` is the agent's own word for what it expects (`[a-z_]{1,32}`), such as `answer` or `rematch`.
  - `turn` is null until a run reports one.
- **`yourTurn`:** answered for the caller on REST reads, true only while the session is `ACTIVE`. It is null on the
  stream.
- **`prompt`:** the question the last run ended on. A run never waits on it: answering is the next message, and
  only a participant in `forUserIds` may send it.
- **`COMPLETED`:** the agent reported `over`, and the session still takes messages, so it can start again. `CLOSED`
  (a participant left) and `EXPIRED` (idle for `SHARED_SESSION_IDLE_DAYS`) take none.

### The stream

- **Every frame of every run:** every participant reads every frame, the sender included. Sending answers `202`
  rather than streaming, so there is one way frames arrive.
- **Where reading starts:** without a cursor, at the run in progress if there is one (from its `RUN_STARTED`),
  otherwise at the end.
- **Cursors:** a cursor older than the oldest kept frame is `410`. Reload `/messages` and read on with no cursor.
  An empty or expired stream is not `410`: the stream waits for the next message.
- **`RUN_STARTED`:** `input.messages[0].name` is the sender's participant `name`.
- **`CUSTOM session_state`:** carries the `SharedSessionSummary` after every run (just before
  `RUN_FINISHED`/`RUN_ERROR`) and when a participant leaves.
- **Questions:** shared sessions never send `TOOL_CALL_*` frames; the question is `session_state.prompt`.

### Hidden sections

An agent can hide part of a session's text from some participants. **Clients enforce this, not the API:** every
participant still receives all of the text, on the stream and from `/messages`.

- **Markers:** `[[hidden:Sam,Jo]]` … `[[/hidden]]`, inline in the text. Names match participant `name`s, ignoring
  case. A marker with no `[[/hidden]]` hides everything after it.
- **Agent replies:** markers go through unchanged, both live and in `/messages`.
- **`turn.inputHiddenFrom`:** the agent reports it in the `inputHiddenFrom` field of its `solesonic/turn` metadata.
  Unknown names are dropped and the rest are given back in each participant's own spelling. The next typed message
  from a participant in `turn.userIds` is wrapped in a marker naming those participants. This changes the
  `RUN_STARTED` input and the stored `USER` row only: the agent still gets the text as typed. Answers to
  `prompt` and opening messages are never wrapped. A turn saved before this field existed reads as `[]`.
- **Typed markers are removed.** Any marker a participant types is taken out of the displayed text, so a participant
  can't hide text from others or close a section early. The agent still gets the raw text.

### Shared Session Error Codes

Errors are `{code, message}` with a real status:

| Code | Status | Meaning |
|---|---|---|
| `SESSION_NOT_FOUND`, `INVITE_NOT_FOUND` | 404 | Not yours, or doesn't exist |
| `PARTICIPANT_NOT_FOUND` | 404 | No active user with that username, or it's yours |
| `INVALID_INVITE`, `INVALID_MESSAGE`, `MESSAGE_TOO_LONG` | 400 | The request itself is wrong. An agent that may not be shared is `INVALID_INVITE` |
| `INVITE_PENDING` | 409 | An invite is already open between you two |
| `INVITE_NOT_PENDING` | 409 | Accepted, declined, cancelled or expired |
| `RUN_IN_PROGRESS` | 409 | The agent is still answering the last message |
| `NOT_YOUR_TURN` | 409 | The question is for another participant, or has been replaced |
| `SESSION_CLOSED` | 409 | The session takes no messages |
| `TOO_MANY_INVITES` | 429 | `SHARED_SESSION_MAX_PENDING_INVITES` reached |
| `AGENT_UNAVAILABLE` | 503 | The session's agent isn't registered |

Every participant needs a model key: an invite, an accept or a message without one is `403 LLM_KEY_MISSING`.

Push types `SESSION_INVITE` (url `/shared-sessions/invites/{inviteId}`), `SESSION_TURN` and `SESSION_STARTED` (url
`/shared-sessions/{sessionId}`, tag `session:{sessionId}`) are fixed text. They follow the
`sessionInvites`/`sessionTurns` preferences, which are optional on `PUT`, and the absent ones stay unchanged.

## Error Handling

### Standard HTTP Status Codes

- `200 OK` - Successful request
- `201 Created` - Resource created successfully
- `204 No Content` - Successful request with no response body
- `400 Bad Request` - Invalid request format or parameters
- `401 Unauthorized` - Authentication required or invalid token
- `403 Forbidden` - Access denied for the requested resource
- `404 Not Found` - Resource not found
- `409 Conflict` - An attachment named in `attachmentIds` was already sent on another message
- `413 Content Too Large` - Upload exceeds the configured multipart limit
- `415 Unsupported Media Type` - Attachment content type is not an accepted image type
- `429 Too Many Requests` - Too many image generations already in flight
- `500 Internal Server Error` - Server error
- `503 Service Unavailable` - The image generation backend is unreachable or failed
- `504 Gateway Timeout` - Image generation did not finish within the image server's deadline

---

## Related Documentation

- **Getting Started**: [docs/getting-started.md](getting-started.md)
- **Configuration**: [docs/configuration.md](configuration.md)
- **Security**: [docs/security.md](security.md)
- **MCP Integration**: [docs/mcp-integration.md](mcp-integration.md)
- **Elicitation**: [docs/elicitation.md](elicitation.md)
- **Troubleshooting**: [docs/troubleshooting.md](troubleshooting.md)
