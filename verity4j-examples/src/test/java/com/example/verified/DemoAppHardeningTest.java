package com.example.verified;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import io.verity4j.core.engine.VerificationOptions;
import io.verity4j.core.engine.VerificationReport;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * Track A Phase A2 operational hardening tests for DemoApp and SimulatedToolActivitiesImpl (P2-6).
 */
class DemoAppHardeningTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void demoAppRejectsOversizedPayloadWith413AndUsesInjectedSymmetryTelemetry() throws Exception {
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

            VerificationReport<ApprovalState> report = JavaModelChecker.verify(new AgentActionSpec());
            int symStates = JavaModelChecker.verify(
                            new AgentActionSpec(),
                            VerificationOptions.defaults().withSymmetryReduction(true))
                    .distinctStates();

            DemoApp app = new DemoApp(
                    env.getWorkflowClient(), activities, report, "Hardening Test", symStates);
            server = app.startHttpServer(0);
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

            HttpClient http = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();

            // 1. Precomputed symmetry telemetry returned cleanly
            HttpResponse<String> listResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/workflows")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(listResp.statusCode()).isEqualTo(200);
            JsonNode listJson = MAPPER.readTree(listResp.body());
            assertThat(listJson.path("symmetryReducedStates").asInt()).isEqualTo(symStates);

            // 2. Oversized request body (> 64 KiB) rejected with 413 Payload Too Large
            String huge = "{\"planDescription\":\"" + "x".repeat(70_000) + "\"}";
            HttpResponse<String> oversizedResp = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/workflows"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(huge))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(oversizedResp.statusCode()).isEqualTo(413);
            assertThat(MAPPER.readTree(oversizedResp.body()).path("error").asText())
                    .contains("exceeds maximum");
        } finally {
            if (server != null) {
                server.stop(0);
            }
            env.close();
        }
    }

    @Test
    void simulatedToolActivitiesSynchronizesTargetRecordAgainstDuplicateApply() {
        SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
        activities.configureFaultMode("wf-sync", SimulatedToolActivitiesImpl.FaultMode.NORMAL, 0L);

        activities.executeTool("wf-sync", "DEPLOY", "plan", 1, 1, "wf-sync-v1");
        assertThatThrownBy(() -> activities.executeTool("wf-sync", "DEPLOY", "plan", 1, 2, "wf-sync-v1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already Applied");
    }
}
