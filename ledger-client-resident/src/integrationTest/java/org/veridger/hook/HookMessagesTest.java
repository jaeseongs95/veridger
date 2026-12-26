// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.context.NoSuchMessageException;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.context.support.MessageSourceSupport;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** {@link HookMessages}: the message source that the context of the hook has in the place of the one of Spring. */
@VeridgerKind("CLI")
class HookMessagesTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1343")
    @Test
    @DisplayName("the context of the hook has one message source, the one of the hook, and it is not a MessageSourceSupport")
    void theContextHasTheMessageSourceOfTheHook() {
        assertThat(HookContext.beans(MessageSource.class)).hasSize(1);
        assertThat(HookContext.bean(MessageSource.class)).isInstanceOf(HookMessages.class).isNotInstanceOf(MessageSourceSupport.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1344")
    @Test
    @DisplayName("the message source has no bundle: a default message comes back as it is, any other code is unknown")
    void theMessageSourceHasNoBundle() {
        HookMessages messages = new HookMessages();

        assertThat(messages.getMessage("a.code", new Object[] {"{0}"}, "the {0} default", Locale.KOREA)).isEqualTo("the {0} default");
        assertThat(messages.getMessage("a.code", null, null, Locale.ROOT)).isNull();
        assertThatThrownBy(() -> messages.getMessage("a.code", null, Locale.ROOT))
                .isInstanceOf(NoSuchMessageException.class).hasMessageContaining("a.code");
        assertThat(messages.getMessage(new DefaultMessageSourceResolvable(new String[] {"a.code"}, "fallback"), Locale.ROOT))
                .isEqualTo("fallback");
        assertThatThrownBy(() -> messages.getMessage(new DefaultMessageSourceResolvable(new String[] {"first", "last"}), Locale.ROOT))
                .isInstanceOf(NoSuchMessageException.class).hasMessageContaining("last");
        assertThatThrownBy(() -> messages.getMessage(new DefaultMessageSourceResolvable(null, null, null), Locale.ROOT))
                .isInstanceOf(NoSuchMessageException.class);
    }
}
