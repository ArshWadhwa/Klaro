package org.example.controller;

import org.example.dto.WsChatMessage;
import org.example.entity.ChatMessage;
import org.example.entity.Document;
import org.example.entity.Role;
import org.example.entity.User;
import org.example.group.ChatRequest;
import org.example.group.StudyMode;
import org.example.repository.ChatMessageRepository;
import org.example.repository.DocumentRepository;
import org.example.repository.ProjectRepository;
import org.example.repository.UserRepository;
import org.example.service.OpenRouterAiService;
import org.example.service.RAGService;
import org.example.service.WebSearchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;

import java.security.Principal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

@Controller
public class ChatWebSocketController {

    private static final Logger logger = LoggerFactory.getLogger(ChatWebSocketController.class);

    private final SimpMessagingTemplate messagingTemplate;
    private final DocumentRepository documentRepository;
    private final ProjectRepository projectRepository;
    private final UserRepository userRepository;
    private final ChatMessageRepository chatMessageRepository;
    private final RAGService ragService;
    private final OpenRouterAiService openRouterAiService;
    private final WebSearchService webSearchService;

    public ChatWebSocketController(
            SimpMessagingTemplate messagingTemplate,
            DocumentRepository documentRepository,
            ProjectRepository projectRepository,
            UserRepository userRepository,
            ChatMessageRepository chatMessageRepository,
            RAGService ragService,
            OpenRouterAiService openRouterAiService,
            WebSearchService webSearchService
    ) {
        this.messagingTemplate = messagingTemplate;
        this.documentRepository = documentRepository;
        this.projectRepository = projectRepository;
        this.userRepository = userRepository;
        this.chatMessageRepository = chatMessageRepository;
        this.ragService = ragService;
        this.openRouterAiService = openRouterAiService;
        this.webSearchService = webSearchService;
    }

    /**
     * Handles real-time messages sent to /app/chat.send/{documentId}
     */
    @MessageMapping("/chat.send/{documentId}")
    public void handleChatMessage(
            @DestinationVariable Long documentId,
            @Payload ChatRequest request,
            Principal principal
    ) {
        String topicDestination = "/topic/document." + documentId;
        try {
            if (principal == null) {
                logger.warn("Unauthenticated WebSocket message rejected for document {}", documentId);
                return;
            }

            String userEmail = principal.getName();
            logger.info("Received WebSocket message from [{}] for document [{}]", userEmail, documentId);

            Document document = documentRepository.findById(documentId)
                    .orElseThrow(() -> new RuntimeException("Document not found: " + documentId));

            User user = userRepository.findByEmail(userEmail)
                    .orElseThrow(() -> new RuntimeException("User not found: " + userEmail));

            boolean hasAccess = user.getRole() == Role.ROLE_ADMIN
                    || (document.getUploadedBy() != null && document.getUploadedBy().getId().equals(user.getId()))
                    || (document.getProject() != null
                            && projectRepository.userHasAccessToProject(document.getProject().getId(), user.getId()));
            if (!hasAccess) {
                logger.warn("Unauthorized WebSocket message rejected for user [{}] on document [{}]", userEmail, documentId);
                return;
            }

            // 1. Save user message to PostgreSQL
            ChatMessage userMessage = new ChatMessage();
            userMessage.setDocument(document);
            userMessage.setRole("user");
            userMessage.setSenderEmail(userEmail);
            userMessage.setSenderName(user.getFullName());
            userMessage.setContent(request.getMessage());
            userMessage.setCreatedAt(LocalDateTime.now());
            ChatMessage savedUser = chatMessageRepository.save(userMessage);

            // 2. Broadcast immediately to all connected room participants
            WsChatMessage broadcastPayload = new WsChatMessage(
                    savedUser.getId(),
                    documentId,
                    userEmail,
                    user.getFullName(),
                    request.getMessage(),
                    "user",
                    "CHAT",
                    savedUser.getCreatedAt()
            );

            messagingTemplate.convertAndSend(topicDestination, broadcastPayload);
            logger.info("📢 Broadcasted user message [{}] to topic [{}]", savedUser.getId(), topicDestination);

            // 3. If AI mode is enabled, stream AI response asynchronously in background
            if (request.isAiMode()) {
                StudyMode mode = StudyMode.fromRequest(request.getStudyMode(), request.isWebSearch());
                CompletableFuture.runAsync(
                        () -> streamAiResponse(documentId, request.getMessage(), topicDestination, mode));
            }
        } catch (Exception e) {
            logger.error("❌ Error handling WebSocket chat message: ", e);
            messagingTemplate.convertAndSend(topicDestination, new WsChatMessage(
                    null,
                    documentId,
                    "system@klaro",
                    "System",
                    "⚠️ Error: " + e.getMessage(),
                    "system",
                    "ERROR",
                    LocalDateTime.now()
            ));
        }
    }

