# Troubleshooting Guide

This document provides solutions for common issues you may encounter when setting up, configuring, or running the Solesonic LLM API.

## Database Issues

### Database Connection Problems

#### Connection Refused
```
Could not connect to database: Connection refused
```

**Causes and Solutions:**

1. **Database not running**
   ```bash
   # Check if database container is running
   docker compose -f docker/docker-compose-db.yml ps
   
   # Start database if not running
   docker compose -f docker/docker-compose-db.yml up -d
   ```

2. **Wrong connection details**
   - Verify `SPRING_DATASOURCE_URI` in your `.env` file
   - Default: `jdbc:postgresql://localhost:5445/solesonic-llm-api`
   - Check port 5445 is not blocked by firewall

3. **Port conflict**
   ```bash
   # Check what's using port 5445
   lsof -i :5445
   
   # If needed, change port in docker-compose-db.yml and update SPRING_DATASOURCE_URI
   ```

#### Authentication Failed
```
FATAL: password authentication failed for user "solesonic-llm-api"
```

**Solutions:**
1. Verify `SPRING_DATASOURCE_PASSWORD` matches `DB_PASSWORD` in `.env`
2. Recreate database container if password was changed:
   ```bash
   docker compose -f docker/docker-compose-db.yml down -v
   docker compose -f docker/docker-compose-db.yml up -d
   ```

#### Migration Failures
```
Flyway migration failed: Validation failed
```

**Common Causes:**
1. **Checksum mismatch**: Migration file was modified after being applied
   ```bash
   # Check migration history
   docker exec -it postgres_container psql -U solesonic-llm-api -d solesonic-llm-api -c "SELECT * FROM flyway_schema_history ORDER BY installed_on DESC;"
   ```

2. **Manual database changes**: Schema modified outside of migrations
   - Restore from backup or recreate database
   - Create new migration to align schema

### pgvector Extension Issues

#### Extension Not Available
```
ERROR: extension "vector" is not available
```

**Solutions:**
1. Ensure using pgvector-enabled image:
   ```yaml
   image: pgvector/pgvector:0.8.0-pg17
   ```

2. Verify extension installation in database:
   ```sql
   SELECT * FROM pg_available_extensions WHERE name = 'vector';
   CREATE EXTENSION IF NOT EXISTS vector;
   ```

## Authentication and OAuth Issues

### JWT Token Validation Failures

#### Invalid Token Signature
```
JWT signature validation failed
```

**Solutions:**
1. **Check JWK Set URI**:
   ```bash
   # Test JWK Set accessibility
   curl -v "https://your-issuer/.well-known/jwks.json"
   ```

2. **Verify issuer URI**:
   - Ensure `ISSUER_URI` matches the `iss` claim in your JWT token
   - Check for trailing slashes or typos

3. **Token expiration**:
   - JWT tokens have short lifespans (typically 1 hour)
   - Refresh token if expired

#### Missing or Invalid Claims
```
JWT token missing required claims
```

**Check token payload:**
```bash
# Decode JWT token (without verification)
echo "YOUR_JWT_TOKEN" | cut -d. -f2 | base64 -d | jq .
```

**Required claims:**
- `iss`: Must match `ISSUER_URI`
- `sub`: User identifier
- `exp`: Expiration time (must be in future)
- `aud`: Audience (client ID)

#### User Pool Not Found
```
ResourceNotFoundException: User pool not found
```

**Solutions:**
1. Verify User Pool ID in `ISSUER_URI`
2. Check AWS region in URI matches your user pool region
3. Confirm user pool exists and is active

#### Client ID Mismatch
```
Invalid client credentials
```

**Solutions:**
1. Verify client ID in token matches your application
3. Ensure client has required OAuth flows enabled

## MCP Integration Issues

### MCP Server Connection Problems

#### Token Broker Authentication
```
Unauthorized: Invalid client credentials for MCP
```

**Solutions:**
1. **Verify MCP credentials**:
   ```bash
   # Check environment variables
   echo $MCP_CLIENT_ID
   echo $MCP_CLIENT_SECRET  # Should be set but not echo the value
   ```

2. **Check MCP enabled**:
   ```bash
   echo $MCP_ENABLED  # Should be 'true'
   ```

