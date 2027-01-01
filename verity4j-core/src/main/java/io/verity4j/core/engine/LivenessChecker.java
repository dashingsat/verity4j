package io.verity4j.core.engine;

import io.verity4j.core.annotation.Fairness;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Sound liveness and temporal property checker supporting combined Weak Fairness (WF) and
 * Strong Fairness (SF) via the Emerson-Lei recursive SCC state-elimination fixed-point
 * algorithm with Weak and Strong Fairness support.
 */
public final class LivenessChecker {

    private LivenessChecker() {}

    /** Convenience overload where all fair groups default to {@link Fairness#WEAK}. */
    public static <S> List<Violation> checkEventually(
            StateGraph<S> graph,
            String propertyName,
            Predicate<S> targetQ,
            Set<String> fairGroups) {
        return checkEventually(graph, propertyName, targetQ, toWeakFairnessMap(fairGroups));
    }

    /** Convenience overload where all fair groups default to {@link Fairness#WEAK}. */
    public static <S> List<Violation> checkLeadsTo(
            StateGraph<S> graph,
            String propertyName,
            Predicate<S> fromP,
            Predicate<S> toQ,
            Set<String> fairGroups) {
        return checkLeadsTo(graph, propertyName, fromP, toQ, toWeakFairnessMap(fairGroups));
    }

    /** Checks {@code @Eventually(Q)} ({@code <>Q}) under combined WF and SF fairness. */
    public static <S> List<Violation> checkEventually(
            StateGraph<S> graph,
            String propertyName,
            Predicate<S> targetQ,
            Map<String, Fairness> fairGroupModes) {
        if (graph.distinctStates() == 0) {
            return List.of();
        }
        Map<String, Fairness> modes = safeModes(fairGroupModes);

        // 1. Seed V_!Q from ALL initial states that do not already satisfy Q
        Map<Integer, TransitionEdge<S>> parentInAvoidQ = new LinkedHashMap<>();
        List<Integer> vNotQ = new ArrayList<>();
        Set<Integer> vNotQSet = new HashSet<>();
        Deque<Integer> queue = new ArrayDeque<>();

        for (S initState : graph.initialStates()) {
            Integer initId = graph.stateIds().get(initState);
            if (initId != null && !targetQ.test(initState) && vNotQSet.add(initId)) {
                vNotQ.add(initId);
                queue.add(initId);
            }
        }
        if (vNotQ.isEmpty()) {
            return List.of();
        }

        while (!queue.isEmpty()) {
            int u = queue.poll();
            for (TransitionEdge<S> e : graph.outgoing(u)) {
                int v = e.toId();
                if (!vNotQSet.contains(v) && !targetQ.test(graph.statesById().get(v))) {
                    vNotQSet.add(v);
                    vNotQ.add(v);
                    parentInAvoidQ.put(v, e);
                    queue.add(v);
                }
            }
        }

        // 2. Deadlock detection in V_!Q (excluding stuttering self-loops)
        for (int u : vNotQ) {
            if (!hasNonStutteringOutgoing(graph, u)) {
                ExecutionTrace<S> prefix = buildAvoidQTraceFromRoot(graph, parentInAvoidQ, u);
                return List.of(new Violation(
                        Violation.Kind.DEADLOCK,
                        propertyName,
                        "Deadlock reached at state " + graph.statesById().get(u)
                                + " before satisfying @Eventually(" + propertyName + ")",
                        prefix,
                        List.of()));
            }
        }

        // 3. Emerson-Lei recursive SCC elimination on (V_!Q, E_!Q)
        List<Integer> fairScc = findFairSCC(graph, vNotQ, vNotQSet, modes, scc -> true);
        if (fairScc != null) {
            int anchor = pickEarliestNode(fairScc, vNotQ);
            ExecutionTrace<S> prefix = buildAvoidQTraceFromRoot(graph, parentInAvoidQ, anchor);
            List<TraceStep<?>> cycle = buildCycle(graph, new HashSet<>(fairScc), anchor, modes);
            return List.of(new Violation(
                    Violation.Kind.LIVENESS,
                    propertyName,
                    "Inescapable fair SCC of size " + fairScc.size()
                            + " anchored at " + graph.statesById().get(anchor)
                            + " violates @Eventually(" + propertyName + ")",
                    prefix,
                    cycle));
        }

        return List.of();
    }