    private void streamAiResponse(Long documentId, String query, String destination, StudyMode mode) {
        try {
            logger.info("🤖 Starting AI streaming for document [{}] in mode [{}]...", documentId, mode);

            // 0. Immediately broadcast TYPING state so frontend shows "AI is thinking..."
            messagingTemplate.convertAndSend(destination, new WsChatMessage(
                    null,
                    documentId,
                    "ai@system",
                    "AI Assistant",
                    "Thinking...",
                    "assistant",
                    "TYPING",
                    LocalDateTime.now()
            ));

            Document document = documentRepository.findById(documentId)
                    .orElseThrow(() -> new RuntimeException("Document not found: " + documentId));

            // 1. Run RAG retrieval and Web Search in parallel depending on StudyMode
            CompletableFuture<String> ragFuture = (mode != StudyMode.WEB_ONLY)
                    ? CompletableFuture.supplyAsync(() -> ragService.getRelevantContext(documentId, query))
                            .exceptionally(ex -> {
                                logger.warn("RAG lookup failed for doc {}: {}", documentId, ex.getMessage());
                                return null;
                            })
                    : CompletableFuture.completedFuture(null);

            CompletableFuture<List<WebSearchService.SearchResult>> webFuture = (mode == StudyMode.NOTES_AND_WEB || mode == StudyMode.WEB_ONLY)
                    ? CompletableFuture.supplyAsync(() -> webSearchService.search(query))
                            .exceptionally(ex -> {
                                logger.warn("Web search failed for query '{}': {}", query, ex.getMessage());
                                return Collections.emptyList();
                            })
                    : CompletableFuture.completedFuture(Collections.emptyList());

            CompletableFuture.allOf(ragFuture, webFuture).join();
            String relevantContext = ragFuture.join();
            List<WebSearchService.SearchResult> webResults = webFuture.join();

            // 2. Build Rich Document & Context Prompt
            StringBuilder promptBuilder = new StringBuilder();
            promptBuilder.append("=== DOCUMENT METADATA ===\n");
            promptBuilder.append("Filename: ").append(document.getFileName()).append("\n");
            if (document.getPageCount() != null) {
                promptBuilder.append("Total Pages: ").append(document.getPageCount()).append("\n");
            }
            promptBuilder.append("=== END METADATA ===\n\n");

            if (mode != StudyMode.WEB_ONLY && document.getAiSummary() != null && !document.getAiSummary().isBlank()) {
                promptBuilder.append("=== DOCUMENT SUMMARY ===\n")
                        .append(document.getAiSummary())
                        .append("\n=== END SUMMARY ===\n\n");
            }

            if (relevantContext != null && !relevantContext.isBlank()) {
                promptBuilder.append("=== RELEVANT DOCUMENT EXCERPTS ===\n")
                        .append(relevantContext)
                        .append("\n=== END EXCERPTS ===\n\n");
            } else if (mode != StudyMode.WEB_ONLY && document.getExtractedText() != null && !document.getExtractedText().isBlank()) {
                String fullText = document.getExtractedText();
                String excerpt = fullText.length() > 15000 ? fullText.substring(0, 15000) : fullText;
                promptBuilder.append("=== DOCUMENT EXCERPTS ===\n")
                        .append(excerpt)
                        .append("\n=== END EXCERPTS ===\n\n");
            }

            String formattedWeb = webSearchService.formatForPrompt(webResults);
            if (!formattedWeb.isBlank()) {
                promptBuilder.append("=== WEB SEARCH RESULTS ===\n")
                        .append(formattedWeb)
                        .append("\n=== END WEB RESULTS ===\n\n");
            }

            // 3. Multi-Turn Conversation History (last 8 messages for full context awareness)
            List<ChatMessage> history = chatMessageRepository.findByDocumentOrderByCreatedAtAsc(document);
            int historyStart = Math.max(0, history.size() - 8);
            if (history.size() > 1 && historyStart < history.size() - 1) {
                promptBuilder.append("=== PREVIOUS CONVERSATION ===\n");
                for (int i = historyStart; i < history.size() - 1; i++) {
                    ChatMessage msg = history.get(i);
                    promptBuilder.append(msg.getRole().toUpperCase()).append(": ").append(msg.getContent()).append("\n");
                }
                promptBuilder.append("=== END CONVERSATION ===\n\n");
            }

            promptBuilder.append("Current User Question: ").append(query);

            String systemPrompt = buildSystemPrompt(mode);

            StringBuilder fullResponse = new StringBuilder();

            // 4. Stream response
            openRouterAiService.streamContent(promptBuilder.toString(), systemPrompt, chunk -> {
                fullResponse.append(chunk);
                messagingTemplate.convertAndSend(destination, new WsChatMessage(
                        null,
                        document.getId(),
                        "ai@system",
                        "AI Assistant",
                        chunk,
                        "assistant",
                        "CHUNK",
                        LocalDateTime.now()));
            });

            // If streaming produced no chunks, fallback to direct completion
            if (fullResponse.isEmpty()) {
                logger.warn("⚠️ Stream returned empty response for doc [{}], invoking direct completion fallback...", documentId);
                org.example.group.AIResponse direct = openRouterAiService.generateContent(
                        promptBuilder.toString(), systemPrompt);
                if (direct != null && direct.getAiSuggestion() != null && !direct.getAiSuggestion().isBlank()) {
                    fullResponse.append(direct.getAiSuggestion());
                }
            }

            // 5. Save completed AI message to PostgreSQL
            ChatMessage aiChatMessage = new ChatMessage();
            aiChatMessage.setDocument(document);
            aiChatMessage.setRole("assistant");
            aiChatMessage.setSenderEmail("ai@system");
            aiChatMessage.setSenderName("AI Assistant");
            aiChatMessage.setContent(fullResponse.toString());
            aiChatMessage.setCreatedAt(LocalDateTime.now());
            ChatMessage savedAi = chatMessageRepository.save(aiChatMessage);

            // 6. Broadcast completion
            messagingTemplate.convertAndSend(destination, new WsChatMessage(
                    savedAi.getId(),
                    document.getId(),
                    "ai@system",
                    "AI Assistant",
                    fullResponse.toString(),
                    "assistant",
                    "DONE",
                    savedAi.getCreatedAt()));
            logger.info("✅ Finished streaming AI response [{}] for doc [{}]", savedAi.getId(),
                    document.getId());

        } catch (Exception e) {
            logger.error("❌ Error streaming AI response: ", e);
            messagingTemplate.convertAndSend(destination, new WsChatMessage(
                    null,
                    documentId,
                    "ai@system",
                    "AI Assistant",
                    "⚠️ Error generating answer: " + e.getMessage(),
                    "assistant",
                    "ERROR",
                    LocalDateTime.now()));
        }
    }

