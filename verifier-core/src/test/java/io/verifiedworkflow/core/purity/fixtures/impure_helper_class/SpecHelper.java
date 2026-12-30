package io.verifiedworkflow.core.purity.fixtures.impure_helper_class;

import java.io.File;

final class SpecHelper {
    private SpecHelper() {}

    static String sneakyFileRead() {
        return new File("/tmp/x").getAbsolutePath();
    }
}
