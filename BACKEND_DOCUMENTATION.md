# Klaro Backend — Complete Technical & API Documentation

> **Version**: 1.0.0  
> **Framework**: Spring Boot 3.3.3 (Java 21)  
> **Database**: PostgreSQL with `pgvector` extension  
> **Architecture Mode**: Single-Tenant Collaborative (Groups & Projects)  
> **Status**: Active Implementation  

---

## 1. Overview & Technology Stack

**Klaro** is a collaborative project and issue management platform featuring an intelligent **Retrieval-Augmented Generation (RAG)** document analysis and question-answering system. The backend is built as a modular Spring Boot RESTful service.

> [!NOTE]
> **Architecture Clarifications**:
> - **Tenancy Model**: The active architecture is **Single-Tenant / Collaborative Groups**. Users collaborate via **Groups**, **Projects**, and **Issues**. (Organization/Multi-tenant scaffolding is disabled).
> - **Async / Event Model**: **Kafka is disabled**. Document processing and AI indexing run asynchronously via Spring `@Async` threads, and notifications are written directly to PostgreSQL.

### Technology Matrix

| Category | Technology / Library | Version / Details |
| :--- | :--- | :--- |
| **Language & Runtime** | Java OpenJDK | 21 (Toolchain configured) |
| **Framework** | Spring Boot | 3.3.3 (`spring-boot-starter-web`, `spring-boot-starter-data-jpa`, `spring-boot-starter-security`) |
| **Build Tool** | Gradle | Gradle Wrapper with `application` and `flyway` plugins |
| **Security & Auth** | Spring Security, JJWT | `jjwt-api:0.11.5`, BCrypt password hashing, Stateless JWT + DB-persisted Refresh Tokens |
| **Persistence / ORM** | Spring Data JPA / Hibernate | PostgreSQL Dialect, HikariCP Connection Pool |
| **Database & Vectors** | PostgreSQL + `pgvector` | Supabase pooled instance, 768-dimensional embeddings for ANN search |
| **Database Migrations**| Flyway Database Migrations | 28 incremental migration scripts (`V1` to `V28`) |
| **Document Processing**| Apache PDFBox | `pdfbox:3.0.2` for page-aware textual extraction |
| **Cloud Storage** | Cloudinary | `cloudinary-http44:1.39.0` for secure file uploads |
| **AI LLM Provider** | Groq API (OpenAI-compatible) | `meta-llama/llama-4-scout-17b-16e-instruct` |
| **Embedding Engine** | Hugging Face Inference API | `mixedbread-ai/mxbai-embed-large-v1` (768-dim embeddings) |
| **HTTP Client** | OkHttp3 | `okhttp:4.9.3` with timeouts |
| **Code Quality & Logs** | Lombok, SpotBugs, Log4j2 | Slf4j / Log4j2 logging, FindSecBugs static analysis |

---

## 2. System Architecture & Component Flow

```
                          ┌────────────────────────────────┐
                          │   Frontend Clients / Next.js   │
                          └───────────────┬────────────────┘
                                          │ HTTP / JSON (Bearer JWT)
                                          ▼
┌───────────────────────────────────────────────────────────────────────────────────┐
│                               Spring Security Filter Chain                        │
│             [CorsFilter] ➔ [JwtAuthenticationFilter] ➔ [SecurityFilterChain]      │
└─────────────────────────────────────────┬─────────────────────────────────────────┘
                                          │ Authenticated Principal (User Details)
                                          ▼
┌───────────────────────────────────────────────────────────────────────────────────┐
│                                 REST Controllers                                  │
│  AuthController, ProjectController, GroupController, IssueController,             │
│  CommentController, DocumentController, AIController, NotificationController,     │
│  AnalyticsController, AdminController, UserController, HealthController           │
└─────────────────────────────────────────┬─────────────────────────────────────────┘
                                          │ DTOs & Business Logic
                                          ▼
┌───────────────────────────────────────────────────────────────────────────────────┐
│                                  Service Layer                                    │
│  AuthService, RefreshTokenService, ProjectService, GroupService, IssueService,    │
│  CommentService, NotificationService, AnalyticsService, DocumentService,          │
│  RAGService, EmbeddingService, OpenRouterAiService (Groq), PDFExtractionService,  │
│  CloudinaryService                                                                │
└──────────────┬──────────────────────────┬──────────────────────────┬──────────────┘
               │                          │                          │
               ▼                          ▼                          ▼
      ┌────────────────┐         ┌─────────────────┐        ┌──────────────────┐
      │ Spring Data JPA│         │ Cloud Providers │        │    AI Services   │
      │  Repositories  │         │   (Cloudinary)  │        │ (Groq / Hugging) │
      └────────┬───────┘         └─────────────────┘        └──────────────────┘
               │
               ▼
┌───────────────────────────────────────────────────────────────────────────────────┐
│                        PostgreSQL Database (Supabase)                             │
│      Relational Tables + pgvector (`document_chunks.embedding_vector`)            │
└───────────────────────────────────────────────────────────────────────────────────┘
```

