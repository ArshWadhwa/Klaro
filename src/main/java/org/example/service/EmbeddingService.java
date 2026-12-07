package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import okhttp3.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Embedding service using Google Gemini (gemini-embedding-001, 768-d)
 * with automatic fallback to HuggingFace (mxbai-embed-large-v1) if Gemini key is not set.
 */
@Service
public class EmbeddingService {

    private static final Logger logger = LoggerFactory.getLogger(EmbeddingService.class);

    
    private static final int VECTOR_DIMS = 768;
    private static final String GEMINI_EMBED_URL =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-embedding-001:embedContent";
    private static final String GEMINI_BATCH_URL =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-embedding-001:batchEmbedContents";
    private static final String HF_API_URL =
            "https://router.huggingface.co/hf-inference/models/mixedbread-ai/mxbai-embed-large-v1";

    @Value("${gemini.api.key:}")
    private String geminiApiKey;

    @Value("${huggingface.api.key:}")
    private String hfApiKey;

    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build();

    private final ObjectMapper mapper = new ObjectMapper();

    private boolean isGeminiConfigured() {
        return geminiApiKey != null
                && !geminiApiKey.isBlank()
                && !geminiApiKey.contains("your_gemini_api_key");
    }

    /**
     * Warm up embedding provider at startup.
     */
    public void warmupModel() {
        String provider = isGeminiConfigured() ? "Google Gemini (gemini-embedding-001)" : "HuggingFace";
        logger.info("🔥 Warming up {} embedding model...", provider);
        try {
            float[] embedding = getEmbedding("warmup");
            logger.info("✅ {} embedding model ready! Dimensions: {}", provider, embedding.length);
        } catch (Exception e) {
            logger.error("❌ Failed to warmup {} embedding model", provider, e);
        }
    }

    /**
     * Generate a 768-d embedding for a single text.
     */
    public float[] getEmbedding(String text) {
        if (isGeminiConfigured()) {
            try {
                return getGeminiEmbedding(text);
            } catch (Exception e) {
                logger.warn("⚠️ Gemini embedding failed ({}), falling back to HuggingFace...", e.getMessage());
            }
        }
        return getHuggingFaceEmbedding(text);
    }