    /** Checks {@code @LeadsTo(P, Q)} ({@code P ~> Q}) under combined WF and SF fairness. */
    public static <S> List<Violation> checkLeadsTo(
            StateGraph<S> graph,
            String propertyName,
            Predicate<S> fromP,
            Predicate<S> toQ,
            Map<String, Fairness> fairGroupModes) {
        if (graph.distinctStates() == 0) {
            return List.of();
        }
        Map<String, Fairness> modes = safeModes(fairGroupModes);

        // 1. S0 = { v in V | P(v) && !Q(v) }
        List<Integer> s0List = new ArrayList<>();
        for (int id = 0; id < graph.distinctStates(); id++) {
            S state = graph.statesById().get(id);
            if (fromP.test(state) && !toQ.test(state)) {
                s0List.add(id);
            }
        }
        if (s0List.isEmpty()) {
            return List.of();
        }

        // 2. Compute V_!Q reachable from S0 without passing through Q
        Map<Integer, TransitionEdge<S>> parentInAvoidQ = new LinkedHashMap<>();
        Map<Integer, Integer> originS0 = new HashMap<>();
        List<Integer> vNotQ = new ArrayList<>();
        Set<Integer> vNotQSet = new HashSet<>();
        Deque<Integer> queue = new ArrayDeque<>();

        for (int s0 : s0List) {
            vNotQSet.add(s0);
            vNotQ.add(s0);
            originS0.put(s0, s0);
            queue.add(s0);
        }

        while (!queue.isEmpty()) {
            int u = queue.poll();
            int rootS0 = originS0.get(u);
            for (TransitionEdge<S> e : graph.outgoing(u)) {
                int v = e.toId();
                if (!vNotQSet.contains(v) && !toQ.test(graph.statesById().get(v))) {
                    vNotQSet.add(v);
                    vNotQ.add(v);
                    parentInAvoidQ.put(v, e);
                    originS0.put(v, rootS0);
                    queue.add(v);
                }
            }
        }

        // 3. Deadlock detection in V_!Q (excluding self-loops)
        for (int u : vNotQ) {
            if (!hasNonStutteringOutgoing(graph, u)) {
                ExecutionTrace<S> prefix = buildLeadsToPrefix(graph, originS0.get(u), parentInAvoidQ, u);
                return List.of(new Violation(
                        Violation.Kind.LEADS_TO,
                        propertyName,
                        "Deadlock reached at state " + graph.statesById().get(u)
                                + " from P && !Q state " + graph.statesById().get(originS0.get(u))
                                + " violating @LeadsTo(" + propertyName + ")",
                        prefix,
                        List.of()));
            }
        }

        // 4. Emerson-Lei recursive SCC elimination on (V_!Q, E_!Q)
        List<Integer> fairScc = findFairSCC(graph, vNotQ, vNotQSet, modes, scc -> true);
        if (fairScc != null) {
            int anchor = pickEarliestNode(fairScc, vNotQ);
            int rootS0 = originS0.get(anchor);
            ExecutionTrace<S> prefix = buildLeadsToPrefix(graph, rootS0, parentInAvoidQ, anchor);
            List<TraceStep<?>> cycle = buildCycle(graph, new HashSet<>(fairScc), anchor, modes);
            return List.of(new Violation(
                    Violation.Kind.LEADS_TO,
                    propertyName,
                    "Inescapable fair SCC of size " + fairScc.size()
                            + " anchored at " + graph.statesById().get(anchor)
                            + " reachable from " + graph.statesById().get(rootS0)
                            + " violates @LeadsTo(" + propertyName + ")",
                    prefix,
                    cycle));
        }

        return List.of();
    }