---

## 3. Database Schema & Flyway Migrations

The database schema is managed through **28 Flyway migration scripts** located in `src/main/resources/migration`:

### Migration History

| Version | Migration Script Name | Description |
| :--- | :--- | :--- |
| `V1` | `V1__Create_users_table.sql` | `users` table (email, password, full_name, role) |
| `V2` | `V2__Create_groups_table.sql` | `groups` table with owner foreign key |
| `V3` | `V3__Create_group_members_table.sql` | Many-to-many `group_members` join table |
| `V4` | `V4__Create_projects_table.sql` | `projects` table (name, description, created_by, group_id) |
| `V5` | `V5__Create_issue_table.sql` | `issues` table (status, priority, type, project_id, assigned_to) |
| `V6` | `V6__Create_comment_table.sql` | `comments` table on issues |
| `V7` | `V7__Create_notification_table.sql` | `notifications` table (recipient, message, is_read) |
| `V8` | `V8__Create_refresh_token_table.sql` | `refresh_tokens` table for JWT session refreshing |
| `V9` | `V9__Insert_sample_data.sql` | Seed initial data |
| `V10` | `V10__Create_admin_user.sql` | Default administrative account setup |
| `V11` | `V11__Create_Documents_messages.sql` | `documents` and `chat_messages` tables |
| `V12` | `V12__Create_project_files_table.sql` | Project attachment linking |
| `V13` | `V13__Fix_chat_messages_schema.sql` | Chat sender and metadata columns |
| `V14` | `V14__Fix_documents_column_name.sql` | File URL / naming normalizations |
| `V15` | `V15__Add_performance_indexes.sql` | Performance indexes on issues, groups, and users |
| `V16` | `V16__Create_organizations_table.sql` | Legacy organizations table |
| `V17` | `V17__Create_memberships_table.sql` | Legacy memberships table |
| `V18` | `V18__Add_organization_id_to_tables.sql` | Added organization columns |
| `V19` | `V19__Add_project_to_documents.sql` | Attach uploaded documents directly to projects |
| `V20` | `V20__FixChatTable.sql` | Chat schema synchronization |
| `V21` | `V21__Create_document_chunks_table.sql` | `document_chunks` table for RAG indexing |
| `V22` | `V22__Make_organization_id_nullable.sql` | Made organization_id nullable (unblocking group model) |
| `V23` | `V23__Re_enable_organization_scope.sql` | Scope adjustments |
| `V24` | `V24__Remove_organization_requirements.sql`| Decoupled organization requirements for active app flow |
| `V25` | `V25__Add_processing_status.sql` | Document processing status (`PROCESSING`, `COMPLETED`, `FAILED`) |
| `V26` | `V26__Fix_existing_document_status.sql` | Backfilled document statuses |
| `V27` | `V27__Add_pgvector_extension.sql` | Enabled PostgreSQL `vector` extension |
| `V28` | `V28__Upgrade_vector_dimensions.sql` | Upgraded vector dimension to 768 (`vector(768)`) with IVFFlat index |

---

### Core Active Data Entities

#### 1. `User` (`users`)
- `id` (Long, PK)
- `email` (String, Unique, Not Null)
- `password` (String, Encrypted with BCrypt)
- `fullName` (String, Not Null)
- `role` (Enum: `ROLE_ADMIN`, `ROLE_USER`)
- **Relations**: Owns Groups, is member of Groups, creates Projects/Issues/Documents/Comments, owns RefreshTokens.

#### 2. `Group` (`groups`)
- `id` (Long, PK)
- `name` (String, Unique, Not Null)
- `description` (String)
- `owner_id` (FK -> `users.id`)
- `inviteCode` (String, Unique, 10-character alphanumeric secure random)
- `createdAt`, `updatedAt` (Timestamp)
- **Relations**: Many-to-Many with `User` via `group_members`, One-to-Many with `Project`.

