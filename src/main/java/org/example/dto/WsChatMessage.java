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
