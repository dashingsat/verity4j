package com.example.verified;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.verified.app.DemoApp;
import com.example.verified.spec.AgentActionSpec;
import com.example.verified.spec.ApprovalState;
import com.example.verified.temporal.AgentActionWorkflowImpl;
import com.example.verified.temporal.SimulatedToolActivitiesImpl;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.temporal.testing.TestEnvironmentOptions;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.Worker;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.VerificationReport;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * End-to-end HTTP API and live StateGraph verification tests for {@link DemoApp}
 * covering REQ-EX-009 (positive & negative) and GATE-06 (<1ms live conformance latency).
 */
class DemoAppApiTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void webUiRunsScenarioAndPassesLiveStateGraphVerify() throws Exception {
        TestWorkflowEnvironment env = TestWorkflowEnvironment.newInstance(
                TestEnvironmentOptions.newBuilder()
                        .setUseTimeskipping(false)
                        .build());
        HttpServer server = null;
        try {
            SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
            Worker worker = env.newWorker(DemoApp.TASK_QUEUE);
            worker.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            env.start();

            VerificationReport<ApprovalState> verifiedReport =
                    JavaModelChecker.verify(new AgentActionSpec());
            assertThat(verifiedReport.passed()).isTrue();

            DemoApp app = new DemoApp(
                    env.getWorkflowClient(), activities, verifiedReport, "Test Embedded");
            server = app.startHttpServer(0);
            int port = server.getAddress().getPort();
            String baseUrl = "http://127.0.0.1:" + port;

            HttpClient http = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();

            // 1. GET / serves HTML UI without workflow-state externalState references
            HttpResponse<String> indexResp = get(http, baseUrl + "/");
            assertThat(indexResp.statusCode()).isEqualTo(200);
            assertThat(indexResp.headers().firstValue("Content-Type").orElse(""))
                    .containsIgnoringCase("text/html");
            assertThat(indexResp.body())
                    .isNotBlank()
                    .contains("AI Agent High-Risk Action Approval")
                    .doesNotContain("st.externalState")
                    .doesNotContain("rs.externalState")
                    .doesNotContain("#stExt")
                    .doesNotContain("StateGraph: 170 states");

            // 2. POST /api/workflows starts workflow with TIMEOUT_AFTER_APPLY fault injection
            String createPayload = """
                    {
                      "actionType": "PROD_DB_MIGRATION",
                      "planDescription": "Drop table",
                      "faultMode": "TIMEOUT_AFTER_APPLY",
                      "executionDelayMs": 50,
                      "escalationTimeoutSeconds": 30,
                      "expiryTimeoutSeconds": 30
                    }
                    """;
            HttpResponse<String> createResp = postJson(http, baseUrl + "/api/workflows", createPayload);
            assertThat(createResp.statusCode()).isEqualTo(200);
            JsonNode created = MAPPER.readTree(createResp.body());
            String workflowId = created.path("workflowId").asText();
            assertThat(workflowId).isNotBlank();
            assertThat(created.path("state").path("phase").asText()).isEqualTo("PendingReview");
            assertThat(created.path("state").has("externalState")).isFalse();
            assertThat(created.path("externalTarget").has("state")).isTrue();

            // 3. GET /api/workflows lists the started workflowId
            HttpResponse<String> listResp = get(http, baseUrl + "/api/workflows");
            assertThat(listResp.statusCode()).isEqualTo(200);
            JsonNode listNode = MAPPER.readTree(listResp.body());
            assertThat(extractWorkflowIds(listNode)).contains(workflowId);

            // 4. Duplicate approval from ALICE on v1 twice -> stays PendingReview with [ALICE]
            String aliceV1 = """
                    {"reviewer":"ALICE","version":1}
                    """;
            HttpResponse<String> approve1 =
                    postJson(http, baseUrl + "/api/workflows/" + workflowId + "/approve", aliceV1);
            assertThat(approve1.statusCode()).isEqualTo(200);
            JsonNode approve1Json = MAPPER.readTree(approve1.body());
            assertThat(approve1Json.path("state").path("phase").asText()).isEqualTo("PendingReview");
            assertThat(extractStringList(approve1Json.path("state").path("approvals")))
                    .containsExactly("ALICE");

            HttpResponse<String> approve1Dup =
                    postJson(http, baseUrl + "/api/workflows/" + workflowId + "/approve", aliceV1);
            assertThat(approve1Dup.statusCode()).isEqualTo(200);
            JsonNode approve1DupJson = MAPPER.readTree(approve1Dup.body());
            assertThat(approve1DupJson.path("state").path("phase").asText()).isEqualTo("PendingReview");
            assertThat(extractStringList(approve1DupJson.path("state").path("approvals")))
                    .containsExactly("ALICE");

            // 5. Amend plan -> version 2, approvals cleared
            HttpResponse<String> amendResp = postJson(
                    http,
                    baseUrl + "/api/workflows/" + workflowId + "/amend",
                    """
                    {"description":"Archive table v2"}
                    """);
            assertThat(amendResp.statusCode()).isEqualTo(200);
            JsonNode amendJson = MAPPER.readTree(amendResp.body());
            assertThat(amendJson.path("state").path("version").asInt()).isEqualTo(2);
            assertThat(extractStringList(amendJson.path("state").path("approvals"))).isEmpty();

            // 6. Stale v1 approval from BOB -> ignored, approvals still empty
            HttpResponse<String> staleBob = postJson(
                    http,
                    baseUrl + "/api/workflows/" + workflowId + "/approve",
                    """
                    {"reviewer":"BOB","version":1}
                    """);
            assertThat(staleBob.statusCode()).isEqualTo(200);
            JsonNode staleBobJson = MAPPER.readTree(staleBob.body());
            assertThat(staleBobJson.path("state").path("phase").asText()).isEqualTo("PendingReview");
            assertThat(staleBobJson.path("state").path("version").asInt()).isEqualTo(2);
            assertThat(extractStringList(staleBobJson.path("state").path("approvals"))).isEmpty();

            // 7. Valid v2 approvals: ALICE + BOB -> poll GET /api/workflows/{id} until Completed
            HttpResponse<String> aliceV2 = postJson(
                    http,
                    baseUrl + "/api/workflows/" + workflowId + "/approve",
                    """
                    {"reviewer":"ALICE","version":2}
                    """);
            assertThat(aliceV2.statusCode()).isEqualTo(200);

            HttpResponse<String> bobV2 = postJson(
                    http,
                    baseUrl + "/api/workflows/" + workflowId + "/approve",
                    """
                    {"reviewer":"BOB","version":2}
                    """);
            assertThat(bobV2.statusCode()).isEqualTo(200);

            JsonNode completedSnapshot = pollUntilPhase(
                    http, baseUrl + "/api/workflows/" + workflowId, "Completed", Duration.ofSeconds(10));
            assertThat(completedSnapshot.path("state").path("phase").asText()).isEqualTo("Completed");
            assertThat(completedSnapshot.path("state").path("version").asInt()).isEqualTo(2);
            assertThat(completedSnapshot.path("state").has("externalState")).isFalse();
            assertThat(completedSnapshot.path("externalTarget").path("state").asText())
                    .isEqualTo("Applied");
            assertThat(completedSnapshot.path("externalTarget").path("executeCalls").asInt())
                    .isEqualTo(1);
            assertThat(completedSnapshot.path("externalTarget").path("probeCalls").asInt())
                    .isEqualTo(1);

            // 8. POST /api/workflows/{id}/verify (warm-up + timed GATE-06 assertion)
            HttpResponse<String> warmupVerify =
                    postJson(http, baseUrl + "/api/workflows/" + workflowId + "/verify", "{}");
            assertThat(warmupVerify.statusCode()).isEqualTo(200);
            JsonNode warmupJson = MAPPER.readTree(warmupVerify.body());
            assertThat(warmupJson.path("valid").asBoolean()).isTrue();

            HttpResponse<String> timedVerify =
                    postJson(http, baseUrl + "/api/workflows/" + workflowId + "/verify", "{}");
            assertThat(timedVerify.statusCode()).isEqualTo(200);
            JsonNode verifyJson = MAPPER.readTree(timedVerify.body());
            assertThat(verifyJson.path("valid").asBoolean()).isTrue();
            assertThat(verifyJson.path("distinctStates").asInt()).isEqualTo(146);
            assertThat(verifyJson.path("totalTransitions").asInt()).isGreaterThan(0);
            assertThat(verifyJson.path("validatedSteps").asInt()).isGreaterThanOrEqualTo(1);
            assertThat(verifyJson.path("verificationMs").isNumber()).isTrue();
            assertThat(verifyJson.path("verificationMs").asDouble())
                    .isGreaterThanOrEqualTo(0.0)
                    .isLessThan(1.0);
            assertThat(verifyJson.path("mermaidDiagram").asText()).startsWith("stateDiagram-v2");
            assertThat(verifyJson.path("message").asText()).isNotBlank();

            // 9. Second workflow -> abort -> Aborted & /verify passes
            HttpResponse<String> create2Resp = postJson(
                    http,
                    baseUrl + "/api/workflows",
                    """
                    {
                      "actionType": "DROP_INDEX",
                      "planDescription": "Drop unused index",
                      "faultMode": "NORMAL",
                      "executionDelayMs": 0,
                      "escalationTimeoutSeconds": 30,
                      "expiryTimeoutSeconds": 30
                    }
                    """);
            assertThat(create2Resp.statusCode()).isEqualTo(200);
            String workflowId2 = MAPPER.readTree(create2Resp.body()).path("workflowId").asText();
            assertThat(workflowId2).isNotBlank().isNotEqualTo(workflowId);

            HttpResponse<String> abortResp =
                    postJson(http, baseUrl + "/api/workflows/" + workflowId2 + "/abort", "{}");
            assertThat(abortResp.statusCode()).isEqualTo(200);
            JsonNode abortJson = MAPPER.readTree(abortResp.body());
            assertThat(abortJson.path("state").path("phase").asText()).isEqualTo("Aborted");
            assertThat(abortJson.path("state").path("abortRequested").asBoolean()).isTrue();

            HttpResponse<String> verify2Resp =
                    postJson(http, baseUrl + "/api/workflows/" + workflowId2 + "/verify", "{}");
            assertThat(verify2Resp.statusCode()).isEqualTo(200);
            JsonNode verify2Json = MAPPER.readTree(verify2Resp.body());
            assertThat(verify2Json.path("valid").asBoolean()).isTrue();
            assertThat(verify2Json.path("distinctStates").asInt()).isEqualTo(146);
            assertThat(verify2Json.path("validatedSteps").asInt()).isGreaterThanOrEqualTo(1);
        } finally {
            if (server != null) {
                server.stop(0);
            }
            env.close();
        }
    }

    @Test
    void rejectsUnknownWorkflowAndInvalidRequests() throws Exception {
        TestWorkflowEnvironment env = TestWorkflowEnvironment.newInstance(
                TestEnvironmentOptions.newBuilder()
                        .setUseTimeskipping(false)
                        .build());
        HttpServer server = null;
        try {
            SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
            Worker worker = env.newWorker(DemoApp.TASK_QUEUE);
            worker.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            env.start();

            VerificationReport<ApprovalState> verifiedReport =
                    JavaModelChecker.verify(new AgentActionSpec());
            assertThat(verifiedReport.passed()).isTrue();

            DemoApp app = new DemoApp(
                    env.getWorkflowClient(), activities, verifiedReport, "Test Embedded");
            server = app.startHttpServer(0);
            int port = server.getAddress().getPort();
            String baseUrl = "http://127.0.0.1:" + port;

            HttpClient http = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();

            // Unknown workflow endpoints must return 404
            assertThat(get(http, baseUrl + "/api/workflows/nonexistent").statusCode())
                    .isEqualTo(404);
            assertThat(postJson(http, baseUrl + "/api/workflows/nonexistent/verify", "{}").statusCode())
                    .isEqualTo(404);
            assertThat(postJson(http, baseUrl + "/api/workflows/nonexistent/abort", "{}").statusCode())
                    .isEqualTo(404);

            // Start a valid workflow to test malformed / invalid signal payloads
            HttpResponse<String> createResp = postJson(
                    http,
                    baseUrl + "/api/workflows",
                    """
                    {
                      "actionType": "ROTATE_SECRET",
                      "planDescription": "Rotate API key",
                      "faultMode": "NORMAL",
                      "executionDelayMs": 0,
                      "escalationTimeoutSeconds": 30,
                      "expiryTimeoutSeconds": 30
                    }
                    """);
            assertThat(createResp.statusCode()).isEqualTo(200);
            String workflowId = MAPPER.readTree(createResp.body()).path("workflowId").asText();
            assertThat(workflowId).isNotBlank();

            // Malformed JSON on approve -> HTTP 400 (never 500)
            HttpResponse<String> badApproveJson =
                    postJson(http, baseUrl + "/api/workflows/" + workflowId + "/approve", "{bad json");
            assertThat(badApproveJson.statusCode()).isEqualTo(400);

            // Invalid reviewer enum value on approve -> HTTP 400
            HttpResponse<String> invalidReviewer = postJson(
                    http,
                    baseUrl + "/api/workflows/" + workflowId + "/approve",
                    """
                    {"reviewer":"NOT_A_REVIEWER","version":1}
                    """);
            assertThat(invalidReviewer.statusCode()).isEqualTo(400);

            // Malformed JSON on workflow creation -> HTTP 400
            HttpResponse<String> badCreateJson =
                    postJson(http, baseUrl + "/api/workflows", "{bad json");
            assertThat(badCreateJson.statusCode()).isEqualTo(400);

            // Server remains healthy and unaffected workflow is still queryable
            HttpResponse<String> stillHealthy = get(http, baseUrl + "/api/workflows/" + workflowId);
            assertThat(stillHealthy.statusCode()).isEqualTo(200);
            assertThat(MAPPER.readTree(stillHealthy.body()).path("state").path("phase").asText())
                    .isEqualTo("PendingReview");
        } finally {
            if (server != null) {
                server.stop(0);
            }
            env.close();
        }
    }

    private static HttpResponse<String> get(HttpClient http, String url) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postJson(HttpClient http, String url, String jsonBody)
            throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode pollUntilPhase(
            HttpClient http, String url, String targetPhase, Duration timeout) throws Exception {
        long deadlineNanos = System.nanoTime() + timeout.toNanos();
        JsonNode latest = null;
        while (System.nanoTime() < deadlineNanos) {
            HttpResponse<String> resp = get(http, url);
            assertThat(resp.statusCode()).isEqualTo(200);
            latest = MAPPER.readTree(resp.body());
            if (targetPhase.equals(latest.path("state").path("phase").asText())) {
                return latest;
            }
            Thread.sleep(50L);
        }
        throw new AssertionError(
                "Timed out waiting for phase " + targetPhase + "; last snapshot: " + latest);
    }

    private static List<String> extractWorkflowIds(JsonNode listNode) {
        JsonNode array = listNode.isArray() ? listNode : listNode.path("workflows");
        assertThat(array.isArray())
                .as("GET /api/workflows response must be a JSON array or contain a 'workflows' array: %s",
                        listNode)
                .isTrue();
        List<String> ids = new ArrayList<>();
        for (JsonNode entry : array) {
            if (entry.isTextual()) {
                ids.add(entry.asText());
            } else if (entry.has("workflowId")) {
                ids.add(entry.path("workflowId").asText());
            }
        }
        return ids;
    }

    private static List<String> extractStringList(JsonNode arrayNode) {
        assertThat(arrayNode.isArray())
                .as("Expected JSON array node but got: %s", arrayNode)
                .isTrue();
        List<String> items = new ArrayList<>();
        for (JsonNode item : arrayNode) {
            items.add(item.asText());
        }
        return items;
    }
}
