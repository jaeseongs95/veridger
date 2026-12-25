// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.hookclient.HookAnswer;
import org.veridger.hookclient.HookCall;
import org.veridger.hookclient.Wire;

/**
 * {@code POST /call}: a hook call in the body, its answer in the body of the response. Only the form of the request is checked
 * here (a declared length within the limit, a body that is a call); the secret was checked before the request got
 * this far ({@link SecretFilter}). The size is checked from the declared length before a byte of the body is read.
 */
@RestController
@RequiredArgsConstructor
final class CallController {

    private static final byte[] BUSY =
            "ledger: the resident hook program is busy with other large calls; try the call again\n".getBytes(StandardCharsets.UTF_8);
    private static final int EXIT_FAILED = 2;

    private final HookService service;
    private final CallMemory memory;
    private final Wire wire;

    @PostMapping("/call")
    ResponseEntity<byte[]> call(HttpServletRequest request) throws IOException {
        long length = request.getContentLengthLong();
        if (length < 0) {
            return ResponseEntity.status(HttpStatus.LENGTH_REQUIRED).build();
        }
        if (length > Wire.MAX_REQUEST_BYTES) {
            return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).build();
        }
        int share = memory.shareOf(length);
        if (!entered(share)) {
            return answer(new HookAnswer(EXIT_FAILED, new byte[0], BUSY));
        }
        try {
            HookCall call;
            try {
                call = wire.decodeCall(request.getInputStream());
            } catch (IOException malformed) {
                return ResponseEntity.badRequest().build();
            }
            return answer(service.answer(call));
        } finally {
            memory.leave(share);
        }
    }

    private boolean entered(int share) {
        try {
            return memory.enter(share);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private ResponseEntity<byte[]> answer(HookAnswer answer) throws IOException {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).body(wire.encode(answer));
    }
}
