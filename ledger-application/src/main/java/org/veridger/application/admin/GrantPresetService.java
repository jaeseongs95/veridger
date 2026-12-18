// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.write.Rows;
import org.veridger.database.repository.GrantPresetRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.GrantPreset;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.value.VisibleText;

/**
 * Manages owner-defined reusable session permission presets ({@code grant_preset} + {@code grant_preset_scope}).
 *
 * <p>Presets follow strict copy-on-apply semantics: creating, updating, or deleting a preset never touches existing
 * {@code session_grant} rows. All mutations serialize through {@code Counter.OWNER_AUDIT} via
 * {@link OwnerAuditWriter#recordFirst} so the {@link GrantPreset#MAX_PRESETS} cap and case-insensitive name uniqueness
 * hold atomically under concurrency.
 */
@Service
@Transactional
public class GrantPresetService {

    /** Input for creating a new session permission preset. */
    public record CreateCommand(String name, String description, List<String> scopes, Integer defaultExpiryDays) {
    }

    /** Input for updating an existing preset with optimistic lock {@code expectedVersion}. */
    public record UpdateCommand(String presetId, long expectedVersion, String name, String description,
            List<String> scopes, Integer defaultExpiryDays) {
    }

    /** Input for deleting an existing preset with optimistic lock {@code expectedVersion}. */
    public record DeleteCommand(String presetId, long expectedVersion) {
    }

    private final GrantPresetRepository repository;
    private final OwnerAuditWriter audit;
    private final Clock clock;

