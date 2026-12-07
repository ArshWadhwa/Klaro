package org.example.security;

import org.example.entity.Document;
import org.example.entity.Role;
import org.example.entity.User;
import org.example.repository.DocumentRepository;
import org.example.repository.ProjectRepository;
import org.example.repository.UserRepository;
import org.example.service.AuthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

import java.security.Principal;
import java.util.Collections;

@Component
public class WebSocketAuthInterceptor implements ChannelInterceptor {

    private static final Logger logger = LoggerFactory.getLogger(WebSocketAuthInterceptor.class);
    private static final String DOC_TOPIC_PREFIX = "/topic/document.";

    private final AuthService authService;
    private final DocumentRepository documentRepository;
    private final UserRepository userRepository;
    private final ProjectRepository projectRepository;

    public WebSocketAuthInterceptor(
            AuthService authService,
            DocumentRepository documentRepository,
            UserRepository userRepository,
            ProjectRepository projectRepository
    ) {
        this.authService = authService;
        this.documentRepository = documentRepository;
        this.userRepository = userRepository;
        this.projectRepository = projectRepository;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null) {
            return message;
        }

        if (StompCommand.CONNECT.equals(accessor.getCommand())) {
            String authHeader = accessor.getFirstNativeHeader("Authorization");
            if (authHeader != null && authHeader.startsWith("Bearer ")) {
                String token = authHeader.substring(7);
                try {
                    String email = authService.getEmailFromToken(token);
                    String role = authService.getRoleFromToken(token);
                    String authority = (role != null && !role.isBlank()) ? role : "ROLE_USER";

                    UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                            email,
                            null,
                            Collections.singletonList(new SimpleGrantedAuthority(authority))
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
        } else if (StompCommand.SUBSCRIBE.equals(accessor.getCommand())) {
            String destination = accessor.getDestination();
            if (destination != null && destination.startsWith(DOC_TOPIC_PREFIX)) {
                verifyDocumentTopicAccess(accessor.getUser(), destination);
            }
        }

        return message;
    }

    private void verifyDocumentTopicAccess(Principal principal, String destination) {
        if (principal == null) {
            throw new IllegalArgumentException("Unauthenticated WebSocket subscription rejected");
        }

        String rawId = destination.substring(DOC_TOPIC_PREFIX.length());
        Long documentId;
        try {
            documentId = Long.parseLong(rawId);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid document topic: " + destination);
        }

        User user = userRepository.findByEmail(principal.getName())
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        Document document = documentRepository.findById(documentId)
                .orElseThrow(() -> new IllegalArgumentException("Document not found"));

        boolean hasAccess = user.getRole() == Role.ROLE_ADMIN
                || (document.getUploadedBy() != null && document.getUploadedBy().getId().equals(user.getId()))
                || (document.getProject() != null
                        && projectRepository.userHasAccessToProject(document.getProject().getId(), user.getId()));

        if (!hasAccess) {
            logger.warn("🚫 Rejected unauthorized SUBSCRIBE to {} by {}", destination, principal.getName());
            throw new IllegalArgumentException("Access denied to document room");
        }
    }
}