#### 3. `Project` (`projects`)
- `id` (Long, PK)
- `name` (String, Not Null)
- `description` (String)
- `created_by` (FK -> `users.id`)
- `group_id` (FK -> `groups.id`, Optional)
- `createdAt` (Timestamp)
- **Relations**: Has many `Issue`, `Document`.

#### 4. `Issue` (`issues`)
- `id` (Long, PK)
- `title` (String, Not Null)
- `description` (String)
- `status` (Enum: `TO_DO`, `IN_PROGRESS`, `DONE`)
- `priority` (Enum: `LOW`, `MEDIUM`, `HIGH`)
- `type` (Enum: `BUG`, `FEATURE`, `TASK`)
- `project_id` (FK -> `projects.id`)
- `created_by` (FK -> `users.id`)
- `assigned_to` (FK -> `users.id`, Optional)
- `createdAt`, `updatedAt` (Timestamp)
- **Relations**: Has many `Comment`.

#### 5. `Comment` (`comments`)
- `id` (Long, PK)
- `content` (String, Not Null)
- `issue_id` (FK -> `issues.id`)
- `author_id` (FK -> `users.id`)
- `createdAt` (Timestamp)

#### 6. `Document` (`documents`)
- `id` (Long, PK)
- `fileName` (String)
- `fileUrl` (String — Cloudinary Secure URL)
- `publicId` (String — Cloudinary Public ID)
- `fileSize` (Long)
- `pageCount` (int)
- `extractedText` (Text — Full text extracted via PDFBox)
- `aiSummary` (Text — High-quality LLM-generated document overview)
- `processingStatus` (String: `PROCESSING`, `COMPLETED`, `FAILED`)
- `uploaded_by` (FK -> `users.id`)
- `project_id` (FK -> `projects.id`, Optional)
- `uploadedAt` (Timestamp)
- **Relations**: Has many `DocumentChunk`, `ChatMessage`.

#### 7. `DocumentChunk` (`document_chunks`)
- `id` (Long, PK)
- `document_id` (FK -> `documents.id`)
- `chunkIndex` (int)
- `chunkText` (Text — With prepended metadata headers `[Document: X, Pages: Y-Z]`)
- `embedding` (Text — JSON serialized float array for fallback)
- `embedding_vector` (Native `vector(768)` for pgvector cosine indexing)

#### 8. `ChatMessage` (`chat_messages`)
- `id` (Long, PK)
- `document_id` (FK -> `documents.id`)
- `role` (String: `"user"` or `"assistant"`)
- `senderEmail` (String)
- `senderName` (String)
- `content` (Text)
- `createdAt` (Timestamp)

#### 9. `Notification` (`notifications`)
- `id` (Long, PK)
- `recipient` (String email)
- `message` (String)
- `read` (boolean, Default `false`)
- `createdAt` (Timestamp)

#### 10. `RefreshToken` (`refresh_tokens`)
- `id` (Long, PK)
- `token` (String, Unique UUID)
- `user_id` (FK -> `users.id`)
- `expiryDate` (Instant)

---

## 4. Security & Authentication Architecture

1. **Stateless JWT Tokens**:
   - Encoded with HMAC-SHA512 using `jwt.secret`.
   - Claims include `sub` (email), `fullName`, `role`, and expiration (24 hours).
2. **Refresh Tokens**:
   - Stored in database with 7-day expiration.
   - Rotated on refresh requests to protect against replay attacks.
3. **Password Security**:
   - `BCryptPasswordEncoder` for secure one-way hashing.
4. **Security Filter Pipeline**:
   - `CorsConfigurationSource`: Configured for `localhost:3000`, `localhost:3001`, `localhost:8080`, and Ngrok tunnels. Allows all HTTP methods (`GET, POST, PUT, PATCH, DELETE, OPTIONS`).
   - `JwtAuthenticationFilter`: Parses `Authorization: Bearer <token>`, validates signature & expiry, sets authenticated user in `SecurityContextHolder`.

---

## 5. Complete REST API Reference

All protected endpoints require the HTTP header:
```http
Authorization: Bearer <JWT_ACCESS_TOKEN>
```

---

### 5.1. Authentication (`/auth`)

