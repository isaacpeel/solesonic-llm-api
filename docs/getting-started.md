# Getting Started

This guide will walk you through setting up and running the Solesonic LLM API for the first time.

## Prerequisites

Before you begin, ensure you have the following installed:

- **Java 25** - The application requires Java 25 or later
- **Docker and Docker Compose** - For running the PostgreSQL database with pgvector
- **An OpenAI-compatible model server** - llama.cpp `llama-server` or equivalent, for chat, ETL, vision, embedding and the two task models
- **Redis** - For streaming chat and caching (required at runtime)
- **Git** - To clone the repository (if applicable)

### Installing Prerequisites

#### Java 25
Download and install Java 25 from [Oracle](https://www.oracle.com/java/technologies/downloads/) or use your preferred JDK distribution.

Verify installation:
```bash
java -version
```

#### Docker
Install Docker Desktop from [docker.com](https://www.docker.com/products/docker-desktop/) or use your platform's package manager.

Verify installation:
```bash
docker --version
docker-compose --version
```

#### An OpenAI-compatible model server

Every LLM call this application makes goes out over the OpenAI chat-completions protocol, so any
server that speaks it will do — llama.cpp's `llama-server` is what this project is developed
against. A `llama-server` process serves one model for its lifetime, so run one per model you need,
or point several of the six configured interactions at the same one while getting started.

Verify a server is reachable and see what it serves:
```bash
curl -s http://localhost:8080/v1/models
```

The six host variables are documented in
[docs/configuration.md](configuration.md#model-server-configuration). Each is a **full base URL
including the `/v1` path**, and all six are required — the application will not start without them.

#### Redis
Install Redis using Docker or your platform's package manager.

For a quick local setup using Docker:
```bash
docker run -d -p 6379:6379 redis:latest
```

Verify it is running:
```bash
redis-cli ping
# Should return: PONG
```

## Initial Setup

### 1. Start the Database

Start the PostgreSQL database with pgvector extension:

```bash
docker compose -f docker/docker-compose-db.yml up -d
```

This command will:
- Create a PostgreSQL container with pgvector extension
- Set up the database on port 5445
- Initialize required extensions (uuid-ossp, vector, hstore)
- Create the application database and user

**Verify the database is running:**
```bash
docker compose -f docker/docker-compose-db.yml ps
```

You should see the postgres service running.

### 2. Configure Environment Variables

Create a `.env` file in the project root directory with the minimum required configuration:

```bash
# Database (required)
DB_URL=jdbc:postgresql://localhost:5445/solesonic-llm-api
POSTGRES_USER=solesonic-llm-api
DB_PASSWORD=docker_pw

# Security (required for production, optional for local development)
ISSUER_URI=https://your-issuer
JWK_SET_URI=https://your-issuer/.well-known/jwks.json

# Application
BOT_NAME=solesonic-llm-api

# CORS (adjust for your frontend)
CORS_ALLOWED_ORIGINS=http://localhost:3000
```

**Important:** The database password must be defined in the `.env` file as shown above.

For a complete list of all available configuration options, see [docs/configuration.md](configuration.md).

### 3. Start the Model Servers

Start an OpenAI-compatible server for each model you need, and point the matching `*_OPENAI_HOST`
variable at it:

```bash
# One llama-server per model. Give the chat and vision servers a context window large enough for
# their prompts — that is a launch flag, not something the application can set per request.
llama-server -m ./models/qwen3.5-9b.gguf      --port 8080 --ctx-size 32768
llama-server -m ./models/mxbai-embed-large.gguf --port 8081 --embeddings
llama-server -m ./models/qwen2.5-vl.gguf      --port 8082 --ctx-size 32768
```

Then in `.env`:

```bash
CHAT_OPENAI_HOST=http://localhost:8080/v1
ETL_OPENAI_HOST=http://localhost:8080/v1
ETL_MODEL=llama3.1:8b
EMBEDDING_OPENAI_HOST=http://localhost:8081/v1
VISION_OPENAI_HOST=http://localhost:8082/v1
VISION_MODEL=vision-model
RAG_TASK_OPENAI_HOST=http://localhost:8080/v1
TOOL_CALL_OPENAI_HOST=http://localhost:8080/v1
```

The model names the application sends are fixed per profile in
`application-local.properties` (`solesonic.llm.chat.model`, `solesonic.llm.embedding.model`,
`solesonic.llm.rag-task.model`, `solesonic.llm.tool-call.model`). A `llama-server` answers with
whichever model it was launched with regardless, so those names mainly label the request and seed a
new user's default preference.

### 4. Build and Run the Application

#### Using Maven (Recommended)

```bash
# Build the application
./mvnw clean verify

# Run with local profile
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```

#### Using an IDE

1. Import the project into your IDE (IntelliJ IDEA, Eclipse, etc.)
2. Set the active profile to `local`
3. Run the main class: `com.solesonic.SolesonicLlmAPI`

## Verification

### 1. Check Application Status

The application should start successfully and be available at:
- **Base URL**: `http://localhost:8080`
- **Context Path**: `http://localhost:8080/{BASE_URI}` (if the `BASE_URI` environment variable is set)

### 2. Health Check

Check if the application is healthy:

```bash
curl http://localhost:8080/actuator/health
```

Expected response:
```json
{
  "status": "UP"
}
```

### 3. Test Database Connection

The application will automatically run Flyway migrations on startup. Check the logs for successful migration messages:

```
INFO  - Flyway Community Edition x.x.x by Redgate
INFO  - Database: jdbc:postgresql://localhost:5445/solesonic-llm-api
INFO  - Successfully applied x migrations to schema "public"
```

### 4. Test LLM Integration

You can test the chat functionality using the API endpoints (see [docs/api.md](api.md) for detailed endpoint documentation).

### 5. (Optional) Verify Streaming and Elicitation

The application supports Server-Sent Events (SSE) streaming and interactive elicitations:

1. Start a streaming chat (replace `USER_ID`):
   ```bash
   curl -N -X POST "http://localhost:8080/streaming/chats/users/USER_ID" \
     -H "Content-Type: application/json" \
     -d '{
       "chatMessage": "Start a session and ask me to confirm a delete",
       "model": "qwen2.5:7b"
     }'
   ```

2. When an `elicitation` event is emitted, the frontend (or your script) should POST the response to:
   `POST /streaming/chats/{chatId}/{elicitationId}/elicitation-response`

See the [Elicitation Guide](elicitation.md) for full details and examples in TypeScript and Python.

## Port Information

The application uses the following ports by default:

| Service | Port | Description |
|---------|------|-------------|
| Application | 8080 | Main application (local profile) |
| Application | 8443 | Main application (prod profile with TLS) |
| PostgreSQL | 5445 | Database with pgvector |
| Redis | 6379 | Streaming and caching |
| Model servers | 8080+ | OpenAI-compatible LLM endpoints (one port per server) |

## Troubleshooting

### Common Issues

#### Port Conflicts
If you encounter port conflicts:

1. **Database port 5445 in use:**
   ```bash
   # Check what's using the port
   lsof -i :5445
   # Stop conflicting services or change the port in docker-compose-db.yml
   ```

2. **Application port 8080 in use:**
   ```bash
   # Use a different port
   ./mvnw spring-boot:run -Dspring-boot.run.profiles=local -Dserver.port=8081
   ```

#### Database Connection Issues

1. **Connection refused:**
   - Verify the database container is running: `docker compose -f docker/docker-compose-db.yml ps`
   - Check the database logs: `docker compose -f docker/docker-compose-db.yml logs postgres`

2. **Authentication failed:**
   - Verify the `.env` file contains the correct database credentials
   - Ensure `DB_PASSWORD` is set correctly

#### Redis Connection Issues

1. **Connection refused:**
   - Verify Redis is running: `redis-cli ping`
   - For local development, the application expects Redis on `localhost:6379`
   - If using Docker: `docker run -d -p 6379:6379 redis:latest`

#### Missing Environment Variables

If you see errors about missing environment variables:

1. Verify your `.env` file is in the project root directory
2. Check that the variable names match exactly (case-sensitive)
3. For security variables (`ISSUER_URI`, `JWK_SET_URI`), these are optional for local development

#### Model Server Connection Issues

1. **A server is not responding:**
   ```bash
   # Every configured *_OPENAI_HOST should answer this
   curl -s http://localhost:8080/v1/models
   ```
   Connection refused means the process is down; a 404 usually means the URL is missing its `/v1`.

2. **Model not found:** an OpenAI-compatible server serves whichever model it was launched with —
   there is nothing to pull. Either launch the server with the configured model or change the
   configured name to match what `/v1/models` reports.

3. **Startup fails on a missing placeholder:** all six `*_OPENAI_HOST` variables are required and
   none has a default. The error names the missing property.

#### Java Version Issues

Ensure you're using Java 25:
```bash
java -version
# Should show version 25.x.x

# If using JAVA_HOME
echo $JAVA_HOME
```

### Getting Help

If you continue to experience issues:

1. Check the application logs for detailed error messages
2. Verify all prerequisites are correctly installed
3. Review the [docs/configuration.md](configuration.md) for configuration details
4. See [docs/troubleshooting.md](troubleshooting.md) for advanced troubleshooting

## Next Steps

Once you have the application running:

1. **Explore the API**: See [docs/api.md](api.md) for endpoint documentation
2. **Configure integrations**: Set up Atlassian or MCP integrations using [docs/configuration.md](configuration.md)
3. **Production deployment**: Review [docs/deployment.md](deployment.md) for production setup
4. **Security setup**: Configure OAuth2/JWT following [docs/security.md](security.md)

For development contributions, see [docs/contributing.md](contributing.md).
