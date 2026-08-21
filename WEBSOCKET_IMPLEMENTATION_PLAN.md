# Real-Time WebSocket Implementation Plan & Code Guide for Klaro

## 1. System Architecture & Multi-User Collaboration Flow

```
                      +-----------------------------+
                      | Document Room: doc-{id}     |
                      | Topic: /topic/document.{id} |
                      +--------------+--------------+
                                     |
         +---------------------------+---------------------------+
         |                           |                           |
         v                           v                           v
+------------------+        +------------------+        +------------------+
| User A (Alice)   |        | User B (Bob)     |        | Klaro AI Service |
| Connected via WS |        | Connected via WS |        | (Groq Streaming) |
+------------------+        +------------------+        +------------------+
```

### Protocol & Destination Mapping:
- **Handshake Endpoint**: `ws://localhost:8080/ws` (with SockJS fallback)
- **Client Inbound Mapping**: `/app/chat.send/{documentId}`
- **Pub/Sub Document Topic**: `/topic/document.{documentId}` (all users viewing the document receive messages & AI chunks here)
- **User Error Queue**: `/user/queue/errors`

---

## 2. Code Implementation

### Step 1: `src/main/java/org/example/config/WebSocketConfig.java`

```java
package org.example.config;

import org.example.security.WebSocketAuthInterceptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.*;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    @Autowired
    private WebSocketAuthInterceptor authInterceptor;

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        // Enable in-memory broker for topics (broadcast) and user-specific queues
        config.enableSimpleBroker("/topic", "/queue");
        // Prefix for messages routed to @MessageMapping controller methods
        config.setApplicationDestinationPrefixes("/app");
        // Prefix for private user messages
        config.setUserDestinationPrefix("/user");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns(
                        "http://localhost:3000",
                        "http://localhost:3001",
                        "http://localhost:8080",
                        "https://*.ngrok-free.app"
                )
                .withSockJS();
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        // Intercept STOMP CONNECT frames to authenticate via JWT
        registration.interceptors(authInterceptor);
    }
}
```

---

### Step 2: `src/main/java/org/example/security/WebSocketAuthInterceptor.java`

```java
package org.example.security;

import org.example.service.AuthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

import java.util.Collections;

@Component
public class WebSocketAuthInterceptor implements ChannelInterceptor {

    private static final Logger logger = LoggerFactory.getLogger(WebSocketAuthInterceptor.class);

    @Autowired
    private AuthService authService;

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor =
                MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);

        if (accessor != null && StompCommand.CONNECT.equals(accessor.getCommand())) {
            String authHeader = accessor.getFirstNativeHeader("Authorization");
            if (authHeader != null && authHeader.startsWith("Bearer ")) {
                String token = authHeader.substring(7);
                try {
                    String email = authService.getEmailFromToken(token);
                    UsernamePasswordAuthenticationToken auth =
                            new UsernamePasswordAuthenticationToken(
                                    email,
                                    null,
                                    Collections.singletonList(new SimpleGrantedAuthority("ROLE_USER"))
                            );
                    accessor.setUser(auth);
                    logger.info("✅ WebSocket authenticated user: {}", email);
                } catch (Exception e) {
                    logger.error("❌ WebSocket JWT authentication failed: {}", e.getMessage());
                    throw new IllegalArgumentException("Invalid JWT token for WebSocket connection", e);
                }
            } else {
                logger.warn("⚠️ WebSocket CONNECT attempted without Authorization header");
                throw new IllegalArgumentException("Missing Authorization header in STOMP connect");
            }
        }
        return message;
    }
}
```

---

### Step 3: `src/main/java/org/example/dto/WsChatMessage.java`

```java
package org.example.dto;

import java.time.LocalDateTime;

public record WsChatMessage(
        Long id,
        Long documentId,
        String senderEmail,
        String senderName,
        String content,
        String role,          // "USER" or "AI"
        String type,          // "CHAT", "CHUNK", "DONE", "ERROR"
        LocalDateTime createdAt
) {}
```

---

### Step 4: Add Streaming Support to `src/main/java/org/example/service/OpenRouterAiService.java`