3. **Test token endpoint**:
   ```bash
   curl -X POST https://your-issuer/oauth2/token \
     -H "Content-Type: application/x-www-form-urlencoded" \
     -d "grant_type=client_credentials&client_id=YOUR_CLIENT_ID" \
     --user "YOUR_CLIENT_ID:YOUR_CLIENT_SECRET"
   ```

#### MCP SSE Connection Issues
```
Failed to establish SSE connection to MCP server
```

**Solutions:**
1. **Check MCP server URL configuration**:
   - Verify `spring.ai.mcp.client.sse.connections.solesonic.url` property
   - Ensure MCP server is running and accessible

2. **Network connectivity**:
   ```bash
   # Test basic connectivity
   curl -v https://your-mcp-server-url/health
   ```

3. **SSL/TLS issues**:
   - Verify SSL certificates if using HTTPS
   - Check for self-signed certificate issues

### Atlassian Token Issues

#### Refresh Token Expired
```
OAuth refresh token has expired
```

**Solutions:**
1. User needs to re-authenticate with Atlassian
2. Check refresh token storage in AWS Secrets Manager
3. Verify token rotation is working properly

#### Atlassian API Rate Limiting
```
Rate limit exceeded for Atlassian API
```

**Solutions:**
1. Implement exponential backoff in client code
2. Monitor API usage patterns
3. Consider using multiple API credentials if available

## Model Server Issues

Six interactions each talk to their own OpenAI-compatible server — chat, ETL, vision, embedding, RAG
task and tool-call — configured by `CHAT_OPENAI_HOST`, `ETL_OPENAI_HOST`, `VISION_OPENAI_HOST`,
`EMBEDDING_OPENAI_HOST`, `RAG_TASK_OPENAI_HOST` and `TOOL_CALL_OPENAI_HOST`. The first question on
any model failure is *which one* — a broken embedding host breaks retrieval while chat keeps
answering, and a broken RAG task host breaks query rewriting while embeddings are fine.

### Connection Problems

#### Service Not Available
```
ConnectException: Connection refused (Connection refused)
```

**Solutions:**
1. **Check the server is up and serving the OpenAI surface**:
   ```bash
   # Every configured host should answer this. Substitute each *_OPENAI_HOST in turn.
   curl -s http://your-host:8080/v1/models
   ```
   A `llama-server` answers with the single model it was launched with. Anything else — connection
   refused, an HTML page, a 404 — means either the process is down or the URL is missing its `/v1`.

2. **Check the URL shape**: every `*_OPENAI_HOST` is a **full base URL including `/v1`**
   (`http://host:port/v1`). A bare hostname or a URL without `/v1` produces a 404 on every call.

3. **Check the server's own logs**. Model-side failures (a model that failed to load, an out-of-memory
   abort, a request larger than the launched context) are visible there and nowhere else — the
   application only sees the resulting HTTP error.

#### Timeout on the first request after an idle period
```
SocketTimeoutException / HttpTimeoutException
```

A cold model load can outlive a default read timeout, which surfaces as a timeout on the first
request rather than a wait. `solesonic.llm.etl.openai.read-timeout` and
`solesonic.llm.vision.openai.read-timeout` (both `5m`) exist for exactly this. There is no
keep-alive setting to raise — idle unloading is a server-side concern, and a `llama-server`-style
process holds its one model for its lifetime anyway.

#### Empty or truncated vision description

The vision model's reasoning and its description share one generation budget, and the server's
context window has to hold the image as well. If descriptions come back empty, the server was
launched with too small a `--ctx-size` — 32k is the working figure. This is a server-launch flag,
not an application setting.

#### Model Not Found
```
model 'qwen2.5:7b' not found
```

An OpenAI-compatible server serves whichever model it was launched with; there is nothing to pull
from the client side. Either launch the server with the model the application is configured for, or
change the configured name to match what the server reports:

```bash
curl -s http://your-host:8080/v1/models
```

The names live in `application-{local,test,prod,prod-nginx}.properties` as
`solesonic.llm.chat.model`, `solesonic.llm.embedding.model`, `solesonic.llm.rag-task.model` and
`solesonic.llm.tool-call.model`, and in `ETL_MODEL` / `VISION_MODEL`.

### Retrieval returns nothing after changing the embedding model

