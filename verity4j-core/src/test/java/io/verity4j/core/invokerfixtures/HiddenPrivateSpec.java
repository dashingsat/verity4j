package io.verity4j.core.invokerfixtures;

import io.verity4j.core.annotation.Absorbing;
import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.AlwaysEventually;
import io.verity4j.core.annotation.Eventually;
import io.verity4j.core.annotation.EventuallyAlways;
import io.verity4j.core.annotation.Fairness;
import io.verity4j.core.annotation.Goal;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Invariant;
import io.verity4j.core.annotation.LeadsTo;
import io.verity4j.core.annotation.Range;
import io.verity4j.core.annotation.StatePredicate;
import io.verity4j.core.annotation.StepInvariant;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import io.verity4j.core.engine.ExecutionTrace;

/**
 * Package-private workflow spec in a separate subpackage with private methods and a private state
 * record, verifying cross-package {@code MethodHandle} unreflection access (REQ-P4-001).
 */
@VerifiedWorkflow(name = "HiddenPrivateSpec")
@LeadsTo(from = "inProgress", to = "finished")
class HiddenPrivateSpec {

    private record HiddenState(int value, boolean done) {}

    @InitialState
    private HiddenState initial() {
        return new HiddenState(0, false);
    }

    @Action(name = "advance", fairness = Fairness.WEAK)
    private StepResult<HiddenState, Effect> advance(HiddenState s, @Range(min = 1, max = 2) int delta) {
        if (s.done()) {
            return StepResult.disabled();
        }
        int next = Math.min(3, s.value() + delta);
        return StepResult.of(new HiddenState(next, next >= 3), "advance+" + delta);
    }

    @Action(name = "settle", idempotent = true)
    private StepResult<HiddenState, Effect> settle(HiddenState s) {
        if (!s.done()) {
            return StepResult.disabled();
        }
        return StepResult.noOp(s, "settled");
    }

    @Invariant("boundedValue")
    private boolean boundedValue(HiddenState s) {
        return s.value() >= 0 && s.value() <= 3;
    }

    @StepInvariant("monotonicValue")
    private boolean monotonicValue(HiddenState prev, String actionName, HiddenState next) {
        return actionName != null && next.value() >= prev.value();
    }

    @Absorbing("doneIsTerminal")
    private boolean doneIsTerminal(HiddenState s) {
        return s.done();
    }

    @StatePredicate("inProgress")
    private boolean inProgress(HiddenState s) {
        return !s.done();
    }

    @StatePredicate("finished")
    private boolean finished(HiddenState s) {
        return s.done();
    }

    @Eventually("reachesDone")
    private boolean reachesDone(HiddenState s) {
        return s.done();
    }

    @AlwaysEventually("alwaysEventuallyDone")
    private boolean alwaysEventuallyDone(HiddenState s) {
        return s.done();
    }

    @EventuallyAlways("eventuallyAlwaysDone")
    private boolean eventuallyAlwaysDone(HiddenState s) {
        return s.done();
    }

    @Goal("reached_done_state")
    private boolean reachedDoneState(HiddenState s) {
        return s.done();
    }

    @Goal("reached_done_trace")
    private boolean reachedDoneTrace(ExecutionTrace<HiddenState> trace) {
        return trace.finalState().done() && trace.hasAction("advance");
    }
}