```java
    /**
     * Stream response chunks from Groq SSE API
     */
    public void streamContent(String userContent, String systemPrompt, java.util.function.Consumer<String> chunkConsumer) throws IOException {
        ObjectNode root = mapper.createObjectNode();
        root.put("model", GROQ_MODELS[0]);
        root.put("temperature", 0.7);
        root.put("max_tokens", maxTokens);
        root.put("stream", true); // Enable streaming

        ArrayNode messages = mapper.createArrayNode();
        ObjectNode system = mapper.createObjectNode();
        system.put("role", "system");
        system.put("content", systemPrompt);
        messages.add(system);

        ObjectNode user = mapper.createObjectNode();
        user.put("role", "user");
        user.put("content", userContent);
        messages.add(user);
        root.set("messages", messages);

        RequestBody body = RequestBody.create(
                mapper.writeValueAsString(root),
                MediaType.get("application/json; charset=utf-8"));

        Request httpRequest = new Request.Builder()
                .url(GROQ_API_URL)
                .addHeader("Authorization", "Bearer " + groqApiKey)
                .addHeader("Content-Type", "application/json")
                .post(body)
                .build();

        try (Response response = client.newCall(httpRequest).execute()) {
            if (!response.isSuccessful()) {
                throw new IOException("Groq stream HTTP " + response.code());
            }

            ResponseBody responseBody = response.body();
            if (responseBody == null) return;

            try (java.io.BufferedReader reader = new java.io.BufferedReader(responseBody.charStream())) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("data: ")) {
                        String data = line.substring(6).trim();
                        if ("[DONE]".equals(data)) break;
                        try {
                            JsonNode json = mapper.readTree(data);
                            JsonNode delta = json.path("choices").get(0).path("delta");
                            if (delta.has("content")) {
                                String chunk = delta.path("content").asText();
                                if (!chunk.isEmpty()) {
                                    chunkConsumer.accept(chunk);
                                }
                            }
                        } catch (Exception ignored) {}
                    }
                }
            }
        }
    }
```

---

### Step 5: `src/main/java/org/example/controller/ChatWebSocketController.java`