    /** Checks {@code @AlwaysEventually(P)} ({@code []<>P}) under combined WF and SF fairness. */
    public static <S> List<Violation> checkAlwaysEventually(
            StateGraph<S> graph,
            String propertyName,
            Predicate<S> targetP,
            Map<String, Fairness> fairGroupModes) {
        if (graph.distinctStates() == 0) {
            return List.of();
        }
        Map<String, Fairness> modes = safeModes(fairGroupModes);

        // Restrict to V_!P = { u in V | !P(u) } across all reachable states
        List<Integer> vNotP = new ArrayList<>();
        Set<Integer> vNotPSet = new HashSet<>();
        for (int id = 0; id < graph.distinctStates(); id++) {
            if (!targetP.test(graph.statesById().get(id))) {
                vNotP.add(id);
                vNotPSet.add(id);
            }
        }
        if (vNotP.isEmpty()) {
            return List.of();
        }

        List<Integer> fairScc = findFairSCC(graph, vNotP, vNotPSet, modes, scc -> true);
        if (fairScc != null) {
            int anchor = pickEarliestNode(fairScc, vNotP);
            ExecutionTrace<S> prefix = buildFullGraphPrefix(graph, anchor);
            List<TraceStep<?>> cycle = buildCycle(graph, new HashSet<>(fairScc), anchor, modes);
            return List.of(new Violation(
                    Violation.Kind.ALWAYS_EVENTUALLY,
                    propertyName,
                    "Inescapable fair SCC of size " + fairScc.size()
                            + " in !P anchored at " + graph.statesById().get(anchor)
                            + " violates @AlwaysEventually(" + propertyName + ")",
                    prefix,
                    cycle));
        }

        return List.of();
    }

    /** Checks {@code @EventuallyAlways(P)} ({@code <>[]P}) under combined WF and SF fairness. */
    public static <S> List<Violation> checkEventuallyAlways(
            StateGraph<S> graph,
            String propertyName,
            Predicate<S> targetP,
            Map<String, Fairness> fairGroupModes) {
        if (graph.distinctStates() == 0) {
            return List.of();
        }
        Map<String, Fairness> modes = safeModes(fairGroupModes);

        int n = graph.distinctStates();
        List<Integer> allNodes = new ArrayList<>(n);
        Set<Integer> allNodeSet = new HashSet<>(n * 2);
        for (int id = 0; id < n; id++) {
            allNodes.add(id);
            allNodeSet.add(id);
        }

        Predicate<List<Integer>> acceptsWitness =
                scc -> scc.stream().anyMatch(u -> !targetP.test(graph.statesById().get(u)));

        List<Integer> fairScc = findFairSCC(graph, allNodes, allNodeSet, modes, acceptsWitness);
        if (fairScc != null) {
            // Anchor strictly on a node u in fairScc where !P(u) holds
            int anchor = -1;
            for (int u : fairScc) {
                if (!targetP.test(graph.statesById().get(u))) {
                    anchor = u;
                    break;
                }
            }
            if (anchor < 0) {
                anchor = fairScc.get(0);
            }
            ExecutionTrace<S> prefix = buildFullGraphPrefix(graph, anchor);
            List<TraceStep<?>> cycle = buildCycle(graph, new HashSet<>(fairScc), anchor, modes);
            return List.of(new Violation(
                    Violation.Kind.EVENTUALLY_ALWAYS,
                    propertyName,
                    "Fair SCC of size " + fairScc.size()
                            + " visiting !P state " + graph.statesById().get(anchor)
                            + " violates @EventuallyAlways(" + propertyName + ")",
                    prefix,
                    cycle));
        }

        return List.of();
    }

    // -------------------------------------------------------------------------
    // Emerson-Lei Recursive SCC Elimination (Combined Weak & Strong Fairness)
    // -------------------------------------------------------------------------

    private static <S> List<Integer> findFairSCC(
            StateGraph<S> graph,
            List<Integer> subNodes,
            Set<Integer> subNodeSet,
            Map<String, Fairness> fairGroupModes,
            Predicate<List<Integer>> acceptsWitness) {
        if (subNodes.isEmpty()) {
            return null;
        }

        List<List<Integer>> sccs = tarjanSccs(graph, subNodes, subNodeSet);
        for (List<Integer> scc : sccs) {
            Set<Integer> sccSet = new HashSet<>(scc);

            // 1. Weak Fairness Check: discard SCC if any WF group is enabled everywhere and unfulfilled inside
            if (isEscapedByWeakFairness(graph, sccSet, fairGroupModes)) {
                continue;
            }

            // 2. Strong Fairness Batch Recursive Elimination:
            // R = union { E_{G_f}(C) | mode(G_f) == STRONG && E_{G_f}(C) != empty && !fulfilledInside(G_f, C) }
            Set<Integer> removed = collectStrongFairnessRemovals(graph, scc, sccSet, fairGroupModes);
            if (!removed.isEmpty()) {
                List<Integer> remaining = new ArrayList<>(scc.size() - removed.size());
                Set<Integer> remainingSet = new HashSet<>((scc.size() - removed.size()) * 2 + 1);
                for (int u : scc) {
                    if (!removed.contains(u)) {
                        remaining.add(u);
                        remainingSet.add(u);
                    }
                }
                if (!remaining.isEmpty()) {
                    List<Integer> subFair =
                            findFairSCC(graph, remaining, remainingSet, fairGroupModes, acceptsWitness);
                    if (subFair != null) {
                        return subFair;
                    }
                }
                // Never re-test unpruned C after SF elimination!
                continue;
            }

            // 3. Witness Acceptance Filter
            if (acceptsWitness.test(scc)) {
                return scc;
            }
        }
        return null;
    }

