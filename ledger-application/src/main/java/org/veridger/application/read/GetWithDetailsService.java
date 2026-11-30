// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.List;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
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

    /** The items found and the ids not found, with the details of the items found when they were asked for. */
    public record Detailed(GetService.Result result, DetailService.Details details) {
    }

    private final GetService get;
    private final DetailService detail;

    public GetWithDetailsService(GetService get, DetailService detail) {
        this.get = get;
        this.detail = detail;
    }

    /**
     * @param includeDetails whether the details of the items found are read too; {@code null} is false
     * @return the lookup; {@code details} is {@code null} when they were not asked for
     * @throws ValidationException VALIDATION_FAILED on {@code ids} (MUST_HOLD_ITEMS) when details are asked for and
     *         more than {@link #MAX_DETAIL_IDS} ids are given, before anything is read
     */
    public Detailed get(List<String> ids, Boolean includeDetails) {
        boolean withDetails = Boolean.TRUE.equals(includeDetails);
        if (withDetails && ids != null && ids.size() > MAX_DETAIL_IDS) {
            throw ValidationException.invalid("ids", ValidationReason.MUST_HOLD_ITEMS, "1",
                    Integer.toString(MAX_DETAIL_IDS));
        }
        GetService.Result result = get.get(ids);
        return new Detailed(result, withDetails ? detail.details(result.items()) : null);
    }
}