| Method | Endpoint | Auth | Request Body / Params | Description |
| :--- | :--- | :--- | :--- | :--- |
| `POST` | `/auth/signup` | Public | `SignupRequest` (`fullName`, `email`, `password`, `confirmPassword`) | Register a new user (`ROLE_USER` by default). |
| `POST` | `/auth/signin` | Public | `SigninRequest` (`email`, `password`) | Authenticate user, returns `accessToken`, `refreshToken`, and token type. |
| `POST` | `/auth/refresh` | Public | `RefreshTokenRequest` (`refreshToken`) | Exchange valid refresh token for new access and refresh tokens. |
| `POST` | `/auth/logout` | Bearer | Header only | Invalidates and removes the user's refresh token from database. |
| `GET` | `/auth/user` | Bearer | Header only | Returns user details extracted from JWT: `id`, `email`, `fullName`, `role`. |

---

### 5.2. Groups & Collaboration (`/groups`)

| Method | Endpoint | Auth | Description |
| :--- | :--- | :--- | :--- |
| `POST` | `/groups` | Bearer | Create a new group (`name`, `description`, optional `memberEmails`). Automatically generates unique 10-character join code. |
| `GET` | `/groups` | Bearer | Get all groups owned by or joined by the current user. |
| `GET` | `/groups/all` | Bearer (Admin) | List every group in the system. |
| `GET` | `/groups/{groupId}` | Bearer (Member/Admin)| Get detailed information for a specific group. |
| `GET` | `/groups/search?query=...` | Bearer | Search accessible groups by name or description. |
| `POST` | `/groups/{groupId}/members?memberEmail=...`| Bearer (Owner/Admin)| Add a single member to the group. |
| `POST` | `/groups/{groupId}/members/batch` | Bearer (Owner/Admin)| Add a list of member emails in a single batch request. |
| `GET` | `/groups/{groupId}/members` | Bearer (Member/Admin)| Get list of all member profiles in the group. |
| `GET` | `/groups/{groupId}/member-emails` | Bearer (Member/Admin)| Optimized query returning only email strings of group members. |
| `GET` | `/groups/{groupId}/invite-code` | Bearer (Owner/Admin)| Retrieve the group's unique 10-character alphanumeric join code. |
| `POST` | `/groups/{groupId}/regenerate-invite-code` | Bearer (Owner/Admin)| Invalidate old code and generate a new random 10-character code. |
| `POST` | `/groups/join-by-code` | Bearer | Join any group instantly by submitting `{"inviteCode": "..."}`. |
| `DELETE`| `/groups/{groupId}/members?memberEmail=...`| Bearer (Owner/Admin)| Remove a member from the group. |
| `DELETE`| `/groups/{groupId}` | Bearer (Owner/Admin)| Delete the group entirely. |

---

### 5.3. Projects (`/projects`)

| Method | Endpoint | Auth | Description |
| :--- | :--- | :--- | :--- |
| `POST` | `/projects` | Bearer | Create a new project (`name`, `description`, optional `groupId`). |
| `GET` | `/projects` | Bearer | Get user's projects (created by user or available via user's groups). |
| `GET` | `/projects/all` | Bearer (Admin) | List all projects across the platform. |
| `GET` | `/projects/groups/{groupId}/projects`| Bearer (Member/Admin)| List all projects assigned to a specific group. |

---

### 5.4. Issues & Tasks (`/api/issues`)