    private static <S> boolean isEscapedByWeakFairness(
            StateGraph<S> graph,
            Set<Integer> scc,
            Map<String, Fairness> fairGroupModes) {
        for (Map.Entry<String, Fairness> entry : fairGroupModes.entrySet()) {
            String group = entry.getKey();
            if (group == null || group.isEmpty() || entry.getValue() != Fairness.WEAK) {
                continue;
            }
            if (enabledEverywhere(graph, scc, group) && !fulfilledInside(graph, scc, group)) {
                return true;
            }
        }
        return false;
    }

    private static <S> Set<Integer> collectStrongFairnessRemovals(
            StateGraph<S> graph,
            List<Integer> scc,
            Set<Integer> sccSet,
            Map<String, Fairness> fairGroupModes) {
        Set<Integer> removed = new HashSet<>();
        for (Map.Entry<String, Fairness> entry : fairGroupModes.entrySet()) {
            String group = entry.getKey();
            if (group == null || group.isEmpty() || entry.getValue() != Fairness.STRONG) {
                continue;
            }
            if (!fulfilledInside(graph, sccSet, group)) {
                for (int u : scc) {
                    if (isGroupEnabledAt(graph, u, group)) {
                        removed.add(u);
                    }
                }
            }
        }
        return removed;
    }

    private static <S> boolean hasNonStutteringOutgoing(StateGraph<S> graph, int u) {
        for (TransitionEdge<S> e : graph.outgoing(u)) {
            if (e.toId() != u) {
                return true;
            }
        }
        return false;
    }

    private static <S> boolean isGroupEnabledAt(StateGraph<S> graph, int u, String fairGroup) {
        for (TransitionEdge<S> e : graph.outgoing(u)) {
            if (e.toId() != u && Objects.equals(fairGroup, e.fairGroup())) {
                return true;
            }
        }
        return false;
    }

    private static <S> boolean enabledEverywhere(StateGraph<S> graph, Set<Integer> scc, String fairGroup) {
        for (int u : scc) {
            if (!isGroupEnabledAt(graph, u, fairGroup)) {
                return false;
            }
        }
        return true;
    }

