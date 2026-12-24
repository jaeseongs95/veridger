// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

/**
 * Startup guard of an application: the schema must be up to date (it only looks, never changes anything) and the JVM and
 * the database session must run in UTC. A failure stops the context from starting. It is made by
 * {@link LedgerSchemaGuardConfiguration}, so only the applications that import the guard have it (the command line tool
 * checks on demand, see its {@code SchemaReadiness}).
 */
@Component
@RequiredArgsConstructor
public class SchemaGuard implements InitializingBean {

    private final SchemaVerifier verifier;
    private final UtcSessionCheck utcCheck;
    private final SchemaProperties properties;

    @Override
    public void afterPropertiesSet() {
        verifier.verify();
        if (properties.requireUtc()) {
            utcCheck.verify();
        }
    }
}
