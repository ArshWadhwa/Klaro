package org.example.controller;

import org.example.group.AIRequest;
import org.example.group.AIResponse;
import org.example.service.AuthService;
import org.example.service.OpenRouterAiService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/ai")
public class AIController {

    @Autowired private OpenRouterAiService service;
    @Autowired private AuthService authService;

    @PostMapping("/generate")
    public ResponseEntity<?> getAiResponse(
            @RequestBody AIRequest request,
            @RequestHeader("Authorization") String authHeader) {
        try {
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Missing or invalid authorization header");
            }
            // Validate token — will throw if invalid/expired
            authService.getEmailFromToken(authHeader.substring(7));

            AIResponse response = service.generateContent(request);
            return ResponseEntity.ok(response);
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }
}