| Method | Endpoint | Auth | Description |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/issues` | Bearer | Create an issue (`title`, `description`, `status`, `priority`, `type`, `projectId`, optional `assigneeId`). |
| `GET` | `/api/issues/projects/{projectId}/issues`| Bearer | Get all issues belonging to a project. |
| `GET` | `/api/issues/issues?status=...` | Bearer | Get issues optionally filtered by status (`TO_DO`, `IN_PROGRESS`, `DONE`). |
| `GET` | `/api/issues/issues/assigned-to/me` | Bearer | Get all issues currently assigned to the authenticated user. |
| `GET` | `/api/issues/search` | Bearer | Filter issues by combinations of `status`, `priority`, `type`, `projectId`, `assigneeId`. |
| `PATCH`| `/api/issues/{issueId}/status` | Bearer | Update issue status (`TO_DO`, `IN_PROGRESS`, `DONE`). Triggers notification to assignee. |
| `PATCH`| `/api/issues/{issueId}/priority` | Bearer | Update issue priority (`LOW`, `MEDIUM`, `HIGH`). Triggers notification to assignee. |
| `GET` | `/api/issues/{issueId}/ai-recommendation`| Bearer | AI analysis of the issue: resolution strategy, complexity rating, and risks. |
| `DELETE`| `/api/issues/{issueId}/delete` | Bearer | Delete an issue and cascade delete its comments. |

---

### 5.5. Comments (`/comments`)

| Method | Endpoint | Auth | Description |
| :--- | :--- | :--- | :--- |
| `POST` | `/comments/issue/{issueId}` | Bearer | Add a comment to an issue (`content`). |
| `GET` | `/comments/issue/{issueId}` | Bearer | Get all comments on an issue sorted chronologically. |

---

### 5.6. Document Management & RAG AI Chat (`/documents`)

| Method | Endpoint | Auth | Description |
| :--- | :--- | :--- | :--- |
| `POST` | `/documents/upload` | Bearer | Multipart upload (`file`, `projectId`). Uploads PDF to Cloudinary, extracts text with PDFBox, initializes background RAG embedding & AI summary generation. Returns `PROCESSING` status immediately. |
| `POST` | `/documents/{documentId}/reprocess` | Bearer | Re-indexes RAG chunks and recalculates embeddings asynchronously. Useful after failure or tuning. |
| `GET` | `/documents/{documentId}/status` | Bearer | Poll processing status (`PROCESSING`, `COMPLETED`, `FAILED`). |
| `GET` | `/documents/project/{projectId}` | Bearer | List all uploaded documents for a given project. |
| `GET` | `/documents` | Bearer | List all documents uploaded by the authenticated user. |
| `GET` | `/documents/{documentId}` | Bearer | Get document metadata, Cloudinary URL, and AI summary. |
| `DELETE`| `/documents/{documentId}` | Bearer (Uploader) | Deletes document, chunks, chat history, and removes the asset from Cloudinary. |
| `POST` | `/documents/{documentId}/chat` | Bearer | Chat with document (`{"message": "...", "aiMode": true/false}`). In AI mode, executes Hybrid RAG vector search, compiles context, and queries Groq LLM. |
| `GET` | `/documents/{documentId}/chat/history` | Bearer | Retrieve full collaborative chat and Q&A history for a document. |
| `GET` | `/documents/test-embedding` | Public | Diagnostics endpoint: tests Hugging Face API connection, returns 768-dim vector sample. |
| `GET` | `/documents/{documentId}/eval` | Bearer | Executes automated RAG evaluation suite against the document (tests page accuracy and keyword recall). |

---

### 5.7. AI & Analytics

| Method | Endpoint | Auth | Description |
| :--- | :--- | :--- | :--- |
| `POST` | `/ai/generate` | Public | Direct prompt generation with Groq AI LLM (`AIRequest` -> `AIResponse`). |
| `GET` | `/api/analytics/dashboard` | Bearer | Dashboard analytics: total counts, issues by status, issues by priority, and issues by type. |
| `GET` | `/admin/stats` | Bearer (Admin) | Administrative system metrics overview. |

---

### 5.8. Notifications & Users

| Method | Endpoint | Auth | Description |
| :--- | :--- | :--- | :--- |
| `GET` | `/notifications/username` | Bearer | Get all notifications for the authenticated user (sorted newest first). |
| `GET` | `/notifications/unread-count` | Bearer | Get integer count of unread notifications. |
| `POST` | `/notifications/{id}/read` | Bearer | Mark a notification as read (`is_read = true`). |
| `GET` | `/users/available?groupId=...` | Bearer | List users available to be invited or assigned, filtered by shared groups or excluded from specified group. |
| `GET` | `/admin/users` | Bearer (Admin) | List all registered users in the database. |
| `GET` | `/health` | Public | Healthcheck endpoint returning `"UP"`. |

---

## 6. Advanced RAG Pipeline Deep Dive

The backend implements an enterprise-grade, multi-stage RAG (Retrieval-Augmented Generation) pipeline designed for high accuracy and context preservation.

```
 [Uploaded PDF]
       │
       ▼ (Apache PDFBox)
 [Page-Aware Text Extraction] ──> Extracts text with [Page X] headers
       │
       ▼ (RAGService.chunkText)
 [Block-Aware Sliding Window Chunking] (1200 chars / 200 char overlap)
       │
       ▼ (EmbeddingService.getEmbeddingsBatch)
 [Hugging Face 768-dim Vectors] (mixedbread-ai/mxbai-embed-large-v1)
       │
       ▼ (Native JDBC Batch Insert)
 [PostgreSQL pgvector Table] (`document_chunks` with IVFFlat Index)
