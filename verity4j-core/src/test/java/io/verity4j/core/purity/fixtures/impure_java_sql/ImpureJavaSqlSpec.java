package io.verity4j.core.purity.fixtures.impure_java_sql;

import io.verity4j.core.annotation.VerifiedWorkflow;
import java.sql.Connection;

@VerifiedWorkflow
public class ImpureJavaSqlSpec {
    public String inspectConnection(Connection connection) throws Exception {
        return connection == null ? "none" : connection.getCatalog();
    }
}
