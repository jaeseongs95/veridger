// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.web;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The parameters of an {@code application/x-www-form-urlencoded} body, decoded by the rules of the container (Tomcat 11,
 * {@code org.apache.tomcat.util.http.Parameters}), so that a form sent in chunks is read as the same form sent with a length.
 * Pairs are split on {@code &} and {@code =} in the bytes, an empty pair ({@code &&}) is skipped, and a name without {@code =} has
 * the empty value. {@code +} is a space and {@code %XY} the byte {@code XY}. The bytes are then decoded with the charset of the
 * request, and a malformed or unmappable sequence is an error. A broken escape ({@code %Z1}, a {@code %} at the end), an empty name
 * with a value ({@code =x}) or bytes that are not text in the charset make the whole body invalid: the container refuses the whole
 * body with 400 rather than dropping a pair. So does a body with more pairs than the request may still have. The container counts every
 * parameter of a request (of its query and of its body, {@code maxParameterCount}) and fails the request past that number, so a
 * body is read only up to it and never holds more values than the container would have taken.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class FormBody {

    /**
     * The parameters in the order of the body, the values of a repeated name in their order; {@code null} when the body is not a valid
     * form or has more than {@code maxPairs} pairs (an empty pair, {@code &&}, is no pair). Decoding stops at the first pair past
     * {@code maxPairs}.
     */
    static @Nullable Map<String, List<String>> parse(byte[] body, Charset charset, int maxPairs) {
        Map<String, List<String>> parameters = new LinkedHashMap<>();
        int pairs = 0;
        int start = 0;
        while (start <= body.length) {
            int end = indexOf(body, (byte) '&', start, body.length);
            if (start != end) {
                pairs++;
                if (pairs > maxPairs || !addPair(parameters, body, start, end, charset)) {
                    return null;
                }
            }
            start = end + 1;
        }
        return parameters;
    }

    private static boolean addPair(Map<String, List<String>> into, byte[] body, int start, int end, Charset charset) {
        int equals = indexOf(body, (byte) '=', start, end);
        if (equals == start) {
            return false;
        }
        String name = decode(body, start, equals, charset);
        String value = equals == end ? "" : decode(body, equals + 1, end, charset);
        if (name == null || value == null) {
            return false;
        }
        into.computeIfAbsent(name, _ -> new ArrayList<>()).add(value);
        return true;
    }

    private static int indexOf(byte[] body, byte wanted, int from, int to) {
        for (int index = from; index < to; index++) {
            if (body[index] == wanted) {
                return index;
            }
        }
        return to;
    }

    private static @Nullable String decode(byte[] body, int from, int to, Charset charset) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(to - from);
        int index = from;
        while (index < to) {
            byte current = body[index];
            if (current == '%') {
                if (index + 2 >= to) {
                    return null;
                }
                int high = Character.digit(body[index + 1], 16);
                int low = Character.digit(body[index + 2], 16);
                if (high < 0 || low < 0) {
                    return null;
                }
                bytes.write((high << 4) | low);
                index += 3;
            } else {
                bytes.write(current == '+' ? ' ' : current);
                index++;
            }
        }
        try {
            return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        } catch (CharacterCodingException notText) {
            return null;
        }
    }
}
