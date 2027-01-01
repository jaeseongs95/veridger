// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;
package org.veridger.mcp.support;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.mcp.catalog.ToolCatalog;
import org.veridger.testing.TestOwners;

/**
 * The common codes that one test sets on a server that other tests share. Their names are of this run alone, and
 * closing retires every one of them (a code is never deleted) and lets the server send the notice of that, so a run
 * leaves the tools listing what they listed before it.
 */
public final class OwnCodes implements AutoCloseable {

    private final ApplicationContext context;
    private final String run = UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
    private final Map<String, CodeCommand> retirements = new LinkedHashMap<>();

    public OwnCodes(ApplicationContext context) {
        this.context = context;
    }

    /** A code of this run that begins with the stem. */
    public String code(String stem) {
        return stem + "_" + run;
    }

    /** Sets a code of this run as the admin web or the command line would. */
    public void set(CodeCommand command) {
        context.getBean(CommonCodeService.class).set(command, TestOwners.OWNER);
        String group = Objects.requireNonNull(command.group());
        String code = Objects.requireNonNull(command.code());
        retirements.put(group + "/" + code, CodeChanges.inactive(group, code));
    }

    @Override
    public void close() {
        CommonCodeService codes = context.getBean(CommonCodeService.class);
        new TransactionTemplate(context.getBean(PlatformTransactionManager.class)).executeWithoutResult(
                _ -> retirements.values().forEach(retirement -> codes.set(retirement, TestOwners.OWNER)));
        context.getBean(ToolCatalog.class).refreshIfChanged();
    }
}
