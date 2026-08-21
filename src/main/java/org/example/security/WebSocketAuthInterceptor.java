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


    private final AuthService authService;

   public WebSocketAuthInterceptor(AuthService authService) {
        this.authService = authService;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor =
                MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);

        if (accessor != null && StompCommand.CONNECT.equals(accessor.getCommand())) {
            // this means that , it will ask for connection for firwst time initial handshake, after that it will be reparsed , so that cpu overhead na badhe
            String authHeader = accessor.getFirstNativeHeader("Authorization");
            //STOMP headers se Authorization: Bearer <jwtToken> extract karta hai.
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
                    //UsernamePasswordAuthenticationToken create karta hai aur use accessor.setUser(auth) ke zariye WebSocket session ke saath permanently attach kar deta hai.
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
