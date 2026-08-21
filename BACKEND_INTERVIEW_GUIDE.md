# Klaro Backend — Engineering Deep Dive & Interview Guide

> **Target Role**: Senior / Full-Stack / Backend Java Engineer  
> **Project**: Klaro (Collaborative Project Management & Document Intelligence Platform)  
> **Stack**: Java 21, Spring Boot 3.3.3, PostgreSQL (`pgvector`), Groq LLM, HuggingFace Embeddings, Cloudinary, Flyway  

---

# Table of Contents
1. [Architectural & Design Trade-Off Questions](#1-architectural--design-trade-off-questions)
   - [Q1: Why haven't you used WebSockets for Chat / Notifications?](#q1-why-havent-you-used-websockets-for-chat--notifications)
   - [Q2: Why is Kafka disabled, and how do you handle asynchronous processing?](#q2-why-is-kafka-disabled-and-how-do-you-handle-asynchronous-processing)
   - [Q3: Why PostgreSQL + pgvector instead of a dedicated Vector DB like Pinecone/Milvus?](#q3-why-postgresql--pgvector-instead-of-a-dedicated-vector-db-like-pineconemilvus)
   - [Q4: Why Single-Tenant with Groups & Projects rather than Multi-Tenant Schema Separation?](#q4-why-single-tenant-with-groups--projects-rather-than-multi-tenant-schema-separation)
   - [Q5: Why Groq (Llama 4 Scout) & HuggingFace instead of OpenAI (GPT-4o / Ada)?](#q5-why-groq-llama-4-scout--huggingface-instead-of-openai-gpt-4o--ada)
2. [RAG & AI Engineering Deep Dive](#2-rag--ai-engineering-deep-dive)
   - [Q6: How does your Document Chunking pipeline work? Why 1200 chars / 200 overlap?](#q6-how-does-your-document-chunking-pipeline-work-why-1200-chars--200-overlap)
   - [Q7: Explain Hybrid Search and Reciprocal Rank Fusion (RRF).](#q7-explain-hybrid-search-and-reciprocal-rank-fusion-rrf)
   - [Q8: How do you solve Context Window limits and the "Lost in the Middle" problem?](#q8-how-do-you-solve-context-window-limits-and-the-lost-in-the-middle-problem)
   - [Q9: How does Query Intent Detection work and why is it necessary?](#q9-how-does-query-intent-detection-work-and-why-is-it-necessary)
   - [Q10: How do you evaluate and benchmark your RAG pipeline?](#q10-how-do-you-evaluate-and-benchmark-your-rag-pipeline)
   - [Q11: What is the PostgreSQL NUL byte issue during PDF extraction and how did you resolve it?](#q11-what-is-the-postgresql-nul-byte-issue-during-pdf-extraction-and-how-did-you-resolve-it)
3. [Concurrency, Database & Spring Internals](#3-concurrency-database--spring-internals)
   - [Q12: How do you prevent JPA/Hibernate N+1 query problems in Groups and Projects?](#q12-how-do-you-prevent-jpahibernate-n1-query-problems-in-groups-and-projects)
   - [Q13: How do you handle cold-starts and rate limits with external AI APIs?](#q13-how-do-you-handle-cold-starts-and-rate-limits-with-external-ai-apis)
   - [Q14: Explain your Supabase Connection Pool configuration and `prepareThreshold=0`.](#q14-explain-your-supabase-connection-pool-configuration-and-preparethreshold0)
   - [Q15: How does your JWT authentication and Refresh Token rotation work?](#q15-how-does-your-jwt-authentication-and-refresh-token-rotation-work)
   - [Q16: How do you generate collision-free, secure Group Invite Codes?](#q16-how-do-you-generate-collision-free-secure-group-invite-codes)
4. [Edge Cases & Failure Scenarios ("What-If" Questions)](#4-edge-cases--failure-scenarios-what-if-questions)
   - [Q17: What happens if the server crashes mid-way through document indexing?](#q17-what-happens-if-the-server-crashes-mid-way-through-document-indexing)
   - [Q18: What happens if Hugging Face API is completely down?](#q18-what-happens-if-hugging-face-api-is-completely-down)
   - [Q19: How do you manage transaction boundaries across DB writes and external Cloudinary/Groq calls?](#q19-how-do-you-manage-transaction-boundaries-across-db-writes-and-external-cloudinarygroq-calls)
5. [What Can Be Improved? (Future Engineering Roadmap)](#5-what-can-be-improved-future-engineering-roadmap)

---

# 1. Architectural & Design Trade-Off Questions

---

### Q1: Why haven't you used WebSockets for Chat / Notifications?
**Expected Follow-up**: *"Isn't HTTP polling inefficient for real-time chat and document Q&A?"*

#### The Senior Engineer Answer:
> "We intentionally chose a **Stateless RESTful Request-Response model** for the current version due to the nature of our workload, system complexity, and infrastructure trade-offs:
>
> 1. **Workload Characteristic (LLM Q&A vs High-Frequency Chat)**:
>    - Document Chat in Klaro is primarily a **turn-based AI Q&A and collaboration workflow** (user asks a question $\rightarrow$ RAG retrieval runs $\rightarrow$ Groq LLM generates an answer $\rightarrow$ response returned in 1–2 seconds).
>    - Unlike a messaging app (e.g., WhatsApp/Slack) where thousands of continuous sub-second bidirectional messages occur, document discussions are discrete transactions.
> 2. **Operational Simplicity & Serverless/Container Readiness**:
>    - WebSockets require persistent TCP connections, stateful connection tracking, and sticky sessions or distributed Pub/Sub backplanes (like Redis Pub/Sub) across load-balanced instances.
>    - Stateless REST endpoints allow seamless horizontal scaling, zero sticky-session overhead, simpler JWT authentication per request, and zero socket leak issues.
> 3. **Polled Ingestion Status**:
>    - Document RAG indexing takes ~3–6 seconds. A simple client-side status poll (`GET /documents/{id}/status`) with exponential backoff is resilient, firewall/proxy friendly, and doesn't require maintaining idle WebSocket connections."

#### When Would We Upgrade to WebSockets / SSE?
> "In the next iteration, we will introduce **Server-Sent Events (SSE)** specifically for **token-by-token streaming LLM responses** (like ChatGPT's typing effect) and WebSockets if we build synchronized multi-cursor real-time document editing."

---

### Q2: Why is Kafka disabled, and how do you handle asynchronous processing?
**Expected Follow-up**: *"If Kafka was planned or scaffolded, why disable it? What did you replace it with?"*

#### The Senior Engineer Answer:
> "We scaffolded Kafka (`KafkaConfig`, `DocumentProcessingConsumer`, `NotificationConsumer`), but deliberately disabled it in the active configuration in favor of Spring's internal `@Async` thread executor for the following reasons:
>
> 1. **Infrastructure Overhead vs Value for Current Scale**:
>    - Running a managed Kafka cluster (or Zookeeper/KRaft + Brokers) introduces significant DevOps operational overhead, connection latency, and infrastructure cost.
>    - For our single-node deployment and current throughput, in-JVM asynchronous concurrency is orders of magnitude lighter and eliminates distributed network failure modes.
> 2. **How Background Processing Works Without Kafka**:
>    - When a user uploads a document (`POST /documents/upload`), the metadata and extracted text are committed to PostgreSQL immediately in a separate transaction (`REQUIRES_NEW`), and the API returns HTTP 200 with status `PROCESSING`.
>    - `DocumentService.processDocumentBackground(documentId)` is annotated with `@Async` and invoked via Spring proxy (`self.processDocumentBackground()`), delegating AI summarization, batch embedding generation, and vector persistence to background daemon threads.
> 3. **Notification Persistence**:
>    - Notifications are written directly to PostgreSQL synchronously inside business transactions. Since inserting a single row into an indexed table takes $<2\text{ ms}$, an external message queue was unnecessary overhead."

---

### Q3: Why PostgreSQL + pgvector instead of a dedicated Vector DB like Pinecone/Milvus?
**Expected Follow-up**: *"Isn't a dedicated vector database faster and more specialized for vector similarity search?"*

#### The Senior Engineer Answer:
> "Using **PostgreSQL with the `pgvector` extension** provides major architectural advantages over standalone vector databases for our scale:
>
> 1. **Elimination of the Dual-Write Problem**:
>    - In a split architecture (e.g., PostgreSQL for relational data + Pinecone for vectors), you must coordinate two independent databases. If the vector write succeeds but PostgreSQL fails, or if a user deletes a document, you risk orphaned vector records or eventual consistency lag.
>    - With `pgvector`, metadata, relational foreign keys (`document_id`, `project_id`), chunk text, and vector embeddings reside in the **same ACID-compliant database**. A single SQL `DELETE CASCADE` cleans up all chunks, chats, and vectors atomically.
> 2. **Hybrid Querying in a Single Query**:
>    - We can filter chunks by relational predicates (e.g., `document_id = ?`) while performing Approximate Nearest Neighbor (ANN) cosine distance calculation (`<=>`) in a single indexed query.
> 3. **Cost & Operational Footprint**:
>    - `pgvector` runs directly inside our managed Supabase PostgreSQL instance with IVFFlat indexing, eliminating additional monthly SaaS bills and extra network hops."

---

### Q4: Why Single-Tenant with Groups & Projects rather than Multi-Tenant Schema Separation?
**Expected Follow-up**: *"How do users isolate data, and why not use schema-per-tenant or row-level tenant filters?"*

#### The Senior Engineer Answer:
> "We evaluated hierarchical multi-tenancy (Organizations $\rightarrow$ Workspaces $\rightarrow$ Projects) and transitioned to a **flexible, group-based collaborative model**:
>
> 1. **User Experience & Frictionless Onboarding**:
>    - Rigid organizational boundaries force users into a single silo and make cross-organization collaboration or external contractor sharing cumbersome.
>    - Klaro's group model allows any user to create a **Group**, share a **10-character secure alphanumeric invite code**, and collaborate across multiple project teams seamlessly.
> 2. **Access Control Model**:
>    - Access is enforced through explicit relational ownership and memberships: `Group.members`, `Project.createdBy`, `Group.owner`.
>    - Controllers and services verify group membership (`groupService.isUserMemberOrAdmin(groupId, email)`) before returning projects, issues, or documents, providing strong logical isolation without schema complexity."

---

### Q5: Why Groq (Llama 4 Scout) & HuggingFace instead of OpenAI (GPT-4o / Ada)?
**Expected Follow-up**: *"Why split inference between Groq and Hugging Face?"*

#### The Senior Engineer Answer:
> "1. **Inference Latency on Groq**:
>    - Groq's custom LPU (Language Processing Unit) silicon delivers ultra-low time-to-first-token (TTFT) and processing speeds exceeding 300+ tokens/second on open-weight LLMs like Meta Llama. This provides near-instantaneous Q&A responses for document chat.
> 2. **High-Dimensional Embeddings via Hugging Face**:
>    - We utilize `mixedbread-ai/mxbai-embed-large-v1` via Hugging Face Inference API producing 768-dimensional dense vectors. It is a top-ranked embedding model on the MTEB leaderboard for retrieval and semantic search.
> 3. **Fault Tolerance & Zero Vendor Lock-in**:
>    - By adhering to OpenAI-compatible REST formats (`/v1/chat/completions`), our `OpenRouterAiService` can seamlessly switch between Groq, OpenRouter, self-hosted vLLM, or Ollama with zero code changes."

---

# 2. RAG & AI Engineering Deep Dive

---

### Q6: How does your Document Chunking pipeline work? Why 1200 chars / 200 overlap?
**Expected Follow-up**: *"How do you prevent cutting off a sentence or table mid-way?"*

#### The Senior Engineer Answer:
> "Our chunking pipeline is **page-aware and block-aware**:
>
> 1. **PDF Text Extraction with Page Delimiters**:
>    - Apache PDFBox extracts text page-by-page, tagging each section with `[Page X]` headers.
> 2. **Logical Block Segmentation**:
>    - Rather than blindly slicing strings at character counts, text is first split by paragraphs, table rows, and double newlines.
> 3. **Sliding Window Chunking (1200 chars / 200 overlap)**:
>    - **1200 characters** (~300 tokens) provides enough contextual richness for technical definitions, exam questions, or code snippets without diluting semantic vector specificity.
>    - **200 characters overlap** ensures that if a critical concept spans across two chunks, the semantic meaning is preserved in both embeddings.
> 4. **Metadata Header Injection**:
>    - Every chunk is stored with a prepended header: `[Document: filename.pdf, Pages: 1-2]\n...content...`. When retrieved by the LLM, the model can cite exact page numbers."

---

### Q7: Explain Hybrid Search and Reciprocal Rank Fusion (RRF).
**Expected Follow-up**: *"Why isn't pure vector search enough?"*

#### The Senior Engineer Answer:
> "Pure dense vector search excels at **semantic similarity** (e.g., matching 'car' with 'automobile'), but struggles with **exact keyword lookups**, serial numbers, acronyms, and specific numbers (e.g., 'Error code 503', '5.8 GHz frequency band').
>
> To solve this, Klaro implements **Hybrid Search**:
>
> 1. **Dense Vector Search**: `pgvector` calculates cosine distance ($1 - \text{cosine similarity}$) to find the top semantically relevant chunks.
> 2. **Sparse Keyword Matching**: An in-memory frequency ranker scores chunks based on exact query term occurrences weighted by word length.
> 3. **Reciprocal Rank Fusion (RRF)**:
>    - Combines both ranked lists into a unified score:
>      $$\text{RRF Score}(d) = \frac{1}{60 + \text{Rank}_{\text{vector}}(d)} + \frac{1}{60 + \text{Rank}_{\text{keyword}}(d)}$$
>    - This ensures that chunks appearing high in *both* semantic vector search and exact keyword search get boosted to the top."

```
Query: "What are the 802.11ax frequencies?"
  ├── Vector Search ──> [Chunk #4 (rank 1), Chunk #12 (rank 2)]
  └── Keyword Search ─> [Chunk #4 (rank 2), Chunk #9 (rank 1)]
         │
         ▼ (Reciprocal Rank Fusion)
      Merged Top Candidate: Chunk #4 (High semantic match + exact keyword match)
```

---

### Q8: How do you solve Context Window limits and the "Lost in the Middle" problem?
**Expected Follow-up**: *"What if the retrieved chunks are fragmented or missing context?"*

#### The Senior Engineer Answer:
> "We apply two key post-retrieval techniques:
>
> 1. **Neighbor Chunk Expansion**:
>    - When Chunk #5 is retrieved, the system automatically pulls neighboring Chunks #4 and #6 (`idx - 1`, `idx + 1`).
> 2. **Contiguous Chunk Merging**:
>    - If Chunks #4, #5, and #6 are all target candidates, the system merges them into a **single continuous context block**. This reconstructs whole document sections and eliminates broken sentences.
> 3. **Dynamic Budgeting**:
>    - We enforce a strict context budget (64,000 characters / ~16,000 tokens) with document metadata and AI summary injected at the top, followed by structured context blocks."

---

### Q9: How does Query Intent Detection work and why is it necessary?
**Expected Follow-up**: *"How do prompts differ between a summary and an exam question?"*

#### The Senior Engineer Answer:
> "In `RAGService.detectIntent(query)`, the query is analyzed using regex/keyword heuristic classification into 6 categories:
>
> | Intent | Example Keywords | Top-K Chunks | LLM Temperature | Custom System Prompt Behavior |
> | :--- | :--- | :--- | :--- | :--- |
> | `FACT_LOOKUP` | 'what is', 'define' | 10 | 0.2 (strict) | Strict factual recall with zero extrapolation |
> | `EXHAUSTIVE_EXTRACTION` | 'list all', 'table', 'values' | 50 | 0.2 (strict) | Exhaustive tabular extraction; rewards frequency/unit matches |
> | `SUMMARY` | 'summarize', 'overview' | 50 | 0.7 | High-level synthesis with structured sections |
> | `FLASHCARD_GENERATION` | 'flashcards', 'study cards'| 50 | 0.7 | Outputs 'Front (Question)' and 'Back (Answer)' format |
> | `MCQ_GENERATION` | 'mcq', 'quiz', 'practice' | 50 | 0.7 | Generates 4 options (A-D) with correct answer explanations |
> | `COMPARISON` | 'compare', 'difference', 'vs'| 50 | 0.7 | Side-by-side Markdown comparison table |
>
> This guarantees that an extraction query retrieves up to 50 chunks for full coverage, while a simple question uses low latency Top-10 chunks."

---

### Q10: How do you evaluate and benchmark your RAG pipeline?
**Expected Follow-up**: *"How do you know your RAG system is actually accurate?"*

#### The Senior Engineer Answer:
> "We built an automated evaluation harness in `RAGEvaluationService` (`GET /documents/{id}/eval`):
>
> 1. **Synthetic & Ground Truth Test Suite**: Contains standardized queries, expected target page numbers, and expected key technical terms.
> 2. **Evaluation Metrics**:
>    - **Page Retrieval Accuracy**: Checks if the RAG context block parsed from headers contains the ground-truth document page.
>    - **Keyword Recall Score**: Evaluates whether the generated LLM response contains the required factual keywords.
>    - **Execution Latency**: Tracks total round-trip duration in milliseconds.
> 3. **Output Report**: Returns `EvalReport` with overall pass rate, page accuracy percentage, and average keyword recall score."

---

### Q11: What is the PostgreSQL NUL byte issue during PDF extraction and how did you resolve it?
**Expected Follow-up**: *"Have you ever encountered raw byte corruption in PostgreSQL text columns?"*

#### The Senior Engineer Answer:
> "Yes. PostgreSQL `TEXT` and `VARCHAR` data types are stored internally as C-style null-terminated strings. If text extracted from a binary PDF contains a NUL character (`\u0000` or `0x00`), PostgreSQL immediately aborts the transaction with `PSQLException: zero bytes may not occur in string parameters`.
>
> **Solution**:
> We created a centralized sanitization filter `sanitizeForPostgres(String value)` in `DocumentService`:
> ```java
> private String sanitizeForPostgres(String value) {
>     return value == null ? null : value.replace("\u0000", "");
> }
> ```
> Every text field extracted from PDFBox, filenames, and Cloudinary URLs is sanitized before persisting."

---

# 3. Concurrency, Database & Spring Internals

---

### Q12: How do you prevent JPA/Hibernate N+1 query problems in Groups and Projects?
**Expected Follow-up**: *"When fetching a group with its members and projects, how do you avoid 50 separate SQL queries?"*

#### The Senior Engineer Answer:
> "We use three distinct optimization strategies in `GroupRepository` and `GroupService`:
>
> 1. **JPQL `JOIN FETCH` Queries**:
>    ```java
>    @Query("SELECT g FROM Group g LEFT JOIN FETCH g.members WHERE g.id = :id")
>    Optional<Group> findByIdWithMembers(@Param("id") Long id);
>    ```
>    This eagerly fetches the entire membership collection in a single SQL JOIN.
> 2. **Projection Queries for Lightweight Endpoints**:
>    - For group member emails (`GET /groups/{id}/member-emails`), rather than hydrating full `User` entity trees, we execute a direct SQL projection:
>    ```java
>    @Query(value = "SELECT u.email FROM users u JOIN group_members gm ON u.id = gm.user_id WHERE gm.group_id = :groupId", nativeQuery = true)
>    List<String> findMemberEmailsByGroupId(@Param("groupId") Long groupId);
>    ```
> 3. **Explicit `Hibernate.initialize()`**:
>    - When entities are loaded within transactional boundaries, we explicitly initialize lazy collections to ensure serialized DTOs are fully populated before exiting the service layer."

---

### Q13: How do you handle cold-starts and rate limits with external AI APIs?
**Expected Follow-up**: *"What if HuggingFace takes 20 seconds to load the model on the first request?"*

#### The Senior Engineer Answer:
> "1. **Startup Warm-up (`StartupInitializer`)**:
>    - We implement a Spring `CommandLineRunner` that fires a background warm-up probe 5 seconds after application startup (`embeddingService.warmupModel()`), pre-loading the model into Hugging Face's serverless GPU memory.
> 2. **Dynamic Loading Retry Loop with Estimated Wait**:
>    - When Hugging Face returns HTTP 503 with JSON `{"error": "...model is currently loading", "estimated_time": 8.5}`, our `EmbeddingService` parses the `estimated_time` field, logs a warning, sleeps for the required interval, and retries up to 5 times.
> 3. **Fallback to In-Memory JSON Embeddings**:
>    - Chunks store embeddings in both PostgreSQL `pgvector` and a serialized JSON column. If pgvector query execution fails, the service falls back to in-memory cosine ranking."

---

### Q14: Explain your Supabase Connection Pool configuration and `prepareThreshold=0`.
**Expected Follow-up**: *"Why is `prepareThreshold=0` configured in HikariCP?"*

#### The Senior Engineer Answer:
> "Supabase uses **PgBouncer in Transaction Pooling mode** (port 6543) to multiplex thousands of client connections across a smaller pool of PostgreSQL backend processes.
>
> **The Problem**:
> By default, the PostgreSQL JDBC driver prepares server-side prepared statements after 5 executions (`prepareThreshold=5`). In transaction pooling mode, subsequent queries may run on a different backend PostgreSQL process that does not recognize the prepared statement name, leading to `prepared statement \"S_1\" does not exist` errors.
>
> **The Solution**:
> Setting `prepareThreshold=0` disables server-side statement caching in the driver, ensuring every query executes safely through transaction poolers like PgBouncer."

---

### Q15: How does your JWT authentication and Refresh Token rotation work?
**Expected Follow-up**: *"What happens if a user's access token is stolen?"*

#### The Senior Engineer Answer:
> "1. **Dual-Token Strategy**:
>    - **Access Token**: Short-lived (24 hours), stateless JWT signed with a 512-bit secret key. Contains claims: `sub` (email), `fullName`, `role`.
>    - **Refresh Token**: Long-lived (7 days), stored in the PostgreSQL `refresh_tokens` table.
> 2. **Refresh Token Rotation**:
>    - When the client calls `POST /auth/refresh`, the server validates the refresh token in the database and checks `expiryDate`.
>    - Upon successful refresh, **the old refresh token is deleted** and a brand new refresh token + access token pair is issued.
> 3. **Logout & Invalidation**:
>    - `POST /auth/logout` deletes the user's refresh token record, preventing any future token refreshes."

---

### Q16: How do you generate collision-free, secure Group Invite Codes?
**Expected Follow-up**: *"How do you ensure invite codes cannot be brute-forced or collide?"*

#### The Senior Engineer Answer:
> "1. **Cryptographically Secure RNG**:
>    - We use `java.security.SecureRandom` instead of `Math.random()` or `java.util.Random`.
> 2. **Unambiguous Character Set**:
>    - We use a 32-character alphabet: `ABCDEFGHJKLMNPQRSTUVWXYZ23456789` (omitting lookalike characters like `I`, `1`, `O`, `0`).
> 3. **Collision Avoidance Loop**:
>    - A 10-character code yields $32^{10} \approx 1.12 \times 10^{15}$ combinations.
>    - We run a `do-while (groupRepository.existsByInviteCode(code))` check before assigning to guarantee uniqueness."

---

# 4. Edge Cases & Failure Scenarios ("What-If" Questions)

---

### Q17: What happens if the server crashes mid-way through document indexing?
**Interview Scenario**: *"A user uploads a 100-page PDF, the server crashes after 20 chunks are embedded. What is the state upon restart?"*

> **Answer**:
> 1. **Status Recovery**: The document remains in `PROCESSING` status in the DB.
> 2. **Safe Reprocessing**: The user or admin can invoke `POST /documents/{id}/reprocess`.
> 3. **Idempotent Chunk Cleanup**: `RAGService.processDocumentInternal()` executes `documentChunkRepository.deleteByDocumentId(documentId)` and flushes before re-chunking, ensuring no duplicate or orphaned chunks are ever created.

---

### Q18: What happens if Hugging Face API is completely down?
**Interview Scenario**: *"Hugging Face is experiencing an outage. Does the upload endpoint crash or reject the document?"*

> **Answer**:
> 1. **Upload Stays Successful**: The document is successfully uploaded to Cloudinary, and text is saved in PostgreSQL.
> 2. **Graceful Chunk Fallback**: If `embeddingService.getEmbeddingsBatch()` fails after 5 retries, the catch block catches the error and saves the chunk entities with `embedding = null`.
> 3. **Keyword Search Survives**: Even with zero vector embeddings, Klaro's **Sparse Keyword Matcher** in `scoreAndRankChunksByKeyword` continues to answer user questions using exact term overlap.

---

### Q19: How do you manage transaction boundaries across DB writes and external Cloudinary/Groq calls?
**Interview Scenario**: *"Should you wrap external HTTP calls inside a `@Transactional` Spring method?"*

> **Answer**:
> "No, holding a database transaction open while waiting for a slow external HTTP API (like Cloudinary upload or Groq inference) is an anti-pattern because it ties up a connection pool slot for seconds.
>
> In Klaro:
> 1. **Cloudinary Upload** runs *before* database record creation.
> 2. **Document Record Insertion** runs in a discrete transaction (`REQUIRES_NEW`) via `saveDocumentRecord()`.
> 3. **AI Groq / Embedding API calls** run in the `@Async` background thread outside of long-lived database locks."

---

# 5. What Can Be Improved? (Future Engineering Roadmap)

*Use this section at the end of an interview to demonstrate engineering maturity, self-awareness, and architectural vision.*

```
┌──────────────────────────────────────────────────────────────────────────────────┐
│                             Future Technical Roadmap                             │
├───────────────────────┬──────────────────────────┬───────────────────────────────┤
│ Immediate (1-2 Weeks) │ Medium-Term (1-2 Months) │ Long-Term (3-6 Months)        │
├───────────────────────┼──────────────────────────┼───────────────────────────────┤
│ • Server-Sent Events  │ • Redis Caching & Locks  │ • Re-enable Distributed Queue │
│   (SSE) Token Stream  │ • OCR for Scanned PDFs   │   (Kafka / RabbitMQ / Temporal│
│ • Local Embedding     │ • Vector Filter Metadata │ • OpenTelemetry Tracing       │
│   (ONNX / DJL)        │   (Project/User RBAC)    │ • PgBouncer Pool Auto-tuning  │
└───────────────────────┴──────────────────────────┴───────────────────────────────┘
```

### 1. Real-Time Streaming Responses (Server-Sent Events)
- **Current**: Groq generates the entire response and returns it in a single HTTP payload.
- **Improvement**: Switch Groq API call to `stream: true` and stream tokens to the frontend via Spring WebFlux / `SseEmitter` for an instant typewriter UI experience.

### 2. Embedded Local Embedding Model (ONNX Runtime / Deep Java Library)
- **Current**: Hugging Face Inference API requires network round-trips and is subject to rate limits.
- **Improvement**: Bundle `all-MiniLM-L6-v2` or `bge-small-en` via **ONNX Runtime Java** to compute 384/768-dim embeddings in-process in $<15\text{ ms}$ with zero network dependency.

### 3. Redis Layer for Session Caching & Rate Limiting
- **Current**: Refresh tokens and user queries hit PostgreSQL directly.
- **Improvement**: Cache active JWT token blacklists and user permissions in Redis, and implement distributed token-bucket rate limiting (`Bucket4j` + Redis).

### 4. OCR for Scanned PDFs & Multimodal Support
- **Current**: PDFBox extracts text layers from digital PDFs; scanned/image-only PDFs produce empty extracted text.
- **Improvement**: Integrate **Tesseract OCR** or Cloud Vision API to extract text from scanned PDFs, diagrams, and architecture images.

### 5. Re-enabling Event-Driven Architecture (Kafka / RabbitMQ)
- **Current**: Background processing uses Spring `@Async` threads on a single JVM.
- **Improvement**: When scaling to multi-instance Kubernetes clusters, re-enable Kafka or RabbitMQ with Dead Letter Queues (DLQ) to distribute document chunking worker pools across dedicated worker nodes.

### 6. Observability & Distributed Tracing
- **Current**: File-based Log4j2 and Spring logs.
- **Improvement**: Integrate **Micrometer + Prometheus + Grafana** for connection pool monitoring, and **OpenTelemetry** to trace RAG retrieval latencies and LLM token usage.
