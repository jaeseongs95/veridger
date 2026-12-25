// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import java.time.Instant;
import java.util.List;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.admin.HostKeyService;
import org.veridger.application.admin.HostKeyService.PresentedCommand;
import org.veridger.application.admin.HostKeyService.PresentedRegistration;
import org.veridger.domain.model.HostKey;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The public keys of the client PCs as JSON: what the commands {@code host-key-list}, {@code host-key-register} and
 * {@code host-key-revoke} do, through the same {@link HostKeyService}. A key arrives as its text, never as a path of the
 * server.
 */
@RestController
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class HostKeysApiController {

    /** A live key: its fingerprint is what the owner compares, so the key itself is left out. */
    public record LiveHostKey(String label, String fingerprint, Instant registeredAt, String registeredBy) {

        static LiveHostKey of(HostKey key) {
            return new LiveHostKey(key.label(), key.fingerprint(), key.registeredAt(), key.registeredBy());
        }
    }

    /** The live keys, ordered by label. */
    public record HostKeyList(List<LiveHostKey> hostKeys) {

        static HostKeyList of(List<HostKey> live) {
            return new HostKeyList(live.stream().map(LiveHostKey::of).toList());
        }
    }

    /**
     * The label of the PC, what its hook command {@code host-key} printed (the public key alone or the three lines) and the
     * fingerprint that the owner read there.
     */
    public record RegisterRequest(@Nullable String label, @Nullable String publicKey, @Nullable String fingerprint) {

        PresentedCommand command() {
            return new PresentedCommand(label, publicKey, fingerprint);
        }

        /** Spring writes a request to the log at DEBUG, and somebody may send a private key by mistake. */
        @Override
        public String toString() {
            return "RegisterRequest[***]";
        }
    }

    /** {@code created} is false when the key was live under the label already; {@code server} is the one a block names. */
    public record Registered(String label, String fingerprint, boolean created, @Nullable String server) {

        static ResponseEntity<Registered> answer(PresentedRegistration done) {
            return ResponseEntity.status(done.created() ? HttpStatus.CREATED : HttpStatus.OK)
                    .body(new Registered(done.label(), done.fingerprint(), done.created(), done.server()));
        }
    }

    /** The key that was closed. */
    public record Revoked(String label, String fingerprint) {

        static Revoked of(HostKeyService.Revoked key) {
            return new Revoked(key.label(), key.fingerprint());
        }
    }

    private final HostKeyService hostKeys;

    @GetMapping("/api/host-keys")
    HostKeyList live() {
        return HostKeyList.of(hostKeys.liveKeys());
    }

    @PostMapping("/api/host-keys")
    ResponseEntity<Registered> register(@RequestBody RegisterRequest request, OwnerIdentity actor) {
        return Registered.answer(hostKeys.registerPresented(request.command(), actor));
    }

    /** {@code key} is the fingerprint, in any letter case, or the label. */
    @PostMapping("/api/host-keys/{key}/revoke")
    Revoked revoke(@PathVariable("key") String key, OwnerIdentity actor) {
        return Revoked.of(hostKeys.revoke(key, actor));
    }
}
