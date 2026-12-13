// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.gate.ReadGate;

/**
 * {@link ReadGate}-enforcing MCP facade for entity detail, batch lookup, and ADR reads. Each MCP tool adapter invokes
 * a single method here in one read-only transaction.
 */
@Service
@Transactional(readOnly = true)
public class McpDetailReadService {

    private final ReadGate readGate;
    private final VerifiedDetailService verifiedDetails;
    private final DetailService details;
    private final GetWithDetailsService get;
    private final AdrReadService adrs;

    public McpDetailReadService(ReadGate readGate, VerifiedDetailService verifiedDetails, DetailService details,
            GetWithDetailsService get, AdrReadService adrs) {
        this.readGate = readGate;
        this.verifiedDetails = verifiedDetails;
        this.details = details;
        this.get = get;
        this.adrs = adrs;
    }

    public VerifiedDetailService.Issue issue(String actor, String id) {
        ReadGate.ReadSession session = readGate.openAnyRead(actor);
        return verifiedDetails.issue(id, session.allowedProjects());
    }

    public VerifiedDetailService.Spec spec(String actor, String id) {
        ReadGate.ReadSession session = readGate.openAnyRead(actor);
        return verifiedDetails.spec(id, session.allowedProjects());
    }

    public VerifiedDetailService.Task task(String actor, String id) {
        ReadGate.ReadSession session = readGate.openAnyRead(actor);
        return verifiedDetails.task(id, session.allowedProjects());
    }

    public DetailService.CriterionDetail criterion(String actor, String id) {
        ReadGate.ReadSession session = readGate.openAnyRead(actor);
        return details.criterion(id, session.allowedProjects());
    }

    public GetWithDetailsService.Detailed get(String actor, List<String> ids, Boolean includeDetails) {
        ReadGate.ReadSession session = readGate.openAnyRead(actor);
        return get.get(ids, includeDetails, session.allowedProjects());
    }

    public AdrReadService.AdrDetail adr(String actor, String id) {
        ReadGate.ReadSession session = readGate.openAnyRead(actor);
        return adrs.detail(id, session.allowedProjects());
    }

    public Page<AdrReadService.AdrItem> adrs(String actor, AdrReadService.ListQuery query) {
        readGate.openProjectRead(actor, query.project());
        return adrs.list(query);
    }
}
