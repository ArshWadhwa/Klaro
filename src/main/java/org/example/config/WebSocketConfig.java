package org.example.config;

import org.example.security.WebSocketAuthInterceptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final WebSocketAuthInterceptor authInterceptor;

    public WebSocketConfig(WebSocketAuthInterceptor authInterceptor) {
        this.authInterceptor = authInterceptor;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        // In-memory broker for document room topics and user queues
        // for user queries,docs room topics
        config.enableSimpleBroker("/topic", "/queue");
        // Destination prefix for controller @MessageMapping methods
        config.setApplicationDestinationPrefixes("/app");
        // Destination prefix for private user messages
        config.setUserDestinationPrefix("/user");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        // Raw native WebSocket endpoint (production — works on Render, Netlify, Vercel)
        registry.addEndpoint("/ws-native")
                .setAllowedOriginPatterns("*");

        // SockJS fallback endpoint (local development / legacy browser support)
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns("*")
                .withSockJS();
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        // Authenticate STOMP CONNECT frames with JWT
        registration.interceptors(authInterceptor);
    }

    @Override
    public void configureWebSocketTransport(org.springframework.web.socket.config.annotation.WebSocketTransportRegistration registration) {
        registration.setMessageSizeLimit(512 * 1024); // 512KB
        registration.setSendBufferSizeLimit(1024 * 1024); // 1MB buffer for rapid token streaming
        registration.setSendTimeLimit(20000); // 20s send timeout
    }
}
