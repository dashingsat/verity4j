package com.example.verified;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.verified.ledger.LedgerRefundSpec.LedgerState;
import com.example.verified.testspecs.LedgerRefundBuggySpec;
import io.verity4j.core.engine.Violation;
import io.verity4j.core.property.PropertyExplorer;
import io.verity4j.core.property.PropertyReport;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/**
 * Phase 5 RED verification tests for REQ-P5-002 (Refined Diagram) and REQ-P5-003
 * (Comprehensive {@code docs/why-verity4j.md} and {@code README.md} Polish).
 */
class DocumentationIntegrityTest {

    private static final String PRE_PHASE_5_DIAGRAM_SHA256 =
            "18162558fd5023796580743f1432afc59989b6aaf8b69df2593c7bc60748f67c";

    private static final byte[] PNG_MAGIC = new byte[] {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private static final Pattern REAL_REPLAY_TOKEN =
            Pattern.compile("(?<![A-Za-z0-9_-])v4j1_[A-Za-z0-9_-]+(?![A-Za-z0-9_-])");

    private static final Pattern VERITY4J_CLASS_FQN =
            Pattern.compile("\\bio\\.verity4j\\.(?:[a-z][a-z0-9_]*\\.)+[A-Z][A-Za-z0-9_]*(?:\\.[A-Z][A-Za-z0-9_]*)*");

    private static final Pattern STALE_ACTION_FAIR =
            Pattern.compile("@Action\\s*\\([^)]*\\bfair\\s*=");

    private static final Pattern MARKDOWN_LINK =
            Pattern.compile("!?\\[[^\\]]*\\]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)");

    private static final Pattern FENCED_CODE_BLOCK =
            Pattern.compile("(?s)```[^\\n]*\\n(.*?)```");

    // -------------------------------------------------------------------------
    // REQ-P5-002: Refined Nano Banana Diagram
    // -------------------------------------------------------------------------

    @Test
    void architectureDiagramIsValidRegeneratedPng() throws Exception {
        Path diagram = findRepoRoot().resolve("docs/images/verity4j-three-stage-lifecycle.png");
        assertThat(diagram)
                .as("REQ-P5-002: Diagram file must exist at docs/images/verity4j-three-stage-lifecycle.png")
                .isRegularFile();

        byte[] bytes = Files.readAllBytes(diagram);
        assertThat(bytes.length)
                .as("REQ-P5-002: Diagram PNG must be non-trivial (> 10 KB)")
                .isGreaterThan(10 * 1024);

        byte[] header = new byte[PNG_MAGIC.length];
        System.arraycopy(bytes, 0, header, 0, PNG_MAGIC.length);
        assertThat(header)
                .as("REQ-P5-002: Diagram must begin with valid PNG signature bytes")
                .isEqualTo(PNG_MAGIC);

        BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
        assertThat(image)
                .as("REQ-P5-002: Diagram must decode as a valid PNG image")
                .isNotNull();
        assertThat(image.getWidth()).isGreaterThan(100);
        assertThat(image.getHeight()).isGreaterThan(100);

        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        assertThat(sha256)
                .as("REQ-P5-002: Diagram SHA-256 must differ from pre-Phase-5 image (%s)",
                        PRE_PHASE_5_DIAGRAM_SHA256)
                .isNotEqualTo(PRE_PHASE_5_DIAGRAM_SHA256);
    }

    // -------------------------------------------------------------------------
    // REQ-P5-003: Quick Start, Release Metadata & Module Split
    // -------------------------------------------------------------------------

    @Test
    void readmeAndWhyDocContainQuickStartAndReleaseMetadata() throws IOException {
        Path repoRoot = findRepoRoot();
        List<Path> docs = List.of(
                repoRoot.resolve("README.md"),
                repoRoot.resolve("docs/why-verity4j.md"));

        for (Path doc : docs) {
            String content = Files.readString(doc);
            String name = repoRoot.relativize(doc).toString();

            assertThat(content)
                    .as("REQ-P5-003: %s must use './gradlew test' in Quick Start", name)
                    .contains("./gradlew test");
            assertThat(content)
                    .as("REQ-P5-003: %s must state JDK 21+ / Java 21+ requirement", name)
                    .containsPattern("(?i)(?:JDK|Java)\\s+21\\+");
            assertThat(content)
                    .as("REQ-P5-003: %s must state Apache-2.0 / Apache License 2.0", name)
                    .containsPattern("(?i)Apache(?:[- ]2\\.0| License(?:,?\\s*Version)?\\s*2\\.0)");
            assertThat(content)
                    .as("REQ-P5-003: %s must state pre-release 0.9.0-SNAPSHOT status", name)
                    .contains("0.9.0-SNAPSHOT");

            for (String module : List.of(
                    "verity4j-api",
                    "verity4j-core",
                    "verity4j-temporal",
                    "verity4j-temporal-testing")) {
                assertThat(content)
                        .as("REQ-P5-003: %s must explicitly document library module '%s'", name, module)
                        .contains(module);
            }
        }
    }

    // -------------------------------------------------------------------------
    // REQ-P5-003: Ecosystem Comparison Table
    // -------------------------------------------------------------------------

    @Test
    void docsIncludeEcosystemComparisonTable() throws IOException {
        Path repoRoot = findRepoRoot();
        String readme = Files.readString(repoRoot.resolve("README.md"));
        String whyDoc = Files.readString(repoRoot.resolve("docs/why-verity4j.md"));

        String tableRows = extractMarkdownTableRows(whyDoc) + "\n" + extractMarkdownTableRows(readme);
        assertThat(tableRows)
                .as("REQ-P5-003: Documentation must include an Ecosystem Comparison markdown table")
                .isNotBlank();

        assertThat(tableRows)
                .as("Ecosystem comparison table must include verity4j")
                .containsIgnoringCase("verity4j");
        assertThat(tableRows)
                .as("Ecosystem comparison table must compare against TLA+/TLC")
                .containsPattern("(?i)TLA\\+.*TLC|TLC.*TLA\\+|TLA\\+");
        assertThat(tableRows)
                .as("Ecosystem comparison table must compare against jqwik")
                .containsIgnoringCase("jqwik");
        assertThat(tableRows)
                .as("Ecosystem comparison table must compare against ArchUnit")
                .containsIgnoringCase("ArchUnit");
        assertThat(tableRows)
                .as("Ecosystem comparison table must compare against Java Pathfinder")
                .containsPattern("(?i)Java\\s+Pathfinder|\\bJPF\\b");
        assertThat(tableRows)
                .as("Ecosystem comparison table must compare against Lincheck")
                .containsIgnoringCase("Lincheck");
        assertThat(tableRows)
                .as("Ecosystem comparison table must compare against Temporal")
                .containsIgnoringCase("Temporal");
        assertThat(tableRows)
                .as("Ecosystem comparison table must compare against Spring State Machine")
                .containsPattern("(?i)Spring\\s+State\\s*Machine");
    }

    // -------------------------------------------------------------------------
    // REQ-P5-003: Real Captured Failure Output & Live v4j1_ Token Replay
    // -------------------------------------------------------------------------

    @Test
    void docsEmbedRealWeakFairLockLassoAndLiveReplayableLedgerToken() throws IOException {
        Path repoRoot = findRepoRoot();
        String readme = Files.readString(repoRoot.resolve("README.md"));
        String whyDoc = Files.readString(repoRoot.resolve("docs/why-verity4j.md"));
        String combined = whyDoc + "\n" + readme;

        // 1. Real WeakFairLockSpec guaranteed-fair lasso captured in a fenced code block
        List<String> codeBlocks = extractFencedCodeBlocks(combined);
        boolean hasRealWeakFairLockLasso = codeBlocks.stream().anyMatch(block ->
                block.contains("WeakFairLock")
                        && block.contains("ALWAYS_EVENTUALLY")
                        && block.contains("Cycle:")
                        && block.contains("(loop 1)"));
        assertThat(hasRealWeakFairLockLasso)
                .as("REQ-P5-003: Documentation must embed real captured WeakFairLockSpec lasso output "
                        + "(fenced block containing WeakFairLock, ALWAYS_EVENTUALLY, Cycle:, and (loop 1))")
                .isTrue();

        // 2. Real shrunk v4j1_<base64url> token from LedgerRefundBuggySpec, live-replayed via PropertyExplorer
        Set<String> tokensInWhyDoc = extractRealReplayTokens(whyDoc);
        Set<String> tokensInReadme = extractRealReplayTokens(readme);
        Set<String> allTokens = new LinkedHashSet<>();
        allTokens.addAll(tokensInWhyDoc);
        allTokens.addAll(tokensInReadme);

        assertThat(allTokens)
                .as("REQ-P5-003: Documentation must embed at least one real shrunk v4j1_<base64url> "
                        + "replay token from LedgerRefundBuggySpec (not a placeholder like v4j1_...)")
                .isNotEmpty();

        for (String token : allTokens) {
            PropertyReport<LedgerState> replay =
                    PropertyExplorer.replay(new LedgerRefundBuggySpec(), token);
            assertThat(replay.passed())
                    .as("REQ-P5-003: Live replay of documented token '%s' against LedgerRefundBuggySpec must FAIL",
                            token)
                    .isFalse();
            assertThat(replay.failure())
                    .as("Live replay of documented token '%s' must produce a non-null Violation", token)
                    .isNotNull();
            assertThat(replay.failure().kind())
                    .as("Live replay of documented token '%s' must reproduce the conservation-of-funds INVARIANT violation",
                            token)
                    .isEqualTo(Violation.Kind.INVARIANT);
        }
    }

    // -------------------------------------------------------------------------
    // REQ-P5-003: Real Measured Benchmark Numbers
    // -------------------------------------------------------------------------

    @Test
    void docsEmbedRealMeasuredBenchmarkNumbers() throws IOException {
        Path repoRoot = findRepoRoot();
        String combined = Files.readString(repoRoot.resolve("docs/why-verity4j.md"))
                + "\n"
                + Files.readString(repoRoot.resolve("README.md"));

        assertThat(combined)
                .as("REQ-P5-003: Docs must reference './gradlew benchmark'")
                .contains("./gradlew benchmark");
        assertThat(combined)
                .as("REQ-P5-003: Docs must include 1,000-state benchmark scale")
                .containsPattern("\\b1,?000\\b");
        assertThat(combined)
                .as("REQ-P5-003: Docs must include 10,000-state benchmark scale")
                .containsPattern("\\b10,?000\\b");
        assertThat(combined)
                .as("REQ-P5-003: Docs must include 50,000-state benchmark scale")
                .containsPattern("\\b50,?000\\b");
        assertThat(combined)
                .as("REQ-P5-003: Docs must include measured timing or throughput numbers (e.g., ms or states/s)")
                .containsPattern("\\d+(?:[.,]\\d+)?\\s*(?:ms|states/s|states/sec)");
    }

    // -------------------------------------------------------------------------
    // REQ-P5-003: Credits, Section 4.7 Framing, Section 3.6 Alignment, Disclaimers
    // -------------------------------------------------------------------------

    @Test
    void whyDocCreditsHypothesisConjectureAndFramesCompositionAccurately() throws IOException {
        String whyDoc = Files.readString(findRepoRoot().resolve("docs/why-verity4j.md"));

        // Credit Hypothesis and Conjecture alongside Blood for choice-tape shrinking
        assertThat(whyDoc)
                .as("REQ-P5-003: docs/why-verity4j.md must credit Hypothesis for choice-tape shrinking")
                .contains("Hypothesis");
        assertThat(whyDoc)
                .as("REQ-P5-003: docs/why-verity4j.md must credit Conjecture alongside Hypothesis and Blood")
                .contains("Conjecture");
        assertThat(whyDoc)
                .as("REQ-P5-003: docs/why-verity4j.md must credit Blood")
                .contains("Blood");

        // Section 4.7: accurate closed-world composition framing (not mechanized/textbook TLA+ refinement)
        String section47 = extractSection(whyDoc, "### 4.7");
        assertThat(section47)
                .as("Section 4.7 must exist in docs/why-verity4j.md")
                .isNotBlank();
        assertThat(section47)
                .as("REQ-P5-003: Section 4.7 must frame closed-world composition explicitly")
                .containsIgnoringCase("closed-world");
        assertThat(section47)
                .as("REQ-P5-003: Section 4.7 must not overclaim textbook/mechanized TLA+ refinement")
                .doesNotContainPattern("(?i)follows\\s+textbook\\s+TLA\\+\\s+refinement")
                .doesNotContainPattern("(?i)mechanized\\s+TLA\\+\\s+refinement\\s+proof");

        // Section 3.6: consistent package/spec naming (must not mix com.acme.orders.spec with AgentActionSpec)
        String section36 = extractSection(whyDoc, "### 3.6");
        assertThat(section36)
                .as("Section 3.6 must exist in docs/why-verity4j.md")
                .isNotBlank()
                .contains("PurityRules.forPackage(");
        assertThat(section36.contains("com.acme.orders.spec") && section36.contains("AgentActionSpec"))
                .as("REQ-P5-003: Section 3.6 must align package name and spec class instead of mixing "
                        + "com.acme.orders.spec with AgentActionSpec")
                .isFalse();

        // Redundant passive-annotation disclaimers trimmed (previously repeated 3+ times across Section 3)
        int passiveMentions = countMatches(Pattern.compile("(?i)\\bpassive\\b"), whyDoc);
        assertThat(passiveMentions)
                .as("REQ-P5-003: Redundant passive-annotation disclaimers should be trimmed (<= 2 occurrences of 'passive')")
                .isLessThanOrEqualTo(2);
    }

    // -------------------------------------------------------------------------
    // REQ-P5-003: Style & Hygiene (Em-dashes, Prose --, Stale @Action(fair=...))
    // -------------------------------------------------------------------------

    @Test
    void docsHaveZeroEmDashesZeroProseDoubleHyphensAndZeroStaleFairAttribute() throws IOException {
        Path repoRoot = findRepoRoot();
        for (Path doc : List.of(repoRoot.resolve("README.md"), repoRoot.resolve("docs/why-verity4j.md"))) {
            String content = Files.readString(doc);
            String name = repoRoot.relativize(doc).toString();

            List<String> emDashLines = findEmDashLines(content);
            assertThat(emDashLines)
                    .as("REQ-P5-003: %s must contain zero em-dashes (\\u2014)", name)
                    .isEmpty();

            List<String> proseDoubleHyphenLines = findProseDoubleHyphenLines(content);
            assertThat(proseDoubleHyphenLines)
                    .as("REQ-P5-003: %s must contain zero prose double hyphens ('--') outside fenced code, "
                            + "table dividers, horizontal rules, inline code, and CLI flags", name)
                    .isEmpty();

            List<String> staleFairMatches = findMatches(STALE_ACTION_FAIR, content);
            assertThat(staleFairMatches)
                    .as("REQ-P5-003: %s must contain zero legacy boolean 'fair' attribute usages on @Action", name)
                    .isEmpty();
        }
    }

    @Test
    void antiVacuousControl_styleDetectorsCatchViolationsAndAllowValidSyntax() {
        assertThat(findEmDashLines("Clean prose\nBad prose — with em-dash"))
                .hasSize(1);

        String sample = """
                Run `./gradlew test --no-daemon` or pass --port 8081.
                ---
                | Tool | Notes |
                | :--- | :--- |
                | verity4j | native |
                ```text
                --- Violation #1 ---
                ```
                Bad prose -- spaced dash
                Bad prose--unspaced dash
                """;
        List<String> flagged = findProseDoubleHyphenLines(sample);
        assertThat(flagged)
                .as("Anti-vacuous control: prose '--' detector must flag both spaced and unspaced prose '--' "
                        + "while permitting CLI flags, table dividers, horizontal rules, inline code, and fenced blocks")
                .hasSize(2);

        String legacySample = String.format("@%s(%s = true)", "Action", "fair");
        assertThat(findMatches(STALE_ACTION_FAIR, legacySample)).hasSize(1);
        assertThat(findMatches(STALE_ACTION_FAIR, "@Action(fairness = Fairness.WEAK, fairGroup = \"x\")")).isEmpty();
    }

    // -------------------------------------------------------------------------
    // REQ-P5-003: Documented io.verity4j.* Class FQNs Resolve on Classpath
    // -------------------------------------------------------------------------

    @Test
    void allDocumentedVerity4jFqnsResolveOnClasspath() throws IOException {
        Path repoRoot = findRepoRoot();
        Set<String> allFqns = new LinkedHashSet<>();
        List<String> unresolved = new ArrayList<>();

        for (Path doc : List.of(repoRoot.resolve("README.md"), repoRoot.resolve("docs/why-verity4j.md"))) {
            String content = Files.readString(doc);
            String name = repoRoot.relativize(doc).toString();
            Matcher m = VERITY4J_CLASS_FQN.matcher(content);
            while (m.find()) {
                String fqn = m.group();
                allFqns.add(fqn);
                if (!resolveVerity4jTypeOrConstant(fqn)) {
                    unresolved.add(name + ": " + fqn);
                }
            }
        }

        assertThat(allFqns.size())
                .as("Anti-vacuous check: docs must reference at least 5 real io.verity4j.* class FQNs; found: %s",
                        allFqns)
                .isGreaterThanOrEqualTo(5);

        assertThat(unresolved)
                .as("REQ-P5-003: Every documented io.verity4j.* class FQN must resolve via Class.forName")
                .isEmpty();
    }

    @Test
    void antiVacuousControl_fqnResolverRejectsStalePackagesAndResolvesValidTypes() {
        assertThat(resolveVerity4jTypeOrConstant("io.verity4j.temporal.TemporalConformanceRunner"))
                .as("Stale pre-Phase-1 FQN must fail resolution")
                .isFalse();
        assertThat(resolveVerity4jTypeOrConstant("io.verity4j.core.engine.NonExistentEngine"))
                .isFalse();
        assertThat(resolveVerity4jTypeOrConstant("io.verity4j.temporal.testing.TemporalConformanceRunner"))
                .isTrue();
        assertThat(resolveVerity4jTypeOrConstant("io.verity4j.core.effect.ObservedStep"))
                .isTrue();
        assertThat(resolveVerity4jTypeOrConstant("io.verity4j.core.effect.Outcome.AmbiguousTimeout"))
                .isTrue();
    }

    // -------------------------------------------------------------------------
    // REQ-P5-003: Relative Markdown Links Resolve to Existing Files
    // -------------------------------------------------------------------------

    @Test
    void allRelativeMarkdownLinksResolveToExistingFiles() throws IOException {
        Path repoRoot = findRepoRoot();
        int checkedLinks = 0;
        List<String> brokenLinks = new ArrayList<>();

        for (Path doc : List.of(repoRoot.resolve("README.md"), repoRoot.resolve("docs/why-verity4j.md"))) {
            String stripped = stripFencedCodeBlocks(Files.readString(doc));
            String name = repoRoot.relativize(doc).toString();
            Matcher m = MARKDOWN_LINK.matcher(stripped);
            while (m.find()) {
                String target = m.group(1).trim();
                if (target.startsWith("http://")
                        || target.startsWith("https://")
                        || target.startsWith("mailto:")
                        || target.startsWith("#")) {
                    continue;
                }
                String pathOnly = target;
                int hashIdx = pathOnly.indexOf('#');
                if (hashIdx >= 0) {
                    pathOnly = pathOnly.substring(0, hashIdx);
                }
                int queryIdx = pathOnly.indexOf('?');
                if (queryIdx >= 0) {
                    pathOnly = pathOnly.substring(0, queryIdx);
                }
                if (pathOnly.isEmpty()) {
                    continue;
                }
                checkedLinks++;
                Path resolved = doc.getParent().resolve(pathOnly).normalize();
                if (!Files.exists(resolved)) {
                    brokenLinks.add(name + " -> " + target + " (resolved: " + resolved + ")");
                }
            }
        }

        assertThat(checkedLinks)
                .as("Anti-vacuous check: at least one relative markdown link/image must be validated")
                .isGreaterThanOrEqualTo(1);
        assertThat(brokenLinks)
                .as("REQ-P5-003: All relative markdown links and images must resolve to existing files")
                .isEmpty();
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static boolean resolveVerity4jTypeOrConstant(String fqn) {
        if (canLoadClass(fqn)) {
            return true;
        }
        // Try nested classes written with '.' instead of '$'
        String candidate = fqn;
        while (candidate.lastIndexOf('.') > 0) {
            int lastDot = candidate.lastIndexOf('.');
            String parent = candidate.substring(0, lastDot);
            String member = candidate.substring(lastDot + 1);
            String nested = parent + "$" + member;
            if (canLoadClass(nested)) {
                return true;
            }
            // Allow qualified enum constant or public static field on an existing class (e.g., Fairness.STRONG)
            try {
                Class<?> parentClass = Class.forName(parent, false, DocumentationIntegrityTest.class.getClassLoader());
                parentClass.getDeclaredField(member);
                return true;
            } catch (ClassNotFoundException | NoSuchFieldException | LinkageError ignored) {
                // Keep folding right-to-left for deeply nested classes
            }
            candidate = nested;
        }
        return false;
    }

    private static boolean canLoadClass(String binaryName) {
        try {
            Class.forName(binaryName, false, DocumentationIntegrityTest.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    private static List<String> findEmDashLines(String content) {
        List<String> hits = new ArrayList<>();
        String[] lines = content.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].indexOf('\u2014') >= 0) {
                hits.add("line " + (i + 1) + ": " + lines[i].trim());
            }
        }
        return hits;
    }

    private static List<String> findProseDoubleHyphenLines(String content) {
        List<String> hits = new ArrayList<>();
        String[] lines = content.split("\\R", -1);
        boolean inFence = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.startsWith("```")) {
                inFence = !inFence;
                continue;
            }
            if (inFence) {
                continue;
            }
            if (trimmed.matches("-{3,}")) {
                continue;
            }
            if (trimmed.matches("\\|[\\s:|-]+\\|")) {
                continue;
            }
            String scrubbed = line
                    .replaceAll("`[^`]*`", " ")
                    .replaceAll("(?<=^|[\\s(\"'/])--[a-z][a-z0-9-]*\\b", " ");
            if (scrubbed.contains("--")) {
                hits.add("line " + (i + 1) + ": " + trimmed);
            }
        }
        return hits;
    }

