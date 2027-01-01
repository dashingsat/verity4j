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
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Phase 10 v2 Web API & UI telemetry tests for {@link DemoApp} covering
 * REQ-V2-EX-004 and GATE-V2-10.
 */
class DemoAppTelemetryApiTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");

    @Test
    void apiExposesSha256FingerprintAndSymmetryReducedStates() throws Exception {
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
            String expectedFingerprint = verifiedReport.graphFingerprint();
            assertThat(expectedFingerprint).matches(SHA256_HEX);

            DemoApp app = new DemoApp(
                    env.getWorkflowClient(), activities, verifiedReport, "Test V2 Embedded");
            server = app.startHttpServer(0);
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

            HttpClient http = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();

            // 1. GET / HTML mentions fingerprint & symmetry telemetry, without workflow externalState refs
            HttpResponse<String> indexResp = get(http, baseUrl + "/");
            assertThat(indexResp.statusCode()).isEqualTo(200);
            assertThat(indexResp.headers().firstValue("Content-Type").orElse(""))
                    .containsIgnoringCase("text/html");
            assertThat(indexResp.body())
                    .containsIgnoringCase("fingerprint")
                    .containsIgnoringCase("symmetry")
                    .doesNotContain("st.externalState")
                    .doesNotContain("rs.externalState")
                    .doesNotContain("#stExt");

            // 2. GET /api/workflows exposes graphFingerprint & symmetryReducedStates + v1 fields
            HttpResponse<String> listResp = get(http, baseUrl + "/api/workflows");
            assertThat(listResp.statusCode()).isEqualTo(200);
            JsonNode listJson = MAPPER.readTree(listResp.body());

            assertThat(listJson.path("mode").asText()).isEqualTo("Test V2 Embedded");
            assertThat(listJson.path("distinctStates").asInt()).isEqualTo(146);
            assertThat(listJson.path("totalTransitions").asInt()).isGreaterThan(0);
            assertThat(listJson.path("workflows").isArray()).isTrue();

            String listFingerprint = listJson.path("graphFingerprint").asText();
            assertThat(listFingerprint)
                    .matches(SHA256_HEX)
                    .isEqualTo(expectedFingerprint);

            assertThat(listJson.has("symmetryReducedStates")).isTrue();
            int listSymStates = listJson.path("symmetryReducedStates").asInt();
            assertThat(listSymStates)
                    .as("symmetryReducedStates must be strictly between 0 and 146")
                    .isGreaterThan(0)
                    .isLessThan(146);

            // 3. Create & complete a workflow, then POST /api/workflows/{id}/verify
            HttpResponse<String> createResp = postJson(
                    http,
                    baseUrl + "/api/workflows",
                    """
                    {
                      "actionType": "DEPLOY_V2",
                      "planDescription": "Verify SHA-256 fingerprint & symmetry telemetry",
                      "faultMode": "NORMAL",
                      "executionDelayMs": 0,
                      "escalationTimeoutSeconds": 30,
                      "expiryTimeoutSeconds": 30
                    }
                    """);
            assertThat(createResp.statusCode()).isEqualTo(200);
            String workflowId = MAPPER.readTree(createResp.body()).path("workflowId").asText();
            assertThat(workflowId).isNotBlank();

            assertThat(postJson(
                            http,
                            baseUrl + "/api/workflows/" + workflowId + "/approve",
                            """
                            {"reviewer":"BOB","version":1}
                            """)
                    .statusCode())
                    .isEqualTo(200);
            assertThat(postJson(
                            http,
                            baseUrl + "/api/workflows/" + workflowId + "/approve",
                            """
                            {"reviewer":"ALICE","version":1}
                            """)
                    .statusCode())
                    .isEqualTo(200);

            JsonNode completedSnapshot = pollUntilPhase(
                    http, baseUrl + "/api/workflows/" + workflowId, "Completed", Duration.ofSeconds(10));
            assertThat(completedSnapshot.path("state").has("externalState")).isFalse();
            assertThat(completedSnapshot.path("externalTarget").path("state").asText()).isEqualTo("Applied");

            // Warm-up + timed verify call
            HttpResponse<String> warmup =
                    postJson(http, baseUrl + "/api/workflows/" + workflowId + "/verify", "{}");
            assertThat(warmup.statusCode()).isEqualTo(200);
            assertThat(MAPPER.readTree(warmup.body()).path("valid").asBoolean()).isTrue();

            HttpResponse<String> verifyResp =
                    postJson(http, baseUrl + "/api/workflows/" + workflowId + "/verify", "{}");
            assertThat(verifyResp.statusCode()).isEqualTo(200);
            JsonNode verifyJson = MAPPER.readTree(verifyResp.body());

            // All v1 fields preserved + warmed < 1.0 ms
            assertThat(verifyJson.path("valid").asBoolean()).isTrue();
            assertThat(verifyJson.path("validatedSteps").asInt()).isGreaterThanOrEqualTo(3);
            assertThat(verifyJson.path("distinctStates").asInt()).isEqualTo(146);
            assertThat(verifyJson.path("totalTransitions").asInt()).isGreaterThan(0);
            assertThat(verifyJson.path("verificationMs").isNumber()).isTrue();
            assertThat(verifyJson.path("verificationMs").asDouble())
                    .isGreaterThanOrEqualTo(0.0)
                    .isLessThan(1.0);
            assertThat(verifyJson.path("mermaidDiagram").asText()).startsWith("stateDiagram-v2");
            assertThat(verifyJson.path("message").asText()).isNotBlank();

            // V2 telemetry fields
            String verifyFingerprint = verifyJson.path("graphFingerprint").asText();
            assertThat(verifyFingerprint)
                    .matches(SHA256_HEX)
                    .isEqualTo(expectedFingerprint);
            assertThat(verifyJson.has("symmetryReducedStates")).isTrue();
            int verifySymStates = verifyJson.path("symmetryReducedStates").asInt();
            assertThat(verifySymStates)
                    .isGreaterThan(0)
                    .isLessThan(146)
                    .isEqualTo(listSymStates);
        } finally {
            if (server != null) {
                server.stop(0);
            }
            env.close();
        }
    }

    @Test
    void demoAppFourArgConstructorAndErrorPathsWorkCleanly() throws Exception {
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

            // Existing 4-arg v1 constructor works cleanly and serves v2 telemetry
            DemoApp app = new DemoApp(
                    env.getWorkflowClient(), activities, verifiedReport, "Compat Mode");
            server = app.startHttpServer(0);
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

            HttpClient http = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();

            HttpResponse<String> listResp = get(http, baseUrl + "/api/workflows");
            assertThat(listResp.statusCode()).isEqualTo(200);
            JsonNode listJson = MAPPER.readTree(listResp.body());
            assertThat(listJson.path("graphFingerprint").asText())
                    .matches(SHA256_HEX)
                    .isEqualTo(verifiedReport.graphFingerprint());
            assertThat(listJson.path("symmetryReducedStates").asInt())
                    .isGreaterThan(0)
                    .isLessThan(146);

            // Unknown workflow /verify returns HTTP 404 without leaking stack traces
            HttpResponse<String> unknownVerify =
                    postJson(http, baseUrl + "/api/workflows/unknown-v2/verify", "{}");
            assertThat(unknownVerify.statusCode()).isEqualTo(404);
            String body = unknownVerify.body();
            JsonNode errJson = MAPPER.readTree(body);
            assertThat(errJson.path("error").asText()).isNotBlank();
            assertThat(body)
                    .doesNotContain("at com.example.")
                    .doesNotContain("at java.")
                    .doesNotContain("Exception:");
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
}