    /**
     * Generate 768-d embeddings for multiple texts in one batch request.
     */
    public List<float[]> getEmbeddingsBatch(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return new ArrayList<>();
        }
        if (isGeminiConfigured()) {
            try {
                return getGeminiEmbeddingsBatch(texts);
            } catch (Exception e) {
                logger.warn("⚠️ Gemini batch embedding failed ({}), falling back to HuggingFace...", e.getMessage());
            }
        }
        return getHuggingFaceEmbeddingsBatch(texts);
    }

    private float[] getGeminiEmbedding(String text) throws IOException {
        ObjectNode bodyJson = buildGeminiRequestNode(text);
        Request request = new Request.Builder()
                .url(GEMINI_EMBED_URL)
                .header("x-goog-api-key", geminiApiKey.trim())
                .post(RequestBody.create(mapper.writeValueAsString(bodyJson), MediaType.get("application/json")))
                .build();

        try (Response response = client.newCall(request).execute()) {
            String responseBody = response.body() != null ? response.body().string() : "";
            if (!response.isSuccessful()) {
                throw new IOException("Gemini HTTP " + response.code() + ": " + responseBody);
            }
            JsonNode values = mapper.readTree(responseBody).path("embedding").path("values");
            if (!values.isArray() || values.isEmpty()) {
                throw new IOException("Empty embedding values from Gemini: " + responseBody);
            }
            return parseVector(values);
        }
    }

    private List<float[]> getGeminiEmbeddingsBatch(List<String> texts) throws IOException {
        ObjectNode root = mapper.createObjectNode();
        ArrayNode requests = root.putArray("requests");
        for (String text : texts) {
            requests.add(buildGeminiRequestNode(text));
        }

        Request request = new Request.Builder()
                .url(GEMINI_BATCH_URL)
                .header("x-goog-api-key", geminiApiKey.trim())
                .post(RequestBody.create(mapper.writeValueAsString(root), MediaType.get("application/json")))
                .build();

        try (Response response = client.newCall(request).execute()) {
            String responseBody = response.body() != null ? response.body().string() : "";
            if (!response.isSuccessful()) {
                throw new IOException("Gemini batch HTTP " + response.code() + ": " + responseBody);
            }
            JsonNode embeddingsNode = mapper.readTree(responseBody).path("embeddings");
            if (!embeddingsNode.isArray()) {
                throw new IOException("Unexpected Gemini batch response: " + responseBody);
            }
            List<float[]> results = new ArrayList<>(embeddingsNode.size());
            for (JsonNode item : embeddingsNode) {
                results.add(parseVector(item.path("values")));
            }
            logger.info("✅ Generated {} embeddings via Gemini (768-d)", results.size());
            return results;
        }
    }

    private ObjectNode buildGeminiRequestNode(String text) {
        ObjectNode req = mapper.createObjectNode();
        req.put("model", "models/gemini-embedding-001");
        req.put("outputDimensionality", VECTOR_DIMS);
        ObjectNode content = req.putObject("content");
        ArrayNode parts = content.putArray("parts");
        parts.addObject().put("text", text);
        return req;
    }

    private float[] getHuggingFaceEmbedding(String text) {
        int maxRetries = 5;
        int attempt = 0;

        while (attempt < maxRetries) {
            try {
                String requestJson = "{\"inputs\":" + mapper.writeValueAsString(text) + "}";
                RequestBody body = RequestBody.create(requestJson, MediaType.get("application/json"));
                Request request = new Request.Builder()
                        .url(HF_API_URL)
                        .header("Authorization", "Bearer " + hfApiKey)
                        .post(body)
                        .build();

                try (Response response = client.newCall(request).execute()) {
                    String responseBody = response.body() != null ? response.body().string() : "";
                    if (!response.isSuccessful()) {
                        if (shouldRetryHfLoading(responseBody, attempt, maxRetries)) {
                            attempt++;
                            continue;
                        }
                        throw new RuntimeException("HuggingFace API failed: " + responseBody);
                    }

                    JsonNode rootNode = mapper.readTree(responseBody);
                    if (rootNode.isArray()) {
                        return parseVector(rootNode);
                    }
                    throw new RuntimeException("Unexpected response format from HuggingFace: " + responseBody);
                }
            } catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                throw new RuntimeException("Embedding generation failed", e);
            }
        }
        throw new RuntimeException("HuggingFace model failed to load after multiple retries");
    }

    private List<float[]> getHuggingFaceEmbeddingsBatch(List<String> texts) {
        int maxRetries = 5;
        int attempt = 0;

        while (attempt < maxRetries) {
            try {
                String requestJson = "{\"inputs\":" + mapper.writeValueAsString(texts) + "}";
                RequestBody body = RequestBody.create(requestJson, MediaType.get("application/json"));
                Request request = new Request.Builder()
                        .url(HF_API_URL)
                        .header("Authorization", "Bearer " + hfApiKey)
                        .post(body)
                        .build();

                try (Response response = client.newCall(request).execute()) {
                    String responseBody = response.body() != null ? response.body().string() : "";
                    if (!response.isSuccessful()) {
                        if (shouldRetryHfLoading(responseBody, attempt, maxRetries)) {
                            attempt++;
                            continue;
                        }
                        throw new RuntimeException("HuggingFace API failed: " + responseBody);
                    }

                    JsonNode rootNode = mapper.readTree(responseBody);
                    if (rootNode.isArray()) {
                        List<float[]> embeddings = new ArrayList<>(rootNode.size());
                        for (int i = 0; i < rootNode.size(); i++) {
                            embeddings.add(parseVector(rootNode.get(i)));
                        }
                        logger.info("✅ Generated {} embeddings via HuggingFace ({}-d)", embeddings.size(), VECTOR_DIMS);
                        return embeddings;
                    }
                    throw new RuntimeException("Unexpected response format from HuggingFace: " + responseBody);
                }
            } catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                throw new RuntimeException("Embedding batch generation failed", e);
            }
        }
        throw new RuntimeException("HuggingFace model failed to load after multiple retries");
    }

    private boolean shouldRetryHfLoading(String responseBody, int attempt, int maxRetries)
            throws IOException, InterruptedException {
        JsonNode rootNode = mapper.readTree(responseBody);
        if (rootNode.has("error") && rootNode.get("error").asText().contains("loading")) {
            double estimatedTime = rootNode.has("estimated_time") ? rootNode.get("estimated_time").asDouble() : 5.0;
            logger.warn("⏳ HuggingFace model loading. Retrying in {}s ({}/{})", estimatedTime, attempt + 1, maxRetries);
            Thread.sleep((long) (estimatedTime * 1000));
            return true;
        }
        return false;
    }

    private float[] parseVector(JsonNode arrayNode) {
        int dims = Math.min(arrayNode.size(), VECTOR_DIMS);
        float[] embedding = new float[dims];
        for (int i = 0; i < dims; i++) {
            embedding[i] = (float) arrayNode.get(i).asDouble();
        }
        return embedding;
    }

    /**
     * Serialize embedding to JSON.
     */
    public String serializeEmbedding(float[] embedding) {
        try {
            return mapper.writeValueAsString(embedding);
        } catch (Exception e) {
            throw new RuntimeException("Failed to serialize embedding", e);
        }
    }

    /**
     * Deserialize embedding JSON.
     */
    public float[] deserializeEmbedding(String json) {
        try {
            JsonNode node = mapper.readTree(json);
            float[] embedding = new float[node.size()];
            for (int i = 0; i < node.size(); i++) {
                embedding[i] = (float) node.get(i).asDouble();
            }
            return embedding;
        } catch (Exception e) {
            throw new RuntimeException("Failed to deserialize embedding", e);
        }
    }

    /**
     * Cosine similarity between vectors.
     */
    public double cosineSimilarity(float[] vecA, float[] vecB) {
        if (vecA.length != vecB.length) {
            throw new IllegalArgumentException("Vectors must be same length");
        }
        double dotProduct = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < vecA.length; i++) {
            dotProduct += vecA[i] * vecB[i];
            normA += vecA[i] * vecA[i];
            normB += vecB[i] * vecB[i];
        }
        if (normA == 0 || normB == 0) {
            return 0.0;
        }
        return dotProduct / (Math.sqrt(normA) * Math.sqrt(normB));
    }
}
