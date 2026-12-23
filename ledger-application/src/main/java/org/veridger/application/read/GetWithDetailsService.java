// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.ProjectId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The lookup of {@code ledger_get}: the exact ids, and on request the full details of the entities found. It puts the
 * two reads of {@link GetService} and {@link DetailService} behind one call, so a caller (the MCP tool) calls one service
 * method and the check of the number of ids stays here, before anything is read.
 */
@Service
@Transactional(readOnly = true)
public class GetWithDetailsService {

    /** The most ids a call may carry when details are asked for (the details of one entity are large). */
    public static final int MAX_DETAIL_IDS = 10;

    /**
     * The items found and the ids not found, with the details of the items found when they were asked for ({@code adrs}
     * are the details of the architecture decision records among them, in the order of the request).
     */
    public record Detailed(GetService.Result result, DetailService.@Nullable Details details,
            @Nullable List<AdrReadService.AdrDetail> adrs) {
    }

    private final GetService get;
    private final DetailService detail;
    private final AdrReadService adrs;

    public GetWithDetailsService(GetService get, DetailService detail, AdrReadService adrs) {
        this.get = get;
        this.detail = detail;
        this.adrs = adrs;
    }

    /**
     * @param includeDetails whether the details of the items found are read too; {@code null} is false
     * @return the lookup; {@code details} is {@code null} when they were not asked for
     * @throws ValidationException VALIDATION_FAILED on {@code ids} (MUST_HOLD_ITEMS) when details are asked for and
     *         more than {@link #MAX_DETAIL_IDS} ids are given, before anything is read
     */
    public Detailed get(@Nullable List<@Nullable String> ids, @Nullable Boolean includeDetails) {
        return get(ids, includeDetails, null);
    }

    public Detailed get(@Nullable List<@Nullable String> ids, @Nullable Boolean includeDetails,
            @Nullable Set<ProjectId> allowedProjects) {
        boolean withDetails = Boolean.TRUE.equals(includeDetails);
        if (withDetails && ids != null && ids.size() > MAX_DETAIL_IDS) {
            throw ValidationException.invalid("ids", ValidationReason.MUST_HOLD_ITEMS, "1",
                    Integer.toString(MAX_DETAIL_IDS));
        }
        GetService.Result result = get.get(ids, allowedProjects);
        if (!withDetails) {
            return new Detailed(result, null, null);
        }
        List<AdrReadService.AdrDetail> adrDetails = result.items().stream()
                .filter(item -> Objects.equals(HistoryEntity.ADR.token(), item.entity()))
                .map(item -> adrs.detail(item.id(), allowedProjects))
                .toList();
        return new Detailed(result, detail.details(result.items(), allowedProjects), adrDetails);
    }
}
