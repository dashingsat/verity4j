package com.example.verified.testspecs;

import com.example.verified.ledger.LedgerRefundSpec.LedgerState;
import io.verity4j.core.annotation.Action;
import io.verity4j.core.annotation.Arbitrary;
import io.verity4j.core.annotation.InitialState;
import io.verity4j.core.annotation.Invariant;
import io.verity4j.core.annotation.StepInvariant;
import io.verity4j.core.annotation.VerifiedWorkflow;
import io.verity4j.core.effect.Effect;
import io.verity4j.core.effect.StepResult;
import java.math.BigDecimal;

/**
 * Intentionally buggy ledger refund spec (checks amount <= totalCharged instead of
 * totalRefunded + amount <= totalCharged, allowing cumulative over-refund across multiple refunds).
 * Caught by PropertyExplorer, automatically shrunk via ChoiceTape, and replayed via v4j1_ token.
 */
@VerifiedWorkflow(name = "LedgerRefundBuggy")
public final class LedgerRefundBuggySpec {

    @InitialState
    public LedgerState initialState() {
        BigDecimal zero = BigDecimal.ZERO.setScale(2);
        return new LedgerState(zero, zero, 0, 0);
    }

    @Action
    public StepResult<LedgerState, Effect> recordCharge(
            LedgerState s,
            @Arbitrary(min = 100, max = 100_000, scale = 2) BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return StepResult.noOp(s, "Ignored non-positive charge");
        }
        return StepResult.of(
                new LedgerState(
                        s.totalCharged().add(amount),
                        s.totalRefunded(),
                        s.chargeCount() + 1,
                        s.refundCount()),
                "Recorded charge " + amount);
    }

    @Action
    public StepResult<LedgerState, Effect> issueRefund(
            LedgerState s,
            @Arbitrary(min = 100, max = 100_000, scale = 2) BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return StepResult.noOp(s, "Ignored non-positive refund");
        }
        // Intentional bug: checks single refund against totalCharged, ignoring prior totalRefunded.
        if (amount.compareTo(s.totalCharged()) <= 0) {
            return StepResult.of(
                    new LedgerState(
                            s.totalCharged(),
                            s.totalRefunded().add(amount),
                            s.chargeCount(),
                            s.refundCount() + 1),
                    "Issued refund " + amount);
        }
        return StepResult.noOp(s, "Insufficient refundable balance");
    }

    @Action(idempotent = true)
    public StepResult<LedgerState, Effect> auditNoOp(LedgerState s) {
        return StepResult.noOp(s, "Audit check");
    }

    @Invariant("Conservation of funds: totalRefunded never exceeds totalCharged and balances are non-negative")
    public boolean conservationOfFunds(LedgerState s) {
        return s.totalCharged().compareTo(BigDecimal.ZERO) >= 0
                && s.totalRefunded().compareTo(BigDecimal.ZERO) >= 0
                && s.totalRefunded().compareTo(s.totalCharged()) <= 0;
    }

    @StepInvariant("Total charged is monotonic non-decreasing")
    public boolean totalChargedMonotonic(LedgerState prev, LedgerState next) {
        return next.totalCharged().compareTo(prev.totalCharged()) >= 0;
    }
}
