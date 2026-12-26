// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import java.time.Instant;
import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The session grants as JSON: what the commands {@code grants}, {@code grant} and {@code revoke} do, through the same
 * {@link GrantService}.
 */
@RestController
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class GrantsApiController {

    /** A live grant; {@code expiresAt} is null for one without an end. */
    public record Grant(long id, String author, String project, String scope, @Nullable Instant expiresAt,
            @Nullable String note) {

        static Grant of(SessionGrant grant) {
            return new Grant(grant.id(), grant.authorId().value(), grant.projectId().value(), grant.scope().token(),
                    grant.expiresAt(), grant.note());
        }
    }

    /** The live grants, ordered by author, project and scope. */
    public record GrantList(List<Grant> grants) {

        static GrantList of(List<SessionGrant> live) {
            return new GrantList(live.stream().map(Grant::of).toList());
        }
    }

    /** One grant per scope; {@code expiresAt} is an ISO-8601 time with {@code Z} or an offset. */
    public record GrantRequest(@Nullable String author, @LedgerField("project_id") @Nullable String project,
            @Nullable List<String> scopes, @Nullable String expiresAt, @LedgerField("grant_note") @Nullable String note) {
    }

    /** The ids of the new grants in the order of the scopes; a scope that was named twice has one. */
    public record Granted(List<Long> grantIds) {
    }

    /**
     * All live grants of the author, those of one project, or the one of a scope of it. Only an absent field widens what is
     * revoked: a blank one is refused, so that a value that got lost does not take every grant of the author.
     */
    public record RevokeRequest(@Nullable String author, @LedgerField("project_id") @Nullable String project,
            @Nullable String scope) {

        RevokeCommand command() {
            return new RevokeCommand(author, notBlank("project", project), notBlank("scope", scope));
        }

        private static @Nullable String notBlank(String field, @Nullable String value) {
            if (value != null && value.isBlank()) {
                throw ValidationException.invalid(field, ValidationReason.MUST_NOT_BE_BLANK);
            }
            return value;
        }
    }

    /** How many live grants were closed, which may be none. */
    public record Revoked(int revoked) {
    }

    private final GrantService grants;

    @GetMapping("/api/grants")
    GrantList all() {
        return GrantList.of(grants.liveAll());
    }

    /** An author that is named but empty is refused, not read as every author. */
    @GetMapping(path = "/api/grants", params = "author")
    GrantList ofAuthor(@RequestParam("author") String author) {
        return GrantList.of(grants.live(author));
    }

    @PostMapping("/api/grants")
    @ResponseStatus(HttpStatus.CREATED)
    Granted grant(@RequestBody GrantRequest request, OwnerIdentity actor) {
        return new Granted(grants.grant(new GrantCommand(request.author(), request.project(), request.scopes(),
                request.expiresAt(), request.note()), actor));
    }

    @PostMapping("/api/grants/revoke")
    Revoked revoke(@RequestBody RevokeRequest request, OwnerIdentity actor) {
        return new Revoked(grants.revoke(request.command(), actor));
    }
}
