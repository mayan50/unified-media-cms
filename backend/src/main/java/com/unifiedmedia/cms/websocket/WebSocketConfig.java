package com.unifiedmedia.cms.websocket;

import com.unifiedmedia.cms.auth.AuthService;
import com.unifiedmedia.cms.auth.AuthWebSocketHandshakeInterceptor;
import com.unifiedmedia.cms.auth.AuthWebSocketSessionRegistry;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;

import java.util.UUID;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final AuthWebSocketHandshakeInterceptor authHandshakeInterceptor;
    private final AuthWebSocketSessionRegistry sessionRegistry;
    private final AuthService authService;

    public WebSocketConfig(AuthWebSocketHandshakeInterceptor authHandshakeInterceptor,
                           AuthWebSocketSessionRegistry sessionRegistry, AuthService authService) {
        this.authHandshakeInterceptor = authHandshakeInterceptor;
        this.sessionRegistry = sessionRegistry;
        this.authService = authService;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        config.enableSimpleBroker("/topic");
        config.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .addInterceptors(authHandshakeInterceptor)
                .setAllowedOriginPatterns("*");
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registry) {
        registry.addDecoratorFactory(handler -> new WebSocketHandlerDecorator(handler) {
            @Override
            public void afterConnectionEstablished(WebSocketSession session) throws Exception {
                sessionRegistry.register(session);
                // Register first so a concurrent revocation can see this connection.
                if (session.getAttributes().get(AuthWebSocketSessionRegistry.ATTR_SESSION_ID) instanceof UUID sessionId
                        && !authService.isSessionActive(sessionId)) {
                    sessionRegistry.unregister(session);
                    session.close(CloseStatus.POLICY_VIOLATION);
                    return;
                }
                if (session.isOpen()) super.afterConnectionEstablished(session);
            }

            @Override
            public void afterConnectionClosed(WebSocketSession session, CloseStatus closeStatus) throws Exception {
                sessionRegistry.unregister(session);
                super.afterConnectionClosed(session, closeStatus);
            }
        });
    }
}
