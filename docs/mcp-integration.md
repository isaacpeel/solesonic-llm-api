# MCP Server Integration Guide for the Token Brokers

This document explains how to integrate with the Solesonic LLM API's token brokers from an MCP (Model Context Protocol) server. There are three, built on the same pattern: [Atlassian](#overview) (Jira/Confluence), [Google](#google-token-broker) (Gmail) and [GitHub](#github-token-broker).

## Overview

The Atlassian Token Broker is designed for 3-legged OAuth2 authentication scenarios where a refresh token needs to be kept secure. In these situations, the broker acts as a secure intermediary that stores long-lived refresh tokens and provides short-lived access tokens to MCP servers, allowing them to act on behalf of users without exposing sensitive credentials.

**Why This Architecture?**
- **Security**: Refresh tokens are stored securely in AWS Secrets Manager, never exposed to MCP servers
- **Isolation**: MCP servers only receive short-lived access tokens (typically 1 hour), limiting exposure window
- **User Agency**: Users maintain control over their Atlassian access through the central token broker
- **Automatic Rotation**: The broker handles refresh token rotation transparently

The Atlassian Token Broker provides secure OAuth2 token management for Atlassian services (Jira/Confluence). It handles:

- Token minting and caching
- Refresh token rotation and secure storage
- Access token expiration management
- Per-user concurrency control
- Short-lived token provisioning to MCP servers

## API Endpoints

### Base URL
```
{API_BASE_URL}/broker/atlassian
```

### 1. Mint Token
**Endpoint:** `POST /broker/atlassian/token`

**Description:** Mints a new access token for Atlassian services. Returns cached token if valid, otherwise refreshes using stored refresh token.

**Request:**
```json
{
  "subject_token": "user-uuid-here",
  "audience": "site-id-optional"
}
```

**Response:**
```json
{
  "accessToken": "eyJ0eXAiOiJKV1QiLCJhbGciOiJSUzI1NiIs...",
  "expiresInSeconds": 3600,
  "issuedAt": "2025-09-03T16:55:00Z",
  "userId": "user-uuid-here",
  "siteId": "site-id-optional"
}
```

### 2. Token Exchange
**Endpoint:** `POST /broker/atlassian/token-exchange`

**Description:** Alternative endpoint that performs the same operation as `/token`. Useful for OAuth2 token exchange patterns.

**Request/Response:** Same as `/token` endpoint.

## Request Parameters

### TokenExchange Object
| Field | Type | Required | Description |
|-------|------|----------|-------------|
| `subject_token` | UUID | Yes | The user ID for whom to mint the token |
| `audience` | String | No | The Atlassian site ID (for site-specific tokens) |

### TokenResponse Object
| Field | Type | Description |
|-------|------|-------------|
| `accessToken` | String | The OAuth2 access token for Atlassian APIs |
| `expiresInSeconds` | Integer | Token expiration time in seconds |
| `issuedAt` | ZonedDateTime | When the token was issued (ISO 8601) |
| `userId` | UUID | The user ID the token belongs to |
| `siteId` | String | The Atlassian site ID (if provided) |

## Integration Examples

### Node.js/TypeScript Example

```typescript
interface TokenExchange {
  subject_token: string;
  audience?: string;
}

interface TokenResponse {
  accessToken: string;
  expiresInSeconds: number;
  issuedAt: string;
  userId: string;
  siteId?: string;
}

class AtlassianTokenBroker {
  constructor(private baseUrl: string, private authToken: string) {}

  async mintToken(userId: string, siteId?: string): Promise<TokenResponse> {
    const request: TokenExchange = {
      subject_token: userId,
      ...(siteId && { audience: siteId })
    };

    const response = await fetch(`${this.baseUrl}/broker/atlassian/token`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${this.authToken}`
      },
      body: JSON.stringify(request)
    });

    if (!response.ok) {
      throw new Error(`Token mint failed: ${response.status} ${response.statusText}`);
    }

    return await response.json();
  }

  async refreshToken(userId: string, siteId?: string): Promise<TokenResponse> {
    return this.mintToken(userId, siteId); // Same operation
  }
}

// Usage in MCP server
const tokenBroker = new AtlassianTokenBroker(
  process.env.SOLESONIC_API_URL,
  process.env.SOLESONIC_AUTH_TOKEN
);

