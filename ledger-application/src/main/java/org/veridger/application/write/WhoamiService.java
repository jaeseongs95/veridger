// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.gate.McpCallerResolver;
import org.veridger.application.gate.ToolCall;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.ProjectId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.read.ReviewGuidelineNotices;

/** What a declared author may do right now (read only). */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class WhoamiService {

    /** One live grant. */
    public record GrantView(String project, String scope, @Nullable Instant expiresAt) {
    }

    /**
     * The author, whether its format is valid, whether this caller can perform reviewer verifications (either via the
     * reviewer channel or by holding any live {@link Scope#VERIFY} grant on the unified MCP connection), the resolved
     * login label, and the live grants; for a reviewer what to read before a verdict.
     */
    public record Whoami(String author, boolean authorFormatOk, boolean canVerifyLogin, String login,
            List<GrantView> grants, @Nullable String reviewNotice) {

        public Whoami {
            grants = List.copyOf(grants);
        }
    }

    private final McpCallerResolver callerResolver;
    private final GrantStateRepository grants;
    private final ReviewGuidelineNotices notices;
    private final Clock clock;

    /**
     * @param actor the signed {@code _hostAttestation} token of the host (author {@code <vendor>:<session-id>}); null or blank is
     *              HOST_ATTESTATION_REQUIRED.
     */
    public Whoami whoami(@Nullable String actor, Channel channel) {
        return whoami(actor, channel, null);
    }

    /** As {@link #whoami(String, Channel)}, with the grants of one project only when {@code projectFilter} names it. */
    public Whoami whoami(@Nullable String actor, Channel channel, @Nullable String projectFilter) {
        ProjectId project = projectFilter == null ? null : ProjectId.of(projectFilter);
        return switch (callerResolver.prove(actor, ToolCall.current(), "")) {
            case McpCallerResolver.Proof.MalformedAuthor malformed ->
                new Whoami(malformed.text(), false, channel.mayVerify(), channel.login(), List.of(), null);
            case McpCallerResolver.Proof.Proven proven -> {
                List<SessionGrant> live = grants.findLive(proven.author(), clock.instant());
                boolean canVerify = channel.mayVerify() || live.stream().anyMatch(grant -> grant.scope() == Scope.VERIFY);
                String login = canVerify ? Channel.REVIEWER.login() : channel.login();
                List<GrantView> views = live.stream()
                        .filter(grant -> project == null || Objects.equals(grant.projectId(), project))
                        .map(WhoamiService::view).toList();
                yield new Whoami(proven.author().value(), true, canVerify, login, views, notices.forGrants(live));
            }
        };
    }

    private static GrantView view(SessionGrant grant) {
        return new GrantView(grant.projectId().value(), grant.scope().token(), grant.expiresAt());
    }
}
