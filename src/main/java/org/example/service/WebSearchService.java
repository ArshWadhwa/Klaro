package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import okhttp3.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Lightweight web search service for grounding student Q&A with live sources.
 * Provider order: Tavily -> Brave Search -> Jina Search / DuckDuckGo (no-key fallback).
 */
@Service
public class WebSearchService {

    private static final Logger logger = LoggerFactory.getLogger(WebSearchService.class);

    private static final String TAVILY_URL = "https://api.tavily.com/search";
    private static final String BRAVE_URL = "https://api.search.brave.com/res/v1/web/search";
    private static final String JINA_SEARCH_URL = "https://s.jina.ai/";
    private static final String DDG_URL = "https://api.duckduckgo.com/";

    private static final long CACHE_TTL_SECONDS = 24 * 60 * 60;
    private static final int MAX_CACHE_ENTRIES = 500;
    private static final int DEFAULT_MAX_RESULTS = 4;

    @Value("${tavily.api.key:}")
    private String tavilyApiKey;

    @Value("${brave.api.key:}")
    private String braveApiKey;

    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .build();

    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, CachedResults> cache = new ConcurrentHashMap<>();

    public record SearchResult(String title, String url, String snippet) {}

    private record CachedResults(List<SearchResult> results, Instant cachedAt) {
        boolean isExpired() {
            return Instant.now().isAfter(cachedAt.plusSeconds(CACHE_TTL_SECONDS));
        }
    }

    public List<SearchResult> search(String query) {
        return search(query, DEFAULT_MAX_RESULTS);
    }

    public List<SearchResult> search(String query, int maxResults) {
        if (query == null || query.isBlank()) {
            return Collections.emptyList();
        }

        String normalizedKey = query.trim().toLowerCase(Locale.ROOT) + ":" + maxResults;
        CachedResults cached = cache.get(normalizedKey);
        if (cached != null && !cached.isExpired()) {
            logger.debug("Web search cache hit for query: {}", query);
            return cached.results();
        }

        List<SearchResult> results = Collections.emptyList();

        if (tavilyApiKey != null && !tavilyApiKey.isBlank()) {
            results = tryProvider("Tavily", () -> searchTavily(query, maxResults));
        }
        if (results.isEmpty() && braveApiKey != null && !braveApiKey.isBlank()) {
            results = tryProvider("Brave", () -> searchBrave(query, maxResults));
        }
        if (results.isEmpty()) {
            results = tryProvider("Jina", () -> searchJina(query, maxResults));
        }
        if (results.isEmpty()) {
            results = tryProvider("DuckDuckGo", () -> searchDuckDuckGo(query, maxResults));
        }

        if (!results.isEmpty()) {
            if (cache.size() >= MAX_CACHE_ENTRIES) {
                cache.clear();
            }
            cache.put(normalizedKey, new CachedResults(results, Instant.now()));
        }

        return results;
    }

    public String formatForPrompt(List<SearchResult> results) {
        if (results == null || results.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < results.size(); i++) {
            SearchResult r = results.get(i);
            sb.append("[Web ").append(i + 1).append("] ")
              .append(r.title()).append(" (").append(r.url()).append(")\n")
              .append(r.snippet()).append("\n\n");
        }
        return sb.toString().trim();
    }

    @FunctionalInterface
    private interface SearchSupplier {
        List<SearchResult> get() throws IOException;
    }

    private List<SearchResult> tryProvider(String name, SearchSupplier supplier) {
        try {
            List<SearchResult> res = supplier.get();
            if (!res.isEmpty()) {
                logger.info("Web search via {} returned {} results", name, res.size());
            }
            return res;
        } catch (Exception e) {
            logger.warn("Web search provider {} failed: {}", name, e.getMessage());
            return Collections.emptyList();
        }
    }