    private static String stripFencedCodeBlocks(String content) {
        return FENCED_CODE_BLOCK.matcher(content).replaceAll("");
    }

    private static List<String> extractFencedCodeBlocks(String content) {
        List<String> blocks = new ArrayList<>();
        Matcher m = FENCED_CODE_BLOCK.matcher(content);
        while (m.find()) {
            blocks.add(m.group(1));
        }
        return blocks;
    }

    private static Set<String> extractRealReplayTokens(String content) {
        Set<String> tokens = new LinkedHashSet<>();
        Matcher m = REAL_REPLAY_TOKEN.matcher(content);
        while (m.find()) {
            tokens.add(m.group());
        }
        return tokens;
    }

    private static String extractMarkdownTableRows(String content) {
        String stripped = stripFencedCodeBlocks(content);
        StringBuilder sb = new StringBuilder();
        for (String line : stripped.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("|") && trimmed.endsWith("|")) {
                sb.append(trimmed).append('\n');
            }
        }
        return sb.toString();
    }

    private static String extractSection(String markdown, String headingPrefix) {
        String[] lines = markdown.split("\\R", -1);
        int start = -1;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].startsWith(headingPrefix)) {
                start = i;
                break;
            }
        }
        if (start < 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(lines[start]).append('\n');
        for (int i = start + 1; i < lines.length; i++) {
            if (lines[i].startsWith("## ") || lines[i].startsWith("### ")) {
                break;
            }
            sb.append(lines[i]).append('\n');
        }
        return sb.toString();
    }

    private static List<String> findMatches(Pattern pattern, String content) {
        List<String> matches = new ArrayList<>();
        Matcher m = pattern.matcher(content);
        while (m.find()) {
            matches.add(m.group());
        }
        return matches;
    }

    private static int countMatches(Pattern pattern, String content) {
        int count = 0;
        Matcher m = pattern.matcher(content);
        while (m.find()) {
            count++;
        }
        return count;
    }

    private static Path findRepoRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("settings.gradle"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("Could not locate repository root containing settings.gradle");
    }
}