// Mint token for user
const token = await tokenBroker.mintToken('user-uuid-123', 'site-abc');
console.log('Access token:', token.accessToken);
```

### Python Example

```python
import requests
from typing import Optional, Dict, Any
from datetime import datetime

class AtlassianTokenBroker:
    def __init__(self, base_url: str, auth_token: str):
        self.base_url = base_url
        self.auth_token = auth_token
    
    def mint_token(self, user_id: str, site_id: Optional[str] = None) -> Dict[str, Any]:
        """Mint an access token for Atlassian services."""
        request_data = {
            "subject_token": user_id
        }
        if site_id:
            request_data["audience"] = site_id
        
        response = requests.post(
            f"{self.base_url}/broker/atlassian/token",
            json=request_data,
            headers={
                "Content-Type": "application/json",
                "Authorization": f"Bearer {self.auth_token}"
            }
        )
        
        response.raise_for_status()
        return response.json()
    
    def is_token_expired(self, token_response: Dict[str, Any]) -> bool:
        """Check if the token is expired or will expire soon (within 5 minutes)."""
        issued_at = datetime.fromisoformat(token_response["issuedAt"].replace('Z', '+00:00'))
        expires_in = token_response["expiresInSeconds"]
        
        # Add 5-minute buffer for token refresh
        expiry_time = issued_at.timestamp() + expires_in - 300
        return datetime.now().timestamp() >= expiry_time

# Usage in MCP server
token_broker = AtlassianTokenBroker(
    base_url=os.getenv("SOLESONIC_API_URL"),
    auth_token=os.getenv("SOLESONIC_AUTH_TOKEN")
)

# Mint token for user
token_response = token_broker.mint_token("user-uuid-123", "site-abc")
access_token = token_response["accessToken"]
```

## Authentication & Security

### API Authentication
- The token broker requires authentication to the Solesonic LLM API
- Use OAuth2 JWT tokens in the `Authorization: Bearer {token}` header
- Ensure your MCP server has proper credentials configured

### Refresh Token Management
- The broker automatically handles refresh token rotation
- Refresh tokens are stored securely in AWS Secrets Manager
- Users must complete initial OAuth2 flow to establish refresh tokens

### Error Handling

Common error responses:

```json
{
  "error": "RECONNECT_REQUIRED",
  "message": "No refresh token found for user {userId}",
  "status": 400
}
```

```json
{
  "error": "ROTATION_TIMEOUT",
  "message": "Rotation timeout for user {userId}",
  "status": 503
}
```

## Best Practices

### Token Caching
- The broker caches access tokens automatically
- Cache duration is based on token expiration
- Multiple requests for the same user return cached tokens when valid

### Concurrency Control
- The broker handles concurrent token requests safely
- Per-user rotation guards prevent race conditions
- Requests may be queued briefly during token refresh

### Error Handling
- Always handle `RECONNECT_REQUIRED` errors by redirecting users to re-authenticate
- Implement retry logic for `503` errors with exponential backoff
- Check token expiration before making Atlassian API calls

### Performance Optimization
- Cache TokenResponse objects in your MCP server
- Check `expiresInSeconds` and `issuedAt` to avoid unnecessary API calls
- Use site-specific tokens when possible by providing `audience` parameter

## Example Integration Flow

1. **User Authentication**: User completes OAuth2 flow with Atlassian
2. **Token Storage**: Refresh tokens stored in Secrets Manager
3. **MCP Request**: MCP server requests token via broker
4. **Token Minting**: Broker returns cached or refreshed access token
5. **API Usage**: MCP server uses access token for Atlassian API calls
6. **Token Refresh**: Broker automatically handles token rotation

---

## Google Token Broker

The same pattern, for Gmail. A user consents once through the API's own OAuth2 flow; the refresh token is encrypted at rest in Postgres (`user_preferences.google_access_token`, using `ENCRYPTION_PASSWORD`/`ENCRYPTION_SALT`) and never leaves the application. MCP servers ask the broker for a short-lived access token instead.

It is deliberately simpler than the Atlassian broker in two ways: Gmail has no multi-site concept, so there is no `audience`/`siteId` anywhere, and there is exactly one endpoint — no `/token-exchange` alias.

### Base URL
```
{API_BASE_URL}/broker/google
```

### Mint Token
**Endpoint:** `POST /broker/google/token`

**Authorization:** the caller's JWT must carry the `token-mint-gmail` role.

**Description:** Returns the stored access token, refreshing it against Google first if it has expired.

**Request:**
```json
{
  "subject_token": "user-uuid-here"
}
```

**Response:**
```json
{
  "accessToken": "ya29.a0AfB_byC...",
  "expiresInSeconds": 3599,
  "issuedAt": "2026-08-11T16:55:00Z",
  "userId": "user-uuid-here"
}
```

### Request Parameters

#### GoogleTokenExchange Object
| Field | Type | Required | Description |
|-------|------|----------|-------------|
| `subject_token` | UUID | Yes | The user ID for whom to mint the token |

#### GoogleTokenResponse Object
| Field | Type | Description |
|-------|------|-------------|
| `accessToken` | String | The OAuth2 access token for Gmail APIs |
| `expiresInSeconds` | Integer | Token lifetime in seconds |
| `issuedAt` | ZonedDateTime | When the token was issued (ISO 8601) |
| `userId` | UUID | The user ID the token belongs to |

### Using the token

```
Authorization: Bearer {accessToken}
```

against `https://gmail.googleapis.com`, for example `GET /gmail/v1/users/me/profile`.

