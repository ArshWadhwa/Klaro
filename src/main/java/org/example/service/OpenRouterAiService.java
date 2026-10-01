package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import okhttp3.*;
import org.example.group.AIRequest;
import org.example.group.AIResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

@Service
public class OpenRouterAiService {

    private static final Logger logger = LoggerFactory.getLogger(OpenRouterAiService.class);

    @Value("${openrouter.api.key}")
    private String openRouterApiKey;

    @Value("${openrouter.api.url:https://openrouter.ai/api/v1/chat/completions}")
    private String openRouterApiUrl;

    @Value("${openrouter.site.url:https://klaro.app}")
    private String siteUrl;

    @Value("${openrouter.site.name:Klaro}")
    private String siteName;

    @Value("${ai.max-tokens:4096}")
    private int maxTokens;

    // OpenRouter Free Models — tried in order, first working one wins
    private static final String[] OPENROUTER_MODELS = {
            "z-ai/glm-5.3-flash", // Replaced stealth/ox-alpha
            "nvidia/nemotron-3.5-lightning:free",
            "poolside/laguna-s-2.1:free",
            "meta-llama/llama-3.3-70b-instruct:free",
            "google/gemini-2.5-flash:free", // Updated from experimental
            "deepseek/deepseek-r1:free",
            "meta-llama/llama-3.1-8b-instruct:free",
            "qwen/qwen-2.5-72b-instruct:free",
            "nvidia/nemotron-3-ultra:free" // Updated outdated preview
    };

    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build();

    private final ObjectMapper mapper = new ObjectMapper();

    public AIResponse generateContent(AIRequest request) {
        return generateContent(request.getIssueDescription(),
                "You are a helpful AI assistant. Answer questions based on the provided document context concisely and accurately.");
    }

    public AIResponse generateContent(String userContent, String systemPrompt) {
        Exception lastException = null;

        for (String model : OPENROUTER_MODELS) {
            try {
                logger.info("🤖 Trying OpenRouter model: {}", model);
                String result = callOpenRouter(model, userContent, systemPrompt);
                logger.info("✅ AI response received from OpenRouter model: {}", model);
                return new AIResponse(result);
            } catch (Exception e) {
                logger.warn("⚠️ OpenRouter model {} failed: {} — trying next...", model, e.getMessage());
                lastException = e;
            }
        }

        logger.error("❌ All OpenRouter models failed. Last error: {}",
                lastException != null ? lastException.getMessage() : "unknown");
        return new AIResponse("⚠️ AI service is temporarily unavailable. Please try again in a moment.");
    }

    private String callOpenRouter(String model, String userContent, String systemPrompt) throws IOException {
        ObjectNode root = mapper.createObjectNode();
        root.put("model", model);

        double temp = 0.7;
        if (systemPrompt.contains("exhaustive") || systemPrompt.contains("perfect recall")
                || systemPrompt.contains("precise fact-lookup")) {
            temp = 0.2;
        }
        root.put("temperature", temp);
        root.put("max_tokens", maxTokens);
        root.put("stream", false);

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
                .url(openRouterApiUrl)
                .addHeader("Authorization", "Bearer " + openRouterApiKey)
                .addHeader("HTTP-Referer", siteUrl)
                .addHeader("X-Title", siteName)
                .addHeader("Content-Type", "application/json")
                .post(body)
                .build();

        try (Response response = client.newCall(httpRequest).execute()) {
            ResponseBody responseBodyObj = response.body();
            String responseBody = responseBodyObj != null ? responseBodyObj.string() : "";

            if (!response.isSuccessful()) {
                logger.error("OpenRouter [{}] HTTP {}: {}", model, response.code(), responseBody);
                throw new IOException("HTTP " + response.code() + ": " + responseBody);
            }

            JsonNode rootNode = mapper.readTree(responseBody);

            if (rootNode.has("error")) {
                String errorMsg = rootNode.path("error").path("message").asText(responseBody);
                throw new IOException("OpenRouter API error: " + errorMsg);
            }

            JsonNode choices = rootNode.path("choices");
            if (choices.isMissingNode() || choices.isEmpty()) {
                throw new IOException("No choices in OpenRouter response: " + responseBody);
            }

            String content = choices.get(0).path("message").path("content").asText("");
            if (content.isBlank()) {
                throw new IOException("Empty content from OpenRouter: " + responseBody);
            }

            return content;
        }
    }

    /**
     * Streams LLM token chunks line-by-line from OpenRouter's SSE API.
     */
    public void streamContent(String userContent, String systemPrompt, Consumer<String> chunkConsumer)
            throws IOException {
        Exception lastException = null;

        for (String model : OPENROUTER_MODELS) {
            try {
                logger.info("🤖 Streaming AI response using OpenRouter model: {}", model);
                Map<String, Object> payload = Map.of(
                        "model", model,
                        "temperature", 0.3,
                        "max_tokens", maxTokens,
                        "stream", true,
                        "messages", List.of(
                                Map.of("role", "system", "content", systemPrompt),
                                Map.of("role", "user", "content", userContent)));

                RequestBody body = RequestBody.create(
                        mapper.writeValueAsString(payload),
                        MediaType.get("application/json; charset=utf-8"));

                Request httpRequest = new Request.Builder()
                        .url(openRouterApiUrl)
                        .addHeader("Authorization", "Bearer " + openRouterApiKey)
                        .addHeader("HTTP-Referer", siteUrl)
                        .addHeader("X-Title", siteName)
                        .addHeader("Content-Type", "application/json")
                        .post(body)
                        .build();

                try (Response response = client.newCall(httpRequest).execute()) {
                    if (!response.isSuccessful()) {
                        String errBody = response.body() != null ? response.body().string() : "";
                        throw new IOException("OpenRouter stream HTTP " + response.code() + ": " + errBody);
                    }

                    ResponseBody responseBody = response.body();
                    if (responseBody == null)
                        return;

                    try (BufferedReader reader = new BufferedReader(responseBody.charStream())) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            if (line.startsWith("data: ")) {
                                String data = line.substring(6).trim();
                                if ("[DONE]".equals(data))
                                    break;

                                try {
                                    JsonNode json = mapper.readTree(data);
                                    JsonNode choices = json.path("choices");
                                    if (choices.isArray() && !choices.isEmpty()) {
                                        JsonNode delta = choices.get(0).path("delta");
                                        String chunk = "";
                                        if (delta.has("content")) {
                                            chunk = delta.path("content").asText("");
                                        } else if (delta.has("reasoning")) {
                                            chunk = delta.path("reasoning").asText("");
                                        }
                                        if (!chunk.isEmpty()) {
                                            chunkConsumer.accept(chunk);
                                        }
                                    }
                                } catch (Exception ignored) {
                                }
                            }
                        }
                    }
                }
                // If streaming succeeded, return successfully
                return;
            } catch (Exception e) {
                logger.warn("⚠️ OpenRouter streaming with model {} failed: {} — trying next model...", model,
                        e.getMessage());
                lastException = e;
            }
        }

        if (lastException instanceof IOException) {
            throw (IOException) lastException;
        }
        throw new IOException("All OpenRouter streaming models failed: "
                + (lastException != null ? lastException.getMessage() : "unknown"));
    }
}