Changing `solesonic.llm.embedding.model` changes the vectors. Existing rows in `vector_store` were
embedded with the old model and no longer sit near new queries, so retrieval quietly returns nothing
useful. The fix is to re-ingest the corpus, not to tune the similarity thresholds.

### Model memory warnings

The model's memory is a Spring AI session per chat (see Model Memory in `docs/security.md`). Three
warnings come from it, and none of them fails a turn:

- **`Dropped N tool message(s) without their counterpart from the prompt for session [...]`**
  (logger `SessionMemoryAdvisor`). A tool call in the session has no result, or a result has no call,
  so it is left out of the prompt. The session log is unchanged. `prepareTurn` answers a call left by
  a cancelled tool turn before it writes anything, so this should be rare. If it repeats for one chat,
  that chat's session can be dropped (delete the chat's row from `ai_session`, and set
  `session_event_id` to null on its `chat_message` rows); the next turn rebuilds the session to the
  window, without earlier tool traffic.
- **`Could not compact session ...; the next turn retries`** (`ConversationSessionService`) or
  **`Compaction failed for session [...]`** (`SessionTurnAdvisor`). The view stays unbounded for one
  turn and the next turn retries. Only the exception type is logged; a database error is the usual
  cause.
- **`Could not copy the history of chat ... into its session: the session kept changing`**. Another
  write moved the session twice while the copy ran. The rows stay unlinked and the next turn copies
  them.

## Application Startup Issues

### Port Already in Use
```
Port 8080 was already in use
```

**Solutions:**
1. **Find process using port**:
   ```bash
   lsof -i :8080
   kill -9 <PID>
   ```

2. **Use different port**:
   ```bash
   ./mvnw spring-boot:run -Dserver.port=8081
   ```

3. **Check for other instances**:
   - Ensure no other instances of the application are running
   - Check for zombie processes

### Memory Issues

#### Out of Memory Errors
```
java.lang.OutOfMemoryError: Java heap space
```

**Solutions:**
1. **Increase heap size**:
   ```bash
   export JAVA_OPTS="-Xmx4g -Xms2g"
   ./mvnw spring-boot:run
   ```

2. **Check system memory**:
   ```bash
   free -h  # Linux/Mac
   # Ensure sufficient system memory available
   ```

3. **Monitor memory usage**:
   - Use JVM monitoring tools
   - Check for memory leaks in long-running processes

### Configuration Issues

#### Missing Environment Variables
```
Environment variable 'SPRING_DATASOURCE_URI' is not set
```

**Solutions:**
1. **Check .env file**:
   ```bash
   # Verify .env file exists in project root
   ls -la .env
   
   # Check file contents (be careful with secrets)
   grep SPRING_DATASOURCE_URI .env
   ```

2. **Environment loading**:
   - Ensure `.env` file is in the correct location (project root)
   - Verify file permissions allow reading
   - Check for typos in variable names (case-sensitive)

3. **Profile-specific issues**:
   ```bash
   # Specify profile explicitly
   ./mvnw spring-boot:run -Dspring.profiles.active=local
   ```

### Push Notifications Not Arriving

1. **`GET /push/vapid-public-key` answers `503`**: `PUSH_ENABLED` is `false`.
2. **Send a test push** (`POST /users/{userId}/push-subscriptions/{subscriptionId}/test`, or the UI's
   test button):
   - `204` — the push service accepted it, so the problem is on the device (below).
   - `410` — the subscription is dead and has been deleted; subscribe again from the browser.
   - `502` — look for `Test push to subscription <id>` in the application log for the status Google answered.
3. **On the phone:**
   - **Chrome was force-stopped.** Android delivers nothing to a force-stopped app until it is opened again.
   - **Notification permission.** Check both Android's permission for Chrome (Settings › Apps › Chrome ›
     Notifications) and the site's own permission in Chrome.
   - **OEM battery restrictions.** Samsung's "Sleeping apps"/"Deep sleeping apps", Xiaomi's battery saver
     and similar hold pushes back. Set Chrome's battery usage to **Unrestricted**.
   - **No Google Play Services** (de-Googled ROMs, some Huawei devices): Chrome's push service is FCM,
     and nothing arrives without it.
   - **A VAPID key rotation** that the browser has not re-subscribed after yet.