### Error Handling

Two failures matter, and they need opposite responses:

- **`400 RECONNECT_REQUIRED`** — no Google token is stored, or Google answered `invalid_grant` because the grant was revoked or expired. Retrying cannot fix this; the user must be sent through `GET /google/auth/uri` again. Note that while the OAuth consent screen is in Testing mode, Google expires refresh tokens after seven days, so this is a routine occurrence in development, not an edge case.
- **`429 RATE_LIMITED` / `503 UPSTREAM_UNAVAILABLE`** — transient. Retry with exponential backoff.

The body carries a stable `code` alongside a user-safe `message`:

```json
{
  "code": "RECONNECT_REQUIRED",
  "message": "Google access is no longer valid. Reconnect your Google account."
}
```

Branch on the status code or on `code` — never on the message text, which is not a contract. See
[docs/api.md](api.md#google-error-responses) for the full table.

### Best Practices

- Cache the `GoogleTokenResponse` and check `issuedAt` + `expiresInSeconds` before minting again; the broker refreshes only when the stored token has actually expired, but a mint call is still a round trip.
- Request a token per user, not per process. Every read is user-scoped.
- Do not persist the access token beyond its lifetime, and never try to obtain the refresh token — the broker exists so that it stays in one place.

### Example Integration Flow

1. **User Authentication**: user completes the OAuth2 flow via `GET /google/auth/uri` → Google consent → `GET /google/auth/callback`
2. **Token Storage**: the refresh token is encrypted into `user_preferences`
3. **MCP Request**: the MCP server calls `POST /broker/google/token` with the user's id
4. **Token Minting**: the broker returns the stored token, refreshing it first if expired
5. **API Usage**: the MCP server calls Gmail with that access token
6. **Re-consent**: if the grant is revoked, the broker reports it and the user is sent back through step 1

## GitHub Token Broker

`POST /broker/github/token`, with the same request, response and error codes as Google's. What differs:

- **`expiresInSeconds` is the time left**, and is at least 10 minutes: a token closer to its end is refreshed first.
- **A refresh token works once.** The refresh holds the user's `github_connection` row, so requests at the same moment
  cause one refresh. It also ends the old access token, so on a `401` from GitHub ask the broker once more.
- **The `github_*` tools are kept from the chat model and out of the slash commands.** `McpIdentityProvider` and
  `SlashCommandService` each skip them, because each lists the MCP server's tools itself.

## Connection to the MCP Server

`McpConnectionKeeper` lists the MCP server's tools every `solesonic.mcp.heartbeat-interval` (10 seconds). After a restart of
the MCP server that opens the new session and picks up its new tools, so this API doesn't have to be restarted. The API also
starts while the MCP server is down, and has its tools as soon as it answers. A tool call under way when the server stops
fails; it is never repeated, because it may already have done its work.

## Deploy Tools

`woodpecker_start_pipeline` and `woodpecker_get_pipeline_status` start and check Woodpecker deploys.

- **Who gets them:** `PromptService` names them for a user with the role `mcp-deploy-admin`, in a private chat only. They are no
  slash commands, and `McpIdentityProvider.getToolCallbacks()`, which MCP prompt commands use, leaves them out.
- **Listing them:** the MCP server hides them from callers without a role. This API lists tools as its service account
  (`MCP_CLIENT_ID`), which needs the role `mcp-tool-catalog` to see them. That role can't run them.
- **Progress card:** `PipelineRunToolCallback` shows each run a deploy tool answers with as a card in the chat. The card is kept
  up to date with a third tool, `woodpecker_get_run`, which the model is never offered. See [api.md](api.md#deploy-runs).
- **Several deploys:** the model makes one start call with the others in `next`. The MCP server starts each once the one before it
  has succeeded, so nothing depends on this API, which a deploy restarts.
- **Approval:** the start tool asks for it itself, by MCP elicitation, and the UI shows the approval card.

## Image Tools and Reference Images

The API calls the MCP server's single ComfyUI-backed image tool, `generate_image`, on the user's own token, and finds it by name. The server routes each call itself: it classifies the intent (a new image, restyling the photo, editing the person in it), picks the workflow, and rewrites the prompt. So `prompt` carries the user's request in their own words. When the tool declares a `referenceImages` input property, the user's attached images are sent as `[{ "data": "<base64>", "mimeType": "image/png", "description": "..." }]`, at most three of them. The model writes each `description` (what the image shows, and whether a person is the focus); the server uses it only to choose the workflow. The API injects `data` and `mimeType` at the tool-callback boundary, and the model is shown the parameter with only `description` in it. When the model gives no description, the attachment's vision description is used. The server enforces the count each workflow takes and reports a count it cannot route as an `isError` result, which is relayed to the model as text. A tool that does not declare the property is never sent it, and the attachment ids that supplied the images are kept out of the request's `_meta`. See [api.md — Reference Images](api.md#reference-images).

## Environment Configuration

For a complete list of all required environment variables including MCP, Atlassian OAuth2, Google OAuth2, database, security, and CORS configuration, see [docs/configuration.md](configuration.md).

For getting started with the Solesonic LLM API, see [docs/getting-started.md](getting-started.md).

---

## Elicitation with MCP Servers

The Solesonic LLM API supports interactive elicitation flows initiated from MCP tools. This enables MCP servers to pause tool execution, ask the end user for structured input (e.g., confirmation forms), and resume with a well‑typed result.

### Components

- `com.solesonic.mcp.client.elicitation.ElicitationProvider`
  - Annotated with `@McpElicitation`
  - Entry point for MCP `ElicitRequest`
- `com.solesonic.service.chat.events.ElicitationService`
  - Prepares, emits, and awaits elicitation results
  - Bridges the frontend via SSE and collects responses

### Flow

1. MCP tool issues an `ElicitRequest` with metadata containing the `chatId`
2. Provider calls:
   - `prepareElicitation(chatId, name)` → returns `ElicitationHandle { elicitationId, future }`
   - `emitElicitation(chatId, elicitationId, request)` → emits SSE `elicitation` event
   - `awaitResultAsync(chatId, elicitationId)` → waits for frontend submission (with timeout)
3. Frontend submits result to `POST /streaming/chats/{chatId}/{elicitationId}/elicitation-response`
4. Provider returns a `StructuredElicitResult` to the MCP tool with:
   - `action`: `ACCEPT` | `DECLINE` | `CANCEL`
   - `data`: typed object (e.g., `DeleteConfirmation`), plus raw fields map

### Structured Results

The example provider returns `StructuredElicitResult<DeleteConfirmation>` where:

```java
public record DeleteConfirmation(boolean confirmed, String chatId) {}
```

The raw fields submitted by the frontend are also preserved, enabling flexible consumers while keeping a typed surface.

### Timeouts & Cancellation

- Timeout is controlled by `solesonic.elicitation.timeout-seconds` (default 600). On timeout, backend returns `DECLINE` and cleans up state.
- If a user cancels, a `cancel` SSE event is emitted to the active chat stream and the MCP flow completes with `CANCEL`.

### Frontend Considerations

- Always display clear accept/decline/cancel options
- Use the `name` field from the elicitation payload as a stable identifier in the UI
- Submit only the requested fields and an `action` value

For more details including request/response samples and code examples, see the [Elicitation Guide](elicitation.md).