    private List<SearchResult> searchTavily(String query, int maxResults) throws IOException {
        ObjectNode bodyJson = mapper.createObjectNode();
        bodyJson.put("api_key", tavilyApiKey.trim());
        bodyJson.put("query", query);
        bodyJson.put("search_depth", "basic");
        bodyJson.put("max_results", maxResults);

        Request request = new Request.Builder()
                .url(TAVILY_URL)
                .post(RequestBody.create(
                        mapper.writeValueAsString(bodyJson),
                        MediaType.get("application/json; charset=utf-8")))
                .build();

        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("Tavily HTTP " + response.code());
            }
            JsonNode root = mapper.readTree(response.body().string());
            List<SearchResult> results = new ArrayList<>();
            for (JsonNode item : root.path("results")) {
                String title = item.path("title").asText("");
                String url = item.path("url").asText("");
                String content = truncate(item.path("content").asText(""), 600);
                if (!url.isBlank() && !content.isBlank()) {
                    results.add(new SearchResult(title, url, content));
                }
            }
            return results;
        }
    }

    private List<SearchResult> searchBrave(String query, int maxResults) throws IOException {
        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
        Request request = new Request.Builder()
                .url(BRAVE_URL + "?q=" + encoded + "&count=" + maxResults)
                .addHeader("Accept", "application/json")
                .addHeader("X-Subscription-Token", braveApiKey.trim())
                .get()
                .build();

        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("Brave HTTP " + response.code());
            }
            JsonNode root = mapper.readTree(response.body().string());
            List<SearchResult> results = new ArrayList<>();
            for (JsonNode item : root.path("web").path("results")) {
                String title = item.path("title").asText("");
                String url = item.path("url").asText("");
                String desc = truncate(item.path("description").asText(""), 600);
                if (!url.isBlank() && !desc.isBlank()) {
                    results.add(new SearchResult(title, url, desc));
                }
            }
            return results;
        }
    }

    private List<SearchResult> searchJina(String query, int maxResults) throws IOException {
        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8).replace("+", "%20");
        Request request = new Request.Builder()
                .url(JINA_SEARCH_URL + encoded)
                .addHeader("Accept", "application/json")
                .addHeader("X-Return-Format", "text")
                .get()
                .build();

        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("Jina HTTP " + response.code());
            }
            JsonNode root = mapper.readTree(response.body().string());
            List<SearchResult> results = new ArrayList<>();
            for (JsonNode item : root.path("data")) {
                if (results.size() >= maxResults) {
                    break;
                }
                String title = item.path("title").asText("");
                String url = item.path("url").asText("");
                String snippet = item.path("description").asText("");
                if (snippet.isBlank()) {
                    snippet = item.path("content").asText("");
                }
                snippet = truncate(snippet, 600);
                if (!url.isBlank() && !snippet.isBlank()) {
                    results.add(new SearchResult(title, url, snippet));
                }
            }
            return results;
        }
    }

    private List<SearchResult> searchDuckDuckGo(String query, int maxResults) throws IOException {
        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
        Request request = new Request.Builder()
                .url(DDG_URL + "?q=" + encoded + "&format=json&no_html=1&skip_disambig=1")
                .addHeader("Accept", "application/json")
                .get()
                .build();

        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("DuckDuckGo HTTP " + response.code());
            }
            JsonNode root = mapper.readTree(response.body().string());
            List<SearchResult> results = new ArrayList<>();

            String abstractText = root.path("AbstractText").asText("");
            String abstractUrl = root.path("AbstractURL").asText("");
            String heading = root.path("Heading").asText("DuckDuckGo Summary");
            if (!abstractText.isBlank() && !abstractUrl.isBlank()) {
                results.add(new SearchResult(heading, abstractUrl, truncate(abstractText, 600)));
            }

            for (JsonNode topic : root.path("RelatedTopics")) {
                if (results.size() >= maxResults) {
                    break;
                }
                String text = topic.path("Text").asText("");
                String url = topic.path("FirstURL").asText("");
                if (!text.isBlank() && !url.isBlank()) {
                    results.add(new SearchResult(truncate(text, 80), url, truncate(text, 600)));
                }
            }
            return results;
        }
    }

    private String truncate(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        String cleaned = text.replaceAll("\\s+", " ").trim();
        return cleaned.length() > maxLen ? cleaned.substring(0, maxLen) + "..." : cleaned;
    }
}