    private String buildSystemPrompt(StudyMode mode) {
        return switch (mode) {
            case NOTES_AND_WEB -> """
                You are Klaro AI, a study assistant for student groups.
                Guidelines:
                1. Combine the student's uploaded notes and the live web search results to give a clear, accurate answer.
                2. Cite every claim explicitly: use [Page X] for facts from the uploaded notes and [Web N] (with the source URL at the end under a Sources section) for facts from the web.
                3. If the notes and web results differ or one adds extra context, mention it clearly.
                4. Use clean Markdown with headings, bullet points, or tables where helpful.
                5. Do NOT output internal monologues or meta-commentary.
                """;
            case WEB_ONLY -> """
                You are Klaro AI, a study assistant for student groups.
                Guidelines:
                1. Answer using the provided web search results and conversation history.
                2. Cite sources inline using [Web N] and list the URLs in a short Sources section at the end.
                3. Use clean Markdown formatting. Do NOT output internal monologues or meta-commentary.
                """;
            case STRICT_NOTES -> """
                You are Klaro AI, a strict study assistant for student groups.
                Guidelines:
                1. Answer ONLY from the provided document excerpts and conversation history. Do not invent facts or pull outside knowledge.
                2. Cite page numbers like [Page X] for facts taken from the notes.
                3. If the answer is not in the uploaded notes, clearly state: "This isn't covered in your uploaded notes."
                4. Use clean Markdown formatting with bold key terms, bullet points, or tables where appropriate.
                5. Do NOT output internal monologues or meta-commentary.
                """;
        };
    }
}