```java
package org.example.controller;

import org.example.dto.WsChatMessage;
import org.example.entity.ChatMessage;
import org.example.entity.Document;
import org.example.entity.User;
import org.example.group.ChatRequest;
import org.example.repository.ChatMessageRepository;
import org.example.repository.DocumentRepository;
import org.example.repository.UserRepository;
import org.example.service.OpenRouterAiService;
import org.example.service.RAGService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;

import java.security.Principal;
import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;

@Controller
public class ChatWebSocketController {

    private static final Logger logger = LoggerFactory.getLogger(ChatWebSocketController.class);

    @Autowired
    private SimpMessagingTemplate messagingTemplate;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ChatMessageRepository chatMessageRepository;

    @Autowired
    private RAGService ragService;

    @Autowired
    private OpenRouterAiService openRouterAiService;

    @MessageMapping("/chat.send/{documentId}")
    public void handleChatMessage(
            @DestinationVariable Long documentId,
            @Payload ChatRequest request,
            Principal principal
    ) {
        if (principal == null) {
            logger.warn("Unauthenticated WebSocket message rejected");
            return;
        }

        String userEmail = principal.getName();
        Document document = documentRepository.findById(documentId)
                .orElseThrow(() -> new RuntimeException("Document not found"));
        User user = userRepository.findByEmail(userEmail)
                .orElseThrow(() -> new RuntimeException("User not found"));

        // 1. Save user message to database
        ChatMessage userMessage = new ChatMessage();
        userMessage.setDocument(document);
        userMessage.setRole("user");
        userMessage.setSenderEmail(userEmail);
        userMessage.setSenderName(user.getFullName());
        userMessage.setContent(request.getMessage());
        userMessage.setCreatedAt(LocalDateTime.now());
        ChatMessage savedUser = chatMessageRepository.save(userMessage);

        String topicDestination = "/topic/document." + documentId;

        // 2. Broadcast user message to all room members
        messagingTemplate.convertAndSend(topicDestination, new WsChatMessage(
                savedUser.getId(),
                documentId,
                userEmail,
                user.getFullName(),
                request.getMessage(),
                "USER",
                "CHAT",
                savedUser.getCreatedAt()
        ));

        // 3. If AI Mode is enabled, stream AI tokens asynchronously
        if (request.isAiMode()) {
            CompletableFuture.runAsync(() -> streamAiResponse(document, request.getMessage(), topicDestination));
        }
    }

    private void streamAiResponse(Document document, String query, String destination) {
        try {
            // RAG Context Retrieval
            String context = ragService.getRelevantContext(document.getId(), query);
            String prompt = (context != null && !context.isBlank())
                    ? "Relevant Document Excerpts:\n" + context + "\n\nUser Question: " + query
                    : "User Question: " + query;

            String systemPrompt = "You are an AI assistant answering questions based on the provided document.";

            StringBuilder fullAiResponse = new StringBuilder();

            // Stream each token chunk as it arrives from Groq
            openRouterAiService.streamContent(prompt, systemPrompt, chunk -> {
                fullAiResponse.append(chunk);
                messagingTemplate.convertAndSend(destination, new WsChatMessage(
                        null,
                        document.getId(),
                        "ai@system",
                        "AI Assistant",
                        chunk,
                        "AI",
                        "CHUNK",
                        LocalDateTime.now()
                ));
            });

            // Save final assembled AI response in DB
            ChatMessage aiChatMessage = new ChatMessage();
            aiChatMessage.setDocument(document);
            aiChatMessage.setRole("assistant");
            aiChatMessage.setSenderEmail("ai@system");
            aiChatMessage.setContent(fullAiResponse.toString());
            aiChatMessage.setCreatedAt(LocalDateTime.now());
            ChatMessage savedAi = chatMessageRepository.save(aiChatMessage);

            // Signal stream completion
            messagingTemplate.convertAndSend(destination, new WsChatMessage(
                    savedAi.getId(),
                    document.getId(),
                    "ai@system",
                    "AI Assistant",
                    fullAiResponse.toString(),
                    "AI",
                    "DONE",
                    savedAi.getCreatedAt()
            ));

        } catch (Exception e) {
            logger.error("Error streaming AI response: ", e);
            messagingTemplate.convertAndSend(destination, new WsChatMessage(
                    null,
                    document.getId(),
                    "ai@system",
                    "AI Assistant",
                    "Error generating answer: " + e.getMessage(),
                    "AI",
                    "ERROR",
                    LocalDateTime.now()
            ));
        }
    }
}
```

---

## 3. Frontend Client Integration (React / JS)

```javascript
import { Client } from '@stomp/stompjs';
import SockJS from 'sockjs-client';

export class DocumentChatRoom {
  constructor(documentId, jwtToken, callbacks) {
    this.documentId = documentId;
    this.jwtToken = jwtToken;
    this.onMessage = callbacks.onMessage;       // Regular / completed message
    this.onChunk = callbacks.onChunk;           // Partial token chunk for typing effect
    this.onStreamEnd = callbacks.onStreamEnd;   // Stream done
    
    this.stompClient = new Client({
      webSocketFactory: () => new SockJS('http://localhost:8080/ws'),
      connectHeaders: {
        Authorization: `Bearer ${this.jwtToken}`
      },
      reconnectDelay: 4000,
      heartbeatIncoming: 4000,
      heartbeatOutgoing: 4000,
      onConnect: () => {
        console.log(`Connected to room: document.${this.documentId}`);
        this.stompClient.subscribe(`/topic/document.${this.documentId}`, (message) => {
          const payload = JSON.parse(message.body);
          if (payload.type === 'CHUNK') {
            this.onChunk(payload.content);
          } else if (payload.type === 'DONE') {
            this.onStreamEnd(payload);
          } else {
            this.onMessage(payload);
          }
        });
      }
    });
  }

  connect() { this.stompClient.activate(); }
  disconnect() { this.stompClient.deactivate(); }

  sendMessage(text, isAi = false) {
    this.stompClient.publish({
      destination: `/app/chat.send/${this.documentId}`,
      body: JSON.stringify({ message: text, aiMode: isAi })
    });
  }
}
```
