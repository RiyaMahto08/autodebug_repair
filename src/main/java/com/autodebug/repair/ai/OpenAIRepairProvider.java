package com.autodebug.repair.ai;

import com.autodebug.model.BugIssue;
import com.autodebug.repair.pipeline.RepairContext;
import com.autodebug.repair.pipeline.RepairPlan;
import com.autodebug.util.JavaParserFactory;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ast.CompilationUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Real OpenAI-compatible LLM repair provider configured strictly via environment variables:
 * <ul>
 *   <li>{@code OPENAI_API_KEY} — required API credential (never hardcoded).</li>
 *   <li>{@code OPENAI_MODEL} — optional model name (defaults to {@code gpt-4o-mini}).</li>
 *   <li>{@code OPENAI_BASE_URL} — optional endpoint URL (defaults to {@code https://api.openai.com/v1/chat/completions}).</li>
 * </ul>
 *
 * <p>All proposed Java code is parsed and validated with JavaParser before being returned.
 * If credentials are missing or the API call fails, returns {@link Optional#empty()} honestly
 * without fabricating any AI response.
 */
public class OpenAIRepairProvider implements AIRepairProvider {

    private static final Logger log = LoggerFactory.getLogger(OpenAIRepairProvider.class);

    public static final String ENV_API_KEY = "OPENAI_API_KEY";
    public static final String ENV_MODEL = "OPENAI_MODEL";
    public static final String ENV_BASE_URL = "OPENAI_BASE_URL";

    private static final String DEFAULT_MODEL = "gpt-4o-mini";
    private static final String DEFAULT_URL = "https://api.openai.com/v1/chat/completions";

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient httpClient;
    private final String apiKey;
    private final String model;
    private final String endpointUrl;

    public OpenAIRepairProvider() {
        this(System.getenv(ENV_API_KEY),
                System.getenv(ENV_MODEL),
                System.getenv(ENV_BASE_URL));
    }

    public OpenAIRepairProvider(String apiKey, String model, String endpointUrl) {
        this.apiKey = (apiKey != null && !apiKey.isBlank()) ? apiKey.trim() : null;
        this.model = (model != null && !model.isBlank()) ? model.trim() : DEFAULT_MODEL;
        this.endpointUrl = (endpointUrl != null && !endpointUrl.isBlank()) ? endpointUrl.trim() : DEFAULT_URL;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    @Override
    public String getProviderName() {
        return "OpenAI (" + model + ")";
    }

    @Override
    public boolean isAvailable() {
        return apiKey != null;
    }

    @Override
    public String getUnavailableReason() {
        if (isAvailable()) {
            return null;
        }
        return "AI-powered repair is unavailable: environment variable " + ENV_API_KEY
                + " is not set. Set " + ENV_API_KEY
                + " to enable real LLM repairs; falling back to supported rule-based strategies.";
    }

    @Override
    public Optional<RepairPlan> proposeRepair(RepairContext context) {
        if (context == null || context.issue() == null) {
            return Optional.empty();
        }
        if (!isAvailable()) {
            log.info("{}", getUnavailableReason());
            return Optional.empty();
        }

        BugIssue issue = context.issue();
        String systemPrompt = """
                You are an expert Java 17 debugging and repair engine.
                Analyse the detected issue, root cause, surrounding method, and full class source.
                Return ONLY a valid JSON object (no markdown fences) with exact keys:
                - rootCause: string explaining the root cause
                - proposedSolution: string summarizing the minimal context-aware fix
                - explanation: string explaining why the fix is safe and any assumptions
                - originalCode: string snippet before the fix
                - repairedCode: string snippet after the fix
                - fullClassSource: string containing the complete, compilable repaired Java file
                Do NOT extract arbitrary magic numbers into constants.
                Do NOT invent missing business logic or hide errors silently.
                """;

        String userPrompt = String.format("""
                File: %s
                Line: %d
                Category: %s (%s)
                Severity: %s
                Scanner Diagnosis: %s
                Suggested Fix: %s
                Class: %s | Method: %s (returns %s)
                Responsible Symbol: %s
                Original Snippet:
                %s

                Surrounding Method:
                %s

                Full Class Source:
                %s
                """,
                context.filePath(),
                issue.getLineNumber(),
                issue.getCategory(),
                issue.getIssueType(),
                issue.getSeverity(),
                issue.getDescription(),
                issue.getSuggestedFix() != null ? issue.getSuggestedFix() : "",
                context.className(),
                context.methodName(),
                context.methodReturnType(),
                context.responsibleSymbol(),
                context.originalCode(),
                context.surroundingMethod(),
                context.fullClassSource()
        );

        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("temperature", 0.1);
            body.put("response_format", Map.of("type", "json_object"));
            body.put("messages", List.of(
                    Map.of("role", "system", "content", systemPrompt),
                    Map.of("role", "user", "content", userPrompt)
            ));

            String requestJson = mapper.writeValueAsString(body);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpointUrl))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(60))
                    .POST(HttpRequest.BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("OpenAI API returned HTTP {}: {}", response.statusCode(),
                        response.body() != null && response.body().length() > 300
                                ? response.body().substring(0, 300)
                                : response.body());
                return Optional.empty();
            }

            JsonNode root = mapper.readTree(response.body());
            String content = root.path("choices").path(0).path("message").path("content").asText("");
            if (content.isBlank()) {
                log.warn("OpenAI API returned empty message content");
                return Optional.empty();
            }

            JsonNode planNode = mapper.readTree(content);
            String fullRepaired = planNode.path("fullClassSource").asText("");
            if (fullRepaired.isBlank()) {
                log.warn("OpenAI response did not contain fullClassSource");
                return Optional.empty();
            }

            // Strictly validate AI-generated Java code with JavaParser
            ParseResult<CompilationUnit> parseCheck = JavaParserFactory.createParser().parse(fullRepaired);
            if (!parseCheck.isSuccessful() || parseCheck.getResult().isEmpty()) {
                log.warn("Rejecting AI-proposed repair for issue {}: JavaParser validation failed: {}",
                        issue.getId(), parseCheck.getProblems());
                return Optional.empty();
            }

            if (fullRepaired.trim().equals(context.fullClassSource().trim())) {
                log.info("AI provider returned unchanged source for issue {} — skipping", issue.getId());
                return Optional.empty();
            }

            return Optional.of(new RepairPlan(
                    issue.getId(),
                    context.filePath(),
                    issue.getLineNumber(),
                    issue.getIssueType(),
                    issue.getCategory(),
                    getProviderName(),
                    issue.getDescription(),
                    planNode.path("rootCause").asText(context.rootCause()),
                    planNode.path("proposedSolution").asText("AI-generated context-aware fix"),
                    planNode.path("originalCode").asText(context.originalCode()),
                    planNode.path("repairedCode").asText(fullRepaired),
                    planNode.path("explanation").asText("Proposed by " + getProviderName() + " and syntax-validated by JavaParser."),
                    true,
                    true,
                    true,
                    fullRepaired
            ));
        } catch (Exception ex) {
            log.warn("OpenAI repair request failed for issue {}: {}", issue.getId(), ex.getMessage());
            return Optional.empty();
        }
    }
}
