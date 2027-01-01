package com.example.verified.app;

import com.example.verified.spec.AgentActionSpec;
import com.example.verified.spec.ApprovalEffect;
import com.example.verified.spec.ApprovalState;
import com.example.verified.spec.Reviewer;
import com.example.verified.temporal.AgentActionWorkflow;
import com.example.verified.temporal.AgentActionWorkflowImpl;
import com.example.verified.temporal.ApprovalRequest;
import com.example.verified.temporal.SimulatedToolActivitiesImpl;
import com.example.verified.temporal.SimulatedToolActivitiesImpl.FaultMode;
import com.example.verified.temporal.SimulatedToolActivitiesImpl.TargetRecord;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowNotFoundException;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowQueryException;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import io.temporal.testing.TestEnvironmentOptions;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.Worker;
import io.temporal.worker.WorkerFactory;
import io.verity4j.core.effect.ObservedStep;
import io.verity4j.core.engine.JavaModelChecker;
import io.verity4j.core.engine.TraceConformanceVerifier;
import io.verity4j.core.engine.VerificationOptions;
import io.verity4j.core.engine.VerificationReport;
import io.verity4j.temporal.ObservedTransition;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minimal local HTTP server + Temporal Worker serving a single-page UI
 * with live {@code <1ms} in-memory StateGraph conformance verification.
 */
public final class DemoApp {

    public static final String TASK_QUEUE = "verified-agent-approval-demo";

    private static final String INDEX_RESOURCE_PATH = "/web/index.html";
    private static final int MAX_REQUEST_BODY_BYTES = 64 * 1024;
    private static final long STARTUP_POLL_TIMEOUT_MS = 5_000L;
    private static final long SIGNAL_POLL_TIMEOUT_MS = 3_000L;
    private static final long POLL_INTERVAL_MS = 10L;

    private final WorkflowClient client;
    private final SimulatedToolActivitiesImpl activities;
    private final VerificationReport<ApprovalState> verifiedReport;
    private final AgentActionSpec spec = new AgentActionSpec();
    private final String temporalMode;
    private final String mermaidDiagram;
    private final String graphFingerprint;
    private final int symmetryReducedStates;
    private final byte[] indexHtmlBytes;
    private final ObjectMapper mapper = new ObjectMapper();

    private final Set<String> knownWorkflowIds = ConcurrentHashMap.newKeySet();
    private final CopyOnWriteArrayList<String> workflowOrder = new CopyOnWriteArrayList<>();
    private final ConcurrentHashMap<String, WorkflowMeta> workflowMetadata = new ConcurrentHashMap<>();
    private final AtomicInteger idSequence = new AtomicInteger(0);

    private record WorkflowMeta(String actionType, FaultMode faultMode) {}

