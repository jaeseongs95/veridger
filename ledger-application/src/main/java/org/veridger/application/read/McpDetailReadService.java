// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.ReadGate;

/**
 * {@link ReadGate}-enforcing MCP facade for entity detail, batch lookup, and ADR reads. Each MCP tool adapter invokes
 * a single method here in one read-only transaction.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class McpDetailReadService {

    private final ReadGate readGate;
    private final VerifiedDetailService verifiedDetails;
    private final GetWithDetailsService get;
    private final AdrReadService adrs;
    private final ReviewGuidelineNotices notices;

    public Noticed<VerifiedDetailService.Issue> issue(@Nullable String actor, String id) {
        ReadGate.ReadSession session = readGate.openAnyRead(actor);
        return noticed(session, verifiedDetails.issue(id, session.allowedProjects()));
    }

    public Noticed<VerifiedDetailService.Spec> spec(@Nullable String actor, String id) {
        ReadGate.ReadSession session = readGate.openAnyRead(actor);
        return noticed(session, verifiedDetails.spec(id, session.allowedProjects()));
    }

    public Noticed<VerifiedDetailService.Task> task(@Nullable String actor, String id) {
        ReadGate.ReadSession session = readGate.openAnyRead(actor);
        return noticed(session, verifiedDetails.task(id, session.allowedProjects()));
    }

    public Noticed<GetWithDetailsService.Detailed> get(@Nullable String actor, List<String> ids,
            @Nullable Boolean includeDetails) {
        ReadGate.ReadSession session = readGate.openAnyRead(actor);
        return noticed(session, get.get(ids, includeDetails, session.allowedProjects()));
    }

    public AdrReadService.AdrDetail adr(@Nullable String actor, String id) {
        ReadGate.ReadSession session = readGate.openAnyRead(actor);
        return adrs.detail(id, session.allowedProjects());
    }

    public Page<AdrReadService.AdrItem> adrs(@Nullable String actor, AdrReadService.ListQuery query) {
        readGate.openProjectRead(actor, query.project());
        return adrs.list(query);
    }

    /** What was read, with the notice for a reviewer: these reads give the version that a verdict needs. */
    private <T> Noticed<T> noticed(ReadGate.ReadSession session, T read) {
        return new Noticed<>(read, notices.forAuthor(session.author()));
    }
}