    public GrantPresetService(GrantPresetRepository repository, OwnerAuditWriter audit, Clock clock) {
        this.repository = repository;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<GrantPreset> list() {
        return repository.findAll();
    }

    /** Creates a custom permission preset, enforcing name uniqueness, scope validity, expiry range, and the 50-preset cap. */
    public GrantPreset create(CreateCommand command, OwnerIdentity actor) {
        ValidatedInput input = validateInput(command == null ? null : command.name(),
                command == null ? null : command.description(),
                command == null ? null : command.scopes(),
                command == null ? null : command.defaultExpiryDays());
        String presetId = UUID.randomUUID().toString();
        return audit.recordFirst(actor, OwnerAction.GRANT_PRESET_ADD, presetId, () -> {
            if (repository.count() >= GrantPreset.MAX_PRESETS) {
                throw new ConflictException(ConflictCode.GRANT_PRESET_LIMIT,
                        List.of(Integer.toString(GrantPreset.MAX_PRESETS)));
            }
            if (repository.existsByNameKey(input.nameKey(), null)) {
                throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("grant_preset " + input.name()));
            }
            Instant now = clock.instant();
            GrantPreset preset = new GrantPreset(presetId, input.name(), input.description(), input.scopes(),
                    input.defaultExpiryDays(), 1L, now, now);
            try {
                repository.insert(preset, input.nameKey());
            } catch (DuplicateKeyException duplicate) {
                throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("grant_preset " + input.name()),
                        duplicate);
            }
            return preset;
        }, saved -> auditDetail(saved.name(), saved.scopes(), saved.defaultExpiryDays()));
    }

    /** Updates a custom permission preset when {@code expectedVersion} matches the stored version. */
    public GrantPreset update(UpdateCommand command, OwnerIdentity actor) {
        if (command == null || command.presetId() == null || command.presetId().isBlank()) {
            throw ValidationException.invalid("presetId", ValidationReason.REQUIRED);
        }
        String presetId = command.presetId().strip();
        ValidatedInput input = validateInput(command.name(), command.description(), command.scopes(),
                command.defaultExpiryDays());
        return audit.recordFirst(actor, OwnerAction.GRANT_PRESET_EDIT, presetId, () -> {
            GrantPreset existing = repository.findById(presetId)
                    .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("grant_preset", presetId)));
            if (existing.version() != command.expectedVersion()) {
                throw Rows.versionConflict("grant_preset", presetId, command.expectedVersion(), existing.version());
            }
            if (repository.existsByNameKey(input.nameKey(), presetId)) {
                throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("grant_preset " + input.name()));
            }
            Instant now = clock.instant();
            boolean changed;
            try {
                changed = repository.update(presetId, input.name(), input.nameKey(), input.description(),
                        input.defaultExpiryDays(), input.scopes(), command.expectedVersion(), now);
            } catch (DuplicateKeyException duplicate) {
                throw new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("grant_preset " + input.name()),
                        duplicate);
            }
            if (!changed) {
                throw Rows.versionConflict("grant_preset", presetId, command.expectedVersion(), existing.version());
            }
            return new GrantPreset(presetId, input.name(), input.description(), input.scopes(),
                    input.defaultExpiryDays(), existing.version() + 1L, existing.createdAt(), now);
        }, saved -> auditDetail(saved.name(), saved.scopes(), saved.defaultExpiryDays()));
    }

    /** Deletes a custom permission preset when {@code expectedVersion} matches; never modifies issued session grants. */
    public void delete(DeleteCommand command, OwnerIdentity actor) {
        if (command == null || command.presetId() == null || command.presetId().isBlank()) {
            throw ValidationException.invalid("presetId", ValidationReason.REQUIRED);
        }
        String presetId = command.presetId().strip();
        audit.recordFirst(actor, OwnerAction.GRANT_PRESET_DEL, presetId, () -> {
            GrantPreset existing = repository.findById(presetId)
                    .orElseThrow(() -> new LookupException(LookupCode.NOT_FOUND, List.of("grant_preset", presetId)));
            if (existing.version() != command.expectedVersion()) {
                throw Rows.versionConflict("grant_preset", presetId, command.expectedVersion(), existing.version());
            }
            if (!repository.delete(presetId, command.expectedVersion())) {
                throw Rows.versionConflict("grant_preset", presetId, command.expectedVersion(), existing.version());
            }
            return existing;
        }, deleted -> "name=" + deleted.name() + " scopes=" + deleted.scopeCount());
    }

    private record ValidatedInput(String name, String nameKey, String description, List<Scope> scopes,
            Integer defaultExpiryDays) {
    }

    private static ValidatedInput validateInput(String rawName, String rawDescription, List<String> rawScopes,
            Integer defaultExpiryDays) {
        if (rawName == null || rawName.isBlank()) {
            throw ValidationException.invalid("name", ValidationReason.REQUIRED);
        }
        String nfcName = Normalizer.normalize(rawName, Normalizer.Form.NFC);
        rejectDisallowedCodePoint("name", nfcName);
        String name = GrantPreset.stripUnicodeWhitespace(nfcName);
        if (name.isEmpty()) {
            throw ValidationException.invalid("name", ValidationReason.REQUIRED);
        }
        if (name.length() > GrantPreset.NAME_MAX) {
            throw ValidationException.invalid("name", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(GrantPreset.NAME_MAX));
        }
        String description = null;
        if (rawDescription != null && !rawDescription.isBlank()) {
            String nfcDesc = Normalizer.normalize(rawDescription, Normalizer.Form.NFC);
            rejectDisallowedCodePoint("description", nfcDesc);
            String strippedDesc = GrantPreset.stripUnicodeWhitespace(nfcDesc);
            if (!strippedDesc.isEmpty()) {
                if (strippedDesc.length() > GrantPreset.DESCRIPTION_MAX) {
                    throw ValidationException.invalid("description", ValidationReason.MUST_BE_AT_MOST_CHARS,
                            Integer.toString(GrantPreset.DESCRIPTION_MAX));
                }
                description = strippedDesc;
            }
        }
        if (rawScopes == null || rawScopes.isEmpty()) {
            throw ValidationException.invalid("scopes", ValidationReason.MUST_NAME_A_SCOPE,
                    Tokens.allowed(Scope.assignable().toArray(Scope[]::new)));
        }
        Scope[] assignable = Scope.assignable().toArray(Scope[]::new);
        Set<Scope> parsed = new LinkedHashSet<>();
        for (String token : rawScopes) {
            parsed.add(Tokens.parse("scopes", token, assignable));
        }
        if (defaultExpiryDays != null
                && (defaultExpiryDays < GrantPreset.EXPIRY_DAYS_MIN || defaultExpiryDays > GrantPreset.EXPIRY_DAYS_MAX)) {
            throw ValidationException.invalid("defaultExpiryDays", ValidationReason.OUT_OF_RANGE,
                    Integer.toString(GrantPreset.EXPIRY_DAYS_MIN), Integer.toString(GrantPreset.EXPIRY_DAYS_MAX));
        }
        String nameKey = GrantPreset.normalizeNameKey(name);
        if (nameKey.isEmpty()) {
            throw ValidationException.invalid("name", ValidationReason.REQUIRED);
        }
        if (nameKey.length() > GrantPreset.NAME_KEY_MAX) {
            throw ValidationException.invalid("name", ValidationReason.MUST_BE_AT_MOST_CHARS,
                    Integer.toString(GrantPreset.NAME_MAX));
        }
        return new ValidatedInput(name, nameKey, description, List.copyOf(parsed), defaultExpiryDays);
    }

    private static void rejectDisallowedCodePoint(String field, String text) {
        OptionalInt disallowed = GrantPreset.firstDisallowedCodePoint(text);
        if (disallowed.isPresent()) {
            throw ValidationException.invalid(field, ValidationReason.CONTAINS_CONTROL_CHAR,
                    VisibleText.codePointName(disallowed.getAsInt()));
        }
    }

    private static String auditDetail(String name, List<Scope> scopes, Integer defaultExpiryDays) {
        String joined = scopes.stream().map(Scope::token).collect(Collectors.joining(","));
        String expiry = defaultExpiryDays == null ? "none" : defaultExpiryDays + "d";
        return "name=" + name + " scopes=" + joined + " default_expiry=" + expiry;
    }
}
