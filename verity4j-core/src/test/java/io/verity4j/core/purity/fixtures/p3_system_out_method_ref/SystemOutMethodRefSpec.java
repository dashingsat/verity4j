package io.verity4j.core.purity.fixtures.p3_system_out_method_ref;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.util.function.Consumer;

@VerifiedWorkflow
public class SystemOutMethodRefSpec {
    public void emit(String msg) {
        Consumer<String> printer = System.out::println;
        printer.accept(msg);
    }
}