    private static <S> boolean fulfilledInside(StateGraph<S> graph, Set<Integer> scc, String fairGroup) {
        for (int u : scc) {
            for (TransitionEdge<S> e : graph.outgoing(u)) {
                if (e.toId() != u && scc.contains(e.toId()) && Objects.equals(fairGroup, e.fairGroup())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Iterative Tarjan's SCC algorithm on the induced subgraph (vertices, E_sub),
     * sorted deterministically by lowest state ID.
     */
    private static <S> List<List<Integer>> tarjanSccs(
            StateGraph<S> graph,
            List<Integer> vertices,
            Set<Integer> vertexSet) {
        Map<Integer, Integer> indexMap = new HashMap<>(vertices.size() * 2 + 1);
        Map<Integer, Integer> lowlink = new HashMap<>(vertices.size() * 2 + 1);
        Set<Integer> onStack = new HashSet<>(vertices.size() * 2 + 1);
        Deque<Integer> tarjanStack = new ArrayDeque<>();
        List<List<Integer>> sccs = new ArrayList<>();
        int nextIndex = 0;

        for (int start : vertices) {
            if (indexMap.containsKey(start)) {
                continue;
            }

            Deque<int[]> callStack = new ArrayDeque<>();
            indexMap.put(start, nextIndex);
            lowlink.put(start, nextIndex);
            nextIndex++;
            tarjanStack.push(start);
            onStack.add(start);
            callStack.push(new int[] {start, 0});

            while (!callStack.isEmpty()) {
                int[] frame = callStack.peek();
                int u = frame[0];
                List<TransitionEdge<S>> edges = graph.outgoing(u);

                if (frame[1] < edges.size()) {
                    TransitionEdge<S> e = edges.get(frame[1]++);
                    int w = e.toId();
                    if (!vertexSet.contains(w)) {
                        continue;
                    }
                    if (!indexMap.containsKey(w)) {
                        indexMap.put(w, nextIndex);
                        lowlink.put(w, nextIndex);
                        nextIndex++;
                        tarjanStack.push(w);
                        onStack.add(w);
                        callStack.push(new int[] {w, 0});
                    } else if (onStack.contains(w)) {
                        lowlink.put(u, Math.min(lowlink.get(u), indexMap.get(w)));
                    }
                } else {
                    callStack.pop();
                    if (lowlink.get(u).equals(indexMap.get(u))) {
                        List<Integer> scc = new ArrayList<>();
                        while (true) {
                            int w = tarjanStack.pop();
                            onStack.remove(w);
                            scc.add(w);
                            if (w == u) {
                                break;
                            }
                        }
                        Collections.sort(scc);
                        sccs.add(scc);
                    }
                    if (!callStack.isEmpty()) {
                        int parent = callStack.peek()[0];
                        lowlink.put(parent, Math.min(lowlink.get(parent), lowlink.get(u)));
                    }
                }
            }
        }

        sccs.sort(Comparator.comparingInt(c -> c.get(0)));
        return sccs;
    }

    // -------------------------------------------------------------------------
    // Multi-Root Prefix & Lasso Cycle Reconstruction
    // -------------------------------------------------------------------------

    private static int pickEarliestNode(List<Integer> scc, List<Integer> bfsOrder) {
        Set<Integer> sccSet = new HashSet<>(scc);
        for (int v : bfsOrder) {
            if (sccSet.contains(v)) {
                return v;
            }
        }
        return scc.get(0);
    }

    private static <S> boolean isInitialStateId(StateGraph<S> graph, int stateId) {
        return graph.isInitialState(graph.statesById().get(stateId));
    }

    private static <S> ExecutionTrace<S> buildFullGraphPrefix(StateGraph<S> graph, int target) {
        List<TraceStep<S>> steps = new ArrayList<>();
        int cur = target;
        while (!isInitialStateId(graph, cur)) {
            TransitionEdge<S> e = graph.parentEdge(cur);
            if (e == null) {
                break;
            }
            steps.add(toTraceStep(e));
            cur = e.fromId();
        }
        Collections.reverse(steps);
        return new ExecutionTrace<>(graph.statesById().get(cur), List.copyOf(steps));
    }

    private static <S> ExecutionTrace<S> buildAvoidQTraceFromRoot(
            StateGraph<S> graph,
            Map<Integer, TransitionEdge<S>> parentInAvoidQ,
            int target) {
        List<TraceStep<S>> steps = new ArrayList<>();
        int cur = target;
        while (!isInitialStateId(graph, cur)) {
            TransitionEdge<S> e = parentInAvoidQ.get(cur);
            if (e == null) {
                break;
            }
            steps.add(toTraceStep(e));
            cur = e.fromId();
        }
        Collections.reverse(steps);
        return new ExecutionTrace<>(graph.statesById().get(cur), List.copyOf(steps));
    }

    private static <S> ExecutionTrace<S> buildLeadsToPrefix(
            StateGraph<S> graph,
            int s0Node,
            Map<Integer, TransitionEdge<S>> parentInAvoidQ,
            int target) {
        // Part 1: shortest BFS path in full graph from originating root -> s0Node
        List<TraceStep<S>> part1 = new ArrayList<>();
        int cur = s0Node;
        while (!isInitialStateId(graph, cur)) {
            TransitionEdge<S> e = graph.parentEdge(cur);
            if (e == null) {
                break;
            }
            part1.add(toTraceStep(e));
            cur = e.fromId();
        }
        S originatingRoot = graph.statesById().get(cur);
        Collections.reverse(part1);

        // Part 2: shortest BFS path in V_!Q from s0Node -> target
        List<TraceStep<S>> part2 = new ArrayList<>();
        cur = target;
        while (cur != s0Node) {
            TransitionEdge<S> e = parentInAvoidQ.get(cur);
            if (e == null) {
                break;
            }
            part2.add(toTraceStep(e));
            cur = e.fromId();
        }
        Collections.reverse(part2);

        List<TraceStep<S>> all = new ArrayList<>(part1.size() + part2.size());
        all.addAll(part1);
        all.addAll(part2);
        return new ExecutionTrace<>(originatingRoot, List.copyOf(all));
    }

    private static <S> List<TraceStep<?>> buildCycle(
            StateGraph<S> graph,
            Set<Integer> scc,
            int anchor,
            Map<String, Fairness> fairGroupModes) {
        if (scc.size() == 1) {
            for (TransitionEdge<S> e : graph.outgoing(anchor)) {
                if (e.toId() == anchor) {
                    return List.of(toTraceStep(e));
                }
            }
            return List.of(new TraceStep<>(
                    "<stutter>",
                    List.of(),
                    graph.statesById().get(anchor),
                    List.of(),
                    "infinite stuttering without fairness escape"));
        }

        // Construct a guaranteed-fair closed walk starting and ending at anchor inside scc.
        // For every WF group enabled at anchor: visit either a node where it is disabled or take an internal fulfilling edge.
        // For every SF group enabled anywhere in scc: take an internal fulfilling edge (guaranteed to exist in fairScc).
        List<Map.Entry<String, Fairness>> sortedFairGroups = fairGroupModes.entrySet().stream()
                .filter(e -> e.getKey() != null && !e.getKey().isEmpty() && e.getValue() != Fairness.NONE)
                .sorted(Map.Entry.comparingByKey())
                .toList();

        List<TransitionEdge<S>> walk = new ArrayList<>();
        Set<Integer> visitedNodes = new HashSet<>();
        Set<String> fulfilledGroups = new HashSet<>();
        visitedNodes.add(anchor);
        int cur = anchor;

        for (Map.Entry<String, Fairness> entry : sortedFairGroups) {
            String group = entry.getKey();
            Fairness mode = entry.getValue();

            if (mode == Fairness.WEAK) {
                if (fulfilledGroups.contains(group) || hasDisablingNode(graph, visitedNodes, group)) {
                    continue;
                }
                List<TransitionEdge<S>> segment = findShortestPathToSatisfyWeak(graph, scc, cur, group);
                if (segment != null && !segment.isEmpty()) {
                    for (TransitionEdge<S> e : segment) {
                        walk.add(e);
                        visitedNodes.add(e.toId());
                        if (e.toId() != e.fromId() && e.fairGroup() != null) {
                            fulfilledGroups.add(e.fairGroup());
                        }
                        cur = e.toId();
                    }
                }
            } else if (mode == Fairness.STRONG) {
                if (fulfilledGroups.contains(group) || !isGroupEnabledInAny(graph, scc, group)) {
                    continue;
                }
                List<TransitionEdge<S>> segment = findShortestPathToFulfillGroup(graph, scc, cur, group);
                if (segment != null && !segment.isEmpty()) {
                    for (TransitionEdge<S> e : segment) {
                        walk.add(e);
                        visitedNodes.add(e.toId());
                        if (e.toId() != e.fromId() && e.fairGroup() != null) {
                            fulfilledGroups.add(e.fairGroup());
                        }
                        cur = e.toId();
                    }
                }
            }
        }

        if (walk.isEmpty()) {
            // No fairness detours required: shortest non-empty cycle anchor -> ... -> anchor inside SCC
            List<TransitionEdge<S>> shortest = findShortestNonEmptyPath(graph, scc, anchor, anchor);
            if (shortest == null || shortest.isEmpty()) {
                return List.of(new TraceStep<>(
                        "<stutter>",
                        List.of(),
                        graph.statesById().get(anchor),
                        List.of(),
                        "infinite loop inside SCC"));
            }
            walk.addAll(shortest);
        } else if (cur != anchor) {
            List<TransitionEdge<S>> closing = findShortestNonEmptyPath(graph, scc, cur, anchor);
            if (closing != null) {
                walk.addAll(closing);
            }
        }

        List<TraceStep<?>> cycle = new ArrayList<>(walk.size());
        for (TransitionEdge<S> e : walk) {
            cycle.add(toTraceStep(e));
        }
        return List.copyOf(cycle);
    }

    private static <S> boolean hasDisablingNode(StateGraph<S> graph, Set<Integer> nodes, String group) {
        for (int u : nodes) {
            if (!isGroupEnabledAt(graph, u, group)) {
                return true;
            }
        }
        return false;
    }

    private static <S> boolean isGroupEnabledInAny(StateGraph<S> graph, Set<Integer> nodes, String group) {
        for (int u : nodes) {
            if (isGroupEnabledAt(graph, u, group)) {
                return true;
            }
        }
        return false;
    }

    private static <S> List<TransitionEdge<S>> findShortestPathToSatisfyWeak(
            StateGraph<S> graph,
            Set<Integer> scc,
            int start,
            String group) {
        Map<Integer, TransitionEdge<S>> parent = new HashMap<>();
        Deque<Integer> queue = new ArrayDeque<>();
        Set<Integer> visited = new HashSet<>();
        visited.add(start);
        queue.add(start);

        while (!queue.isEmpty()) {
            int u = queue.poll();
            if (u != start && !isGroupEnabledAt(graph, u, group)) {
                return reconstructSegment(parent, start, u, null);
            }
            for (TransitionEdge<S> e : graph.outgoing(u)) {
                int v = e.toId();
                if (v == u || !scc.contains(v)) {
                    continue;
                }
                if (Objects.equals(group, e.fairGroup())) {
                    return reconstructSegment(parent, start, u, e);
                }
                if (visited.add(v)) {
                    parent.put(v, e);
                    queue.add(v);
                }
            }
        }
        return null;
    }

    private static <S> List<TransitionEdge<S>> findShortestPathToFulfillGroup(
            StateGraph<S> graph,
            Set<Integer> scc,
            int start,
            String group) {
        Map<Integer, TransitionEdge<S>> parent = new HashMap<>();
        Deque<Integer> queue = new ArrayDeque<>();
        Set<Integer> visited = new HashSet<>();
        visited.add(start);
        queue.add(start);

        while (!queue.isEmpty()) {
            int u = queue.poll();
            for (TransitionEdge<S> e : graph.outgoing(u)) {
                int v = e.toId();
                if (v == u || !scc.contains(v)) {
                    continue;
                }
                if (Objects.equals(group, e.fairGroup())) {
                    return reconstructSegment(parent, start, u, e);
                }
                if (visited.add(v)) {
                    parent.put(v, e);
                    queue.add(v);
                }
            }
        }
        return null;
    }

    private static <S> List<TransitionEdge<S>> findShortestNonEmptyPath(
            StateGraph<S> graph,
            Set<Integer> scc,
            int start,
            int target) {
        Map<Integer, TransitionEdge<S>> parent = new HashMap<>();
        Deque<Integer> queue = new ArrayDeque<>();
        Set<Integer> visited = new HashSet<>();

        for (TransitionEdge<S> e : graph.outgoing(start)) {
            int next = e.toId();
            if (next == start || !scc.contains(next)) {
                continue;
            }
            if (next == target) {
                return List.of(e);
            }
            if (visited.add(next)) {
                parent.put(next, e);
                queue.add(next);
            }
        }

        while (!queue.isEmpty()) {
            int u = queue.poll();
            for (TransitionEdge<S> e : graph.outgoing(u)) {
                int v = e.toId();
                if (v == u || !scc.contains(v)) {
                    continue;
                }
                if (v == target) {
                    return reconstructSegment(parent, start, u, e);
                }
                if (visited.add(v)) {
                    parent.put(v, e);
                    queue.add(v);
                }
            }
        }
        return null;
    }

    private static <S> List<TransitionEdge<S>> reconstructSegment(
            Map<Integer, TransitionEdge<S>> parent,
            int start,
            int endBeforeClosing,
            TransitionEdge<S> closingEdge) {
        List<TransitionEdge<S>> edges = new ArrayList<>();
        if (closingEdge != null) {
            edges.add(closingEdge);
        }
        int cur = endBeforeClosing;
        while (cur != start) {
            TransitionEdge<S> e = parent.get(cur);
            if (e == null) {
                break;
            }
            edges.add(e);
            cur = e.fromId();
        }
        Collections.reverse(edges);
        return edges;
    }

    private static Map<String, Fairness> toWeakFairnessMap(Set<String> fairGroups) {
        if (fairGroups == null || fairGroups.isEmpty()) {
            return Map.of();
        }
        Map<String, Fairness> map = new LinkedHashMap<>();
        for (String group : fairGroups) {
            if (group != null && !group.isEmpty()) {
                map.put(group, Fairness.WEAK);
            }
        }
        return map;
    }

    private static Map<String, Fairness> safeModes(Map<String, Fairness> fairGroupModes) {
        return fairGroupModes == null ? Map.of() : fairGroupModes;
    }

    private static <S> TraceStep<S> toTraceStep(TransitionEdge<S> edge) {
        return new TraceStep<>(
                edge.actionName(),
                edge.args(),
                edge.toState(),
                edge.effects(),
                edge.note());
    }
}