    private static final class PayloadTooLargeException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        PayloadTooLargeException(String message) {
            super(message);
        }
    }

    public DemoApp(
            WorkflowClient client,
            SimulatedToolActivitiesImpl activities,
            VerificationReport<ApprovalState> verifiedReport,
            String temporalMode) {
        this(
                client,
                activities,
                verifiedReport,
                temporalMode,
                JavaModelChecker.verify(
                                new AgentActionSpec(),
                                VerificationOptions.defaults().withSymmetryReduction(true))
                        .distinctStates());
    }

    public DemoApp(
            WorkflowClient client,
            SimulatedToolActivitiesImpl activities,
            VerificationReport<ApprovalState> verifiedReport,
            String temporalMode,
            int symmetryReducedStates) {
        this.client = Objects.requireNonNull(client, "client must not be null");
        this.activities = Objects.requireNonNull(activities, "activities must not be null");
        this.verifiedReport = Objects.requireNonNull(verifiedReport, "verifiedReport must not be null");
        this.temporalMode = temporalMode == null || temporalMode.isBlank()
                ? "Embedded Temporal"
                : temporalMode;
        this.mermaidDiagram = verifiedReport.graph().toMermaidDiagram();
        this.graphFingerprint = verifiedReport.graphFingerprint();
        this.symmetryReducedStates = symmetryReducedStates;
        this.indexHtmlBytes = loadIndexHtml();
    }

    public static void main(String[] args) throws Exception {
        int port = 8080;
        String temporalAddress = null;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--port".equals(arg) && i + 1 < args.length) {
                port = Integer.parseInt(args[++i]);
            } else if (arg.startsWith("--port=")) {
                port = Integer.parseInt(arg.substring("--port=".length()));
            } else if ("--temporal-address".equals(arg) && i + 1 < args.length) {
                temporalAddress = args[++i];
            } else if (arg.startsWith("--temporal-address=")) {
                temporalAddress = arg.substring("--temporal-address=".length());
            } else {
                throw new IllegalArgumentException(
                        "Unsupported argument: " + arg
                                + " (supported: --port <port>, --temporal-address <host:port>)");
            }
        }

        VerificationReport<ApprovalState> verifiedReport =
                JavaModelChecker.verify(new AgentActionSpec());
        verifiedReport.assertPassed();
        int symmetryReducedStates = JavaModelChecker.verify(
                        new AgentActionSpec(),
                        VerificationOptions.defaults().withSymmetryReduction(true))
                .distinctStates();
        System.out.println("[VERIFIED] " + verifiedReport.summary());

        SimulatedToolActivitiesImpl activities = new SimulatedToolActivitiesImpl();
        AutoCloseable temporalShutdown;
        WorkflowClient client;
        String mode;

        if (temporalAddress == null || temporalAddress.isBlank()) {
            TestWorkflowEnvironment env = TestWorkflowEnvironment.newInstance(
                    TestEnvironmentOptions.newBuilder()
                            .setUseTimeskipping(false)
                            .build());
            Worker worker = env.newWorker(TASK_QUEUE);
            worker.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            env.start();
            client = env.getWorkflowClient();
            mode = "Embedded Temporal (Real-Time)";
            temporalShutdown = env::close;
        } else {
            WorkflowServiceStubs service = WorkflowServiceStubs.newServiceStubs(
                    WorkflowServiceStubsOptions.newBuilder()
                            .setTarget(temporalAddress)
                            .build());
            client = WorkflowClient.newInstance(service);
            WorkerFactory factory = WorkerFactory.newInstance(client);
            Worker worker = factory.newWorker(TASK_QUEUE);
            worker.registerWorkflowImplementationTypes(AgentActionWorkflowImpl.class);
            worker.registerActivitiesImplementations(activities);
            factory.start();
            mode = "External Temporal (" + temporalAddress + ")";
            temporalShutdown = () -> {
                factory.shutdown();
                service.shutdown();
            };
        }

        DemoApp app = new DemoApp(client, activities, verifiedReport, mode, symmetryReducedStates);
        HttpServer server = app.startHttpServer(port);
        int actualPort = server.getAddress().getPort();
        System.out.println("[DEMO] Mode: " + mode);
        System.out.println("[DEMO] UI ready at http://127.0.0.1:" + actualPort);

        CountDownLatch shutdownLatch = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(1);
            try {
                temporalShutdown.close();
            } catch (Exception ignored) {
                // Best-effort cleanup during JVM shutdown
            }
            shutdownLatch.countDown();
        }, "demo-app-shutdown"));

        shutdownLatch.await();
    }

    public HttpServer startHttpServer(int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/", this::handleRoot);
        server.createContext("/api/workflows", this::handleWorkflowsApi);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        return server;
    }

    private void handleRoot(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            if (!"/".equals(path) && !"/index.html".equals(path)) {
                sendJson(exchange, 404, Map.of("error", "Not found: " + path));
                return;
            }
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, Map.of("error", "Method not allowed"));
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, indexHtmlBytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(indexHtmlBytes);
            }
        } catch (Exception e) {
            sendJson(exchange, 500, Map.of("error", safeMessage(e)));
        } finally {
            exchange.close();
        }
    }

    private void handleWorkflowsApi(HttpExchange exchange) throws IOException {
        try {
            String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
            String rawPath = exchange.getRequestURI().getRawPath();
            String normalized = rawPath.endsWith("/") && rawPath.length() > 1
                    ? rawPath.substring(0, rawPath.length() - 1)
                    : rawPath;

            if ("/api/workflows".equals(normalized)) {
                if ("GET".equals(method)) {
                    handleListWorkflows(exchange);
                } else if ("POST".equals(method)) {
                    handleCreateWorkflow(exchange);
                } else {
                    sendJson(exchange, 405, Map.of("error", "Method not allowed: " + method));
                }
                return;
            }

            if (!normalized.startsWith("/api/workflows/")) {
                sendJson(exchange, 404, Map.of("error", "Not found: " + rawPath));
                return;
            }

            String remainder = normalized.substring("/api/workflows/".length());
            String[] segments = remainder.split("/", -1);
            if (segments.length == 0 || segments[0].isBlank()) {
                sendJson(exchange, 404, Map.of("error", "Missing workflowId"));
                return;
            }

            String workflowId = URLDecoder.decode(segments[0], StandardCharsets.UTF_8);
            if (!knownWorkflowIds.contains(workflowId)) {
                sendJson(exchange, 404, Map.of("error", "Workflow not found: " + workflowId));
                return;
            }

            if (segments.length == 1) {
                if ("GET".equals(method)) {
                    handleGetWorkflow(exchange, workflowId);
                } else {
                    sendJson(exchange, 405, Map.of("error", "Method not allowed: " + method));
                }
                return;
            }

            if (segments.length == 2) {
                if (!"POST".equals(method)) {
                    sendJson(exchange, 405, Map.of("error", "Method not allowed: " + method));
                    return;
                }
                String action = segments[1];
                switch (action) {
                    case "approve" -> handleApprove(exchange, workflowId);
                    case "reject" -> handleReject(exchange, workflowId);
                    case "amend" -> handleAmend(exchange, workflowId);
                    case "abort" -> handleAbort(exchange, workflowId);
                    case "verify" -> handleVerify(exchange, workflowId);
                    default -> sendJson(exchange, 404, Map.of("error", "Unknown action: " + action));
                }
                return;
            }

            sendJson(exchange, 404, Map.of("error", "Not found: " + rawPath));
        } catch (PayloadTooLargeException e) {
            sendJson(exchange, 413, Map.of("error", safeMessage(e)));
        } catch (JsonProcessingException e) {
            sendJson(exchange, 400, Map.of("error", "Malformed JSON request: " + safeMessage(e)));
        } catch (IllegalArgumentException e) {
            sendJson(exchange, 400, Map.of("error", safeMessage(e)));
        } catch (WorkflowNotFoundException e) {
            sendJson(exchange, 404, Map.of("error", "Workflow not found: " + safeMessage(e)));
        } catch (Exception e) {
            sendJson(exchange, 500, Map.of("error", safeMessage(e)));
        } finally {
            exchange.close();
        }
    }

    private void handleListWorkflows(HttpExchange exchange) throws IOException {
        List<Map<String, Object>> summaries = new ArrayList<>(workflowOrder.size());
        for (int i = workflowOrder.size() - 1; i >= 0; i--) {
            String workflowId = workflowOrder.get(i);
            WorkflowMeta meta = workflowMetadata.get(workflowId);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("workflowId", workflowId);
            item.put("actionType", meta != null ? meta.actionType() : "AGENT_ACTION");
            item.put("faultMode", meta != null ? meta.faultMode().name() : FaultMode.NORMAL.name());
            try {
                AgentActionWorkflow wf = workflowStub(workflowId);
                ApprovalState state = wf.getState();
                item.put("state", state);
                item.put("planDescription", wf.getPlanDescription());
                item.put("externalTarget", buildExternalTargetMap(workflowId));
            } catch (Exception e) {
                item.put("state", null);
                item.put("queryError", safeMessage(e));
            }
            summaries.add(item);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("mode", temporalMode);
        payload.put("distinctStates", verifiedReport.distinctStates());
        payload.put("totalTransitions", verifiedReport.totalTransitions());
        payload.put("graphFingerprint", graphFingerprint);
        payload.put("symmetryReducedStates", symmetryReducedStates);
        payload.put("workflows", summaries);
        sendJson(exchange, 200, payload);
    }

    private void handleCreateWorkflow(HttpExchange exchange) throws IOException {
        JsonNode body = parseJsonObject(readRequestBody(exchange), false);

        String actionType = readOptionalString(body, "actionType", "PROD_DB_MIGRATION");
        String planDescription = readOptionalString(body, "planDescription", "Migrate production schema");
        String faultModeRaw = readOptionalString(body, "faultMode", FaultMode.NORMAL.name());
        FaultMode faultMode = parseFaultMode(faultModeRaw);
        long executionDelayMs = readOptionalLong(body, "executionDelayMs", 0L, 0L);
        long escalationTimeoutSeconds = readOptionalLong(body, "escalationTimeoutSeconds", 30L, 1L);
        long expiryTimeoutSeconds = readOptionalLong(body, "expiryTimeoutSeconds", 30L, 1L);
        long postTerminalLingerSeconds = readOptionalLong(body, "postTerminalLingerSeconds", 0L, 0L);

        String workflowId = "wf-"
                + idSequence.incrementAndGet()
                + "-"
                + UUID.randomUUID().toString().substring(0, 6);

        activities.configureFaultMode(workflowId, faultMode, executionDelayMs);

        AgentActionWorkflow wf = client.newWorkflowStub(
                AgentActionWorkflow.class,
                WorkflowOptions.newBuilder()
                        .setTaskQueue(TASK_QUEUE)
                        .setWorkflowId(workflowId)
                        .build());

        ApprovalRequest request = new ApprovalRequest(
                actionType,
                planDescription,
                escalationTimeoutSeconds,
                expiryTimeoutSeconds,
                postTerminalLingerSeconds);

        WorkflowClient.start(wf::run, request);

        waitUntilStarted(wf);

        workflowMetadata.put(workflowId, new WorkflowMeta(actionType, faultMode));
        knownWorkflowIds.add(workflowId);
        workflowOrder.add(workflowId);

        sendJson(exchange, 200, buildWorkflowSnapshot(workflowId, wf));
    }

    private void handleGetWorkflow(HttpExchange exchange, String workflowId) throws IOException {
        AgentActionWorkflow wf = workflowStub(workflowId);
        sendJson(exchange, 200, buildWorkflowSnapshot(workflowId, wf));
    }

    private void handleApprove(HttpExchange exchange, String workflowId) throws IOException {
        JsonNode body = parseJsonObject(readRequestBody(exchange), false);
        Reviewer reviewer = readRequiredReviewer(body);
        int version = readRequiredInt(body, "version");

        AgentActionWorkflow wf = workflowStub(workflowId);
        int prevTraceSize = wf.getObservedTrace().size();
        wf.humanApprove(reviewer, version);
        waitForTraceAdvance(wf, prevTraceSize);
        sendJson(exchange, 200, buildWorkflowSnapshot(workflowId, wf));
    }

    private void handleReject(HttpExchange exchange, String workflowId) throws IOException {
        JsonNode body = parseJsonObject(readRequestBody(exchange), false);
        Reviewer reviewer = readRequiredReviewer(body);
        int version = readRequiredInt(body, "version");

        AgentActionWorkflow wf = workflowStub(workflowId);
        int prevTraceSize = wf.getObservedTrace().size();
        wf.humanReject(reviewer, version);
        waitForTraceAdvance(wf, prevTraceSize);
        sendJson(exchange, 200, buildWorkflowSnapshot(workflowId, wf));
    }

    private void handleAmend(HttpExchange exchange, String workflowId) throws IOException {
        JsonNode body = parseJsonObject(readRequestBody(exchange), true);
        String description = readOptionalString(body, "description", "");

        AgentActionWorkflow wf = workflowStub(workflowId);
        ApprovalState before = wf.getState();
        int prevTraceSize = wf.getObservedTrace().size();
        wf.agentAmendPlan(description);
        if (before != null && !spec.agentAmendPlan(before).isDisabled()) {
            waitForTraceAdvance(wf, prevTraceSize);
        }
        sendJson(exchange, 200, buildWorkflowSnapshot(workflowId, wf));
    }

    private void handleAbort(HttpExchange exchange, String workflowId) throws IOException {
        parseJsonObject(readRequestBody(exchange), true);

        AgentActionWorkflow wf = workflowStub(workflowId);
        int prevTraceSize = wf.getObservedTrace().size();
        wf.operatorAbort();
        waitForTraceAdvance(wf, prevTraceSize);
        sendJson(exchange, 200, buildWorkflowSnapshot(workflowId, wf));
    }

    private void handleVerify(HttpExchange exchange, String workflowId) throws IOException {
        parseJsonObject(readRequestBody(exchange), true);

        AgentActionWorkflow wf = workflowStub(workflowId);
        List<ObservedTransition> rawTrace = wf.getObservedTrace();
        List<ObservedStep<ApprovalState>> steps = new ArrayList<>(rawTrace.size());
        for (ObservedTransition transition : rawTrace) {
            steps.add(transition.toObservedStep(mapper, ApprovalState.class, ApprovalEffect.class));
        }

        long startNanos = System.nanoTime();
        TraceConformanceVerifier.ConformanceResult result = TraceConformanceVerifier.verify(
                verifiedReport.graph(),
                ApprovalState.initial(),
                steps);
        long endNanos = System.nanoTime();
        double verificationMs = (endNanos - startNanos) / 1_000_000.0;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("valid", result.valid());
        payload.put("validatedSteps", result.validatedSteps());
        payload.put("distinctStates", verifiedReport.distinctStates());
        payload.put("totalTransitions", verifiedReport.totalTransitions());
        payload.put("graphFingerprint", graphFingerprint);
        payload.put("symmetryReducedStates", symmetryReducedStates);
        payload.put("verificationMs", verificationMs);
        payload.put("message", result.message());
        payload.put("mermaidDiagram", mermaidDiagram);
        sendJson(exchange, 200, payload);
    }

    private AgentActionWorkflow workflowStub(String workflowId) {
        return client.newWorkflowStub(AgentActionWorkflow.class, workflowId);
    }

    private Map<String, Object> buildWorkflowSnapshot(String workflowId, AgentActionWorkflow wf) {
        ApprovalState state = wf.getState();
        String planDescription = wf.getPlanDescription();
        List<ObservedTransition> rawTrace = wf.getObservedTrace();
        WorkflowMeta meta = workflowMetadata.get(workflowId);

        List<Map<String, Object>> traceItems = new ArrayList<>(rawTrace.size());
        for (int i = 0; i < rawTrace.size(); i++) {
            ObservedTransition t = rawTrace.get(i);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("step", i + 1);
            entry.put("actionName", t.getActionName());
            entry.put("args", t.getArgs());
            entry.put("note", t.getNote());
            try {
                entry.put("state", mapper.readValue(t.getStateJson(), ApprovalState.class));
            } catch (JsonProcessingException e) {
                entry.put("stateJson", t.getStateJson());
            }
            traceItems.add(entry);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("workflowId", workflowId);
        payload.put("mode", temporalMode);
        payload.put("actionType", meta != null ? meta.actionType() : "AGENT_ACTION");
        payload.put("faultMode", meta != null ? meta.faultMode().name() : FaultMode.NORMAL.name());
        payload.put("state", state);
        payload.put("planDescription", planDescription);
        payload.put("externalTarget", buildExternalTargetMap(workflowId));
        payload.put("trace", traceItems);
        return payload;
    }

    private Map<String, Object> buildExternalTargetMap(String workflowId) {
        TargetRecord rec = activities.getTargetRecord(workflowId);
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("state", rec.getState().name());
        target.put("appliedVersion", rec.getAppliedVersion());
        target.put("executeCalls", rec.getExecuteCallCount());
        target.put("probeCalls", rec.getProbeCallCount());
        target.put("compensateCalls", rec.getCompensateCallCount());
        return target;
    }

    private void waitUntilStarted(AgentActionWorkflow wf) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STARTUP_POLL_TIMEOUT_MS);
        while (System.nanoTime() < deadline) {
            try {
                if (wf.getState() != null) {
                    return;
                }
            } catch (WorkflowNotFoundException | WorkflowQueryException ignored) {
                // Workflow task may still be initializing
            }
            sleepQuietly(POLL_INTERVAL_MS);
        }
    }

    private void waitForTraceAdvance(AgentActionWorkflow wf, int previousSize) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SIGNAL_POLL_TIMEOUT_MS);
        while (System.nanoTime() < deadline) {
            try {
                if (wf.getObservedTrace().size() > previousSize) {
                    return;
                }
            } catch (WorkflowQueryException ignored) {
                // Retry query briefly
            }
            sleepQuietly(POLL_INTERVAL_MS);
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String readRequestBody(HttpExchange exchange) throws IOException {
        try (InputStream is = exchange.getRequestBody()) {
            byte[] buf = is.readNBytes(MAX_REQUEST_BODY_BYTES + 1);
            if (buf.length > MAX_REQUEST_BODY_BYTES) {
                throw new PayloadTooLargeException(
                        "Request body exceeds maximum allowed size of " + MAX_REQUEST_BODY_BYTES + " bytes");
            }
            return new String(buf, StandardCharsets.UTF_8);
        }
    }

    private JsonNode parseJsonObject(String rawBody, boolean allowEmpty) throws JsonProcessingException {
        if (rawBody == null || rawBody.isBlank()) {
            if (allowEmpty) {
                return mapper.createObjectNode();
            }
            throw new IllegalArgumentException("Request body must be a JSON object");
        }
        JsonNode node = mapper.readTree(rawBody);
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("Request body must be a JSON object");
        }
        return node;
    }

    private static Reviewer readRequiredReviewer(JsonNode body) {
        JsonNode node = body.get("reviewer");
        if (node == null || !node.isTextual() || node.asText().isBlank()) {
            throw new IllegalArgumentException("Missing or invalid 'reviewer' (expected ALICE, BOB, or SEC_ONCALL)");
        }
        try {
            return Reviewer.valueOf(node.asText().trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "Invalid reviewer '" + node.asText() + "' (expected ALICE, BOB, or SEC_ONCALL)");
        }
    }

    private static int readRequiredInt(JsonNode body, String field) {
        JsonNode node = body.get(field);
        if (node == null || !node.isIntegralNumber()) {
            throw new IllegalArgumentException("Missing or invalid integer field '" + field + "'");
        }
        return node.asInt();
    }

    private static String readOptionalString(JsonNode body, String field, String defaultValue) {
        JsonNode node = body.get(field);
        if (node == null || node.isNull()) {
            return defaultValue;
        }
        if (!node.isTextual()) {
            throw new IllegalArgumentException("Field '" + field + "' must be a string");
        }
        String val = node.asText();
        return val.isBlank() && !defaultValue.isEmpty() ? defaultValue : val;
    }

    private static long readOptionalLong(JsonNode body, String field, long defaultValue, long minValue) {
        JsonNode node = body.get(field);
        if (node == null || node.isNull()) {
            return defaultValue;
        }
        if (!node.isIntegralNumber()) {
            throw new IllegalArgumentException("Field '" + field + "' must be an integer");
        }
        long val = node.asLong();
        if (val < minValue) {
            throw new IllegalArgumentException("Field '" + field + "' must be >= " + minValue);
        }
        return val;
    }

    private static FaultMode parseFaultMode(String raw) {
        try {
            return FaultMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "Invalid faultMode '" + raw + "' (expected NORMAL, TIMEOUT_AFTER_APPLY, "
                            + "TIMEOUT_BEFORE_APPLY, TIMEOUT_BEFORE_APPLY_THEN_SUCCEED, or FAIL_CLEANLY)");
        }
    }

    private void sendJson(HttpExchange exchange, int statusCode, Object payload) throws IOException {
        byte[] bytes = mapper.writeValueAsBytes(payload);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static byte[] loadIndexHtml() {
        try (InputStream is = DemoApp.class.getResourceAsStream(INDEX_RESOURCE_PATH)) {
            if (is == null) {
                throw new IllegalStateException(
                        "Missing classpath resource: " + INDEX_RESOURCE_PATH);
            }
            return is.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load " + INDEX_RESOURCE_PATH, e);
        }
    }

    private static String safeMessage(Throwable t) {
        String msg = t.getMessage();
        return (msg == null || msg.isBlank()) ? t.getClass().getSimpleName() : msg;
    }
}