4. **Nothing arrives while the chat is open.** That is by design: a push is sent only when no client is
   reading the chat. The server learns a client left only when a write to it fails — up to
   `redis.stream.keepalive-seconds` (15s) — and the UI releases its stream about 5s after the page is
   hidden, so a turn that ends within roughly 20s of leaving may not be pushed.
5. **Read the log.** Each send logs `Push <event> to subscription <id> answered <status> on attempt <n>`.
   `403`/`404`/`410` delete the row; `5xx` and unreachable are retried and then counted against
   `PUSH_MAX_FAILURES`; any other `4xx` is logged at ERROR, not retried, and counted.

## Performance Issues

### Slow API Response Times

#### Database Performance
```
Long query execution times
```

**Solutions:**
1. **Check database connections**:
   ```sql
   SELECT * FROM pg_stat_activity WHERE state = 'active';
   ```

2. **Analyze slow queries**:
   ```sql
   SELECT query, mean_time, calls FROM pg_stat_statements ORDER BY mean_time DESC LIMIT 10;
   ```

3. **Vector search optimization**:
   - Ensure proper indexes on vector columns
   - Consider adjusting vector search parameters

#### LLM Response Times
```
Slow responses from a model server
```

**Solutions:**
1. **Check system resources**:
   ```bash
   htop  # Monitor CPU/memory usage
   ```

2. **Model optimization**:
   - Use smaller models for faster responses
   - Consider GPU acceleration if available

3. **Concurrent requests**:
   - Monitor concurrent LLM requests
   - Implement request queuing if needed

## Logging and Debugging

### Enable Debug Logging

**Application logs**:
```bash
# Set environment variable
export LOGGING_LEVEL_COM_SOLESONIC=DEBUG

# Or in .env file
LOGGING_LEVEL_COM_SOLESONIC=DEBUG
```

**Database query logging**:
```bash
# Add to .env file
LOGGING_LEVEL_ORG_HIBERNATE_SQL=DEBUG
LOGGING_LEVEL_ORG_HIBERNATE_TYPE_DESCRIPTOR_SQL=TRACE
```

**HTTP request logging**:
```bash
LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_WEB=DEBUG
```

### Log Locations

**Application logs**:
- Console output during development
- Check IDE console or terminal where application is running

**Database logs**:
```bash
# Docker container logs
docker compose -f docker/docker-compose-db.yml logs postgres

# Follow logs in real-time
docker compose -f docker/docker-compose-db.yml logs -f postgres
```

### Health Checks

**Application health**:
```bash
curl http://localhost:8080/actuator/health
```

**Database connectivity**:
```bash
curl http://localhost:8080/actuator/health/db
```

**Disk space**:
```bash
curl http://localhost:8080/actuator/health/diskSpace
```

## Environment-Specific Issues

### Local Development

**Common local issues**:
1. **Docker not running**: Start Docker Desktop
2. **Port conflicts**: Use different ports for development
3. **SSL certificate issues**: Use HTTP for local development
4. **CORS issues**: Configure `CORS_ALLOWED_ORIGINS` appropriately

### Production Deployment

**Common production issues**:
1. **SSL certificate problems**: Verify certificate validity and configuration
2. **Network connectivity**: Check security groups, firewalls
3. **Resource limits**: Monitor CPU, memory, disk usage
4. **Secret management**: Verify all secrets are properly configured

## Getting Additional Help

### Log Collection

When reporting issues, include:
1. **Application logs** (with relevant stack traces)
2. **Environment variables** (redact sensitive values)
3. **System information** (OS, Java version, Docker version)
4. **Steps to reproduce** the issue

### Useful Commands

**System information**:
```bash
# Java version
java -version

# Docker information
docker version
docker system info

# System resources
free -h  # Memory
df -h    # Disk space
```

**Application information**:
```bash
# Application info endpoint
curl http://localhost:8080/actuator/info

# Environment endpoint (if enabled)
curl http://localhost:8080/actuator/env
```

## Related Documentation

- **Getting Started**: [docs/getting-started.md](getting-started.md) - Initial setup and configuration
- **Configuration**: [docs/configuration.md](configuration.md) - Environment variables and settings
- **Security**: [docs/security.md](security.md) - Authentication and security troubleshooting
- **Deployment**: [docs/deployment.md](deployment.md) - Production deployment issues
- **Database**: [docs/database.md](database.md) - Database setup and schema management