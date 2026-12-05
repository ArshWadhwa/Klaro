package org.example.group;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ChatRequest {
    private String message;

    @JsonProperty("aiMode")
    @JsonAlias({"isAiMode", "ai_mode"})
    private boolean aiMode;

    @JsonProperty("studyMode")
    @JsonAlias({"study_mode", "mode"})
    private String studyMode;

    @JsonProperty("webSearch")
    @JsonAlias({"web_search"})
    private boolean webSearch;
}