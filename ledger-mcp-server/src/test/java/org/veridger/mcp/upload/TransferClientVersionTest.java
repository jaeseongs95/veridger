// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.attestation.ProductVersion;

/** CMP-09: the file transfers serve a client of the major version of the server only. */
@VeridgerKind("UNIT")
class TransferClientVersionTest {

    private static final ProductVersion SERVER = new ProductVersion(15, 2, 3);

    private static ClientVersionRefusal refused(@Nullable String header) {
        ClientVersionRefusal refusal = catchThrowableOfType(ClientVersionRefusal.class,
                () -> TransferClientVersion.require(header, SERVER));
        assertThat(refusal).as(String.valueOf(header)).isNotNull();
        assertThat(refusal.serverMajor()).isEqualTo(15);
        return refusal;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6779")
    @Test
    @DisplayName("CMP-09 no header is a client before 15.0.0, a header that is no version is shown as a dash, another major version is named; all are refused with the major version of the server")
    void otherClientsAreRefused() {
        assertThat(refused(null).clientVersion()).isEqualTo("<15.0.0");
        assertThat(refused("").clientVersion()).isEqualTo("-");
        assertThat(refused("fifteen").clientVersion()).isEqualTo("-");
        assertThat(refused("15.2").clientVersion()).isEqualTo("-");
        assertThat(refused("14.2.2").clientVersion()).isEqualTo("14.2.2");
        assertThat(refused("16.0.0").clientVersion()).isEqualTo("16.0.0");
        assertThat(refused("16.0.0").getMessage()).contains("16.0.0", "15");
        assertThat(refused("16.0.0").getStackTrace()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6780")
    @Test
    @DisplayName("CMP-09 a client of the major version of the server passes, whatever its minor and patch versions; the public check compares with the version of the build")
    void theSameMajorPasses() {
        for (String client : new String[] {"15.0.0", "15.2.3", "15.9.0", "15.0.17"}) {
            assertThatCode(() -> TransferClientVersion.require(client, SERVER)).as(client).doesNotThrowAnyException();
        }
        assertThatCode(() -> TransferClientVersion.require(ProductVersion.current().text())).doesNotThrowAnyException();
        MockHttpServletRequest withoutVersion = new MockHttpServletRequest();
        assertThat(catchThrowableOfType(ClientVersionRefusal.class,
                () -> TransferClientVersion.require(withoutVersion.getHeader(TransferHeaders.CLIENT_VERSION)))
                .serverMajor()).isEqualTo(ProductVersion.current().major());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6781")
    @Test
    @DisplayName("CMP-09 the download checks the version after the ticket and before the file is looked up or sent")
    void theDownloadRefusesBeforeTheFile() {
        AttachmentFlow flow = mock(AttachmentFlow.class);
        AttachmentDownloadTickets tickets = mock(AttachmentDownloadTickets.class);
        when(tickets.verify(any())).thenReturn(Optional.of(
                new AttachmentDownloadTickets.Claims("download", "claude:s-1", "P-ATT-0001", 1, Long.MAX_VALUE)));
        AttachmentDownloadController controller = new AttachmentDownloadController(flow, tickets);
        MockHttpServletResponse response = new MockHttpServletResponse();
        String other = new ProductVersion(ProductVersion.current().major() + 1, 0, 0).text();

        ClientVersionRefusal refusal = catchThrowableOfType(ClientVersionRefusal.class,
                () -> controller.download("ticket", other, response));

        assertThat(refusal.clientVersion()).isEqualTo(other);
        verifyNoInteractions(flow);
        assertThat(response.getContentAsByteArray()).isEmpty();
    }
}