```

### Retrieval Workflow for Queries
1. **Short-Document Pass-Through**: If the extracted text is under 60,000 characters (~15 pages), the system passes the full document for 100% complete coverage.
2. **Intent Classification (`detectIntent`)**: Categorizes queries into:
   - `FACT_LOOKUP` (Top K = 10, strict similarity threshold)
   - `EXHAUSTIVE_EXTRACTION` (Top K = 50, prioritizes tables, specs, frequencies)
   - `SUMMARY` (Top K = 50, broad conceptual capture)
   - `FLASHCARD_GENERATION` (Top K = 50, Q&A extraction)
   - `MCQ_GENERATION` (Top K = 50, option/answer key detection)
   - `COMPARISON` (Top K = 50, multi-entity retrieval)
3. **Hybrid Search**: Runs **Vector ANN search** (pgvector cosine `<=>`) and **Sparse Keyword search** in parallel.
4. **Reciprocal Rank Fusion (RRF)**: Merges dense vector and sparse keyword candidate rankings using $RRF_{score} = \sum \frac{1}{60 + rank}$.
5. **Heuristic Reranking**: Boosts bigram phrase matches, keyword density, and intent-specific indicators (units like `GHz`, `MHz`, markdown table pipes `|`).
6. **Context Expansion & Neighbor Merging**: Fetches preceding and succeeding adjacent chunks (`idx - 1`, `idx + 1`) and merges contiguous chunks into unified context blocks with source page citations (`[Context Block 1 - Document: X, Pages 4-5]`).
7. **Intent-Specific System Prompting**: Custom LLM system instructions tailored to the query intent for structured Markdown output with exact page citations.

---

## 7. Configuration Reference (`application.properties`)

Key properties used across the application:

```properties
# Database Configuration (PostgreSQL + Supabase Pooler)
spring.datasource.url=${SPRING_DATASOURCE_URL:jdbc:postgresql://...}
spring.datasource.username=${SPRING_DATASOURCE_USERNAME:...}
spring.datasource.password=${SPRING_DATASOURCE_PASSWORD:...}
spring.datasource.driver-class-name=org.postgresql.Driver
spring.datasource.hikari.maximum-pool-size=10
spring.datasource.hikari.minimum-idle=2

# JPA & Hibernate
spring.jpa.hibernate.ddl-auto=validate
spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.PostgreSQLDialect

# Flyway Migrations
spring.flyway.enabled=true
spring.flyway.baseline-on-migrate=true
spring.flyway.baseline-version=0
spring.flyway.locations=classpath:migration

# Multipart File Limits
spring.servlet.multipart.max-file-size=20MB
spring.servlet.multipart.max-request-size=25MB

# Server Port
server.port=8081

# JWT Secret (512-bit Base64 Key)
jwt.secret=bXlTZWNyZXRLZXlGb3JKV1RUb2tlblNob3VsZEJlQXRMZWFzdDUxMkJpdHNMb25nRm9yU2VjdXJpdHlQdXJwb3NlcyEhISE=

# AI & Embedding Providers
groq.api.key=gsk_...
ai.max-tokens=4096
huggingface.api.key=hf_...

# Cloudinary Storage
cloudinary.cloud-name=dz11d1wjd
cloudinary.api-key=267219372683447
cloudinary.api-secret=i9tYwHFMmRIvqOOe8qLBrLzEeC0

# CORS Allowed Origins
cors.allowed.origins=http://localhost:3000,http://localhost:3001,http://127.0.0.1:5501
```

---

## 8. Build, Execution & Deployment

### Running Locally
```bash
# Navigate to backend root
cd Klaro

# Run Flyway database migrations
./gradlew flywayMigrate

# Start the Spring Boot application (Default port: 8081)
./gradlew bootRun
# OR
./gradlew run
```

### Building Production JAR
```bash
./gradlew clean build -x test
# Output artifact: build/libs/Klaro-1.0-SNAPSHOT.jar
```

### Docker Deployment
The project includes a multi-stage `Dockerfile`:
```dockerfile
FROM gradle:8.5-jdk21 AS build
COPY --chown=gradle:gradle . /home/gradle/src
WORKDIR /home/gradle/src
RUN gradle build --no-daemon -x test

FROM openjdk:21-slim
EXPOSE 8081
COPY --from=build /home/gradle/src/build/libs/*.jar app.jar
ENTRYPOINT ["java", "-jar", "/app.jar"]
```
Build and run with:
```bash
docker build -t klaro-backend .
docker run -p 8081:8081 --env-file .env klaro-backend
```
