// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Reads newline-delimited JSON with the rules of the server reader, without a dependency: lines end at LF (a CR before it is
 * dropped), UTF-8 strictly, RFC 8259 JSON within the same bounds (line length, nesting, string, name and number length).
 * Duplicate fields and project fields are refused; every refusal names the line.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class StrictNdjson {

    private static final Set<String> FORBIDDEN_PROJECT_FIELDS = Set.of(
            "project", "project_id", "projectId", "projectID");

    /** The longest line read, in bytes, as the server reads it. */
    static final int MAX_LINE_BYTES = ManifestFormat.MAX_LINE_BYTES;

    /** The deepest nesting of objects and arrays in one line, the line object included. */
    static final int MAX_JSON_DEPTH = 16;

    /** The longest string value, in chars. */
    static final int MAX_JSON_STRING = 64 * 1024;

    /** The longest field name, in chars. */
    static final int MAX_JSON_NAME = 256;

    /** The most digits of a number, those of its fraction and its exponent included. */
    static final int MAX_JSON_NUMBER = 40;

    /** An object inside a line, by its fields. */
    record JsonObject(Map<String, @Nullable Object> fields) {
    }

    /** Strict RFC 8259 JSON object parser for one manifest line, within the bounds of the server reader. */
    static Map<String, @Nullable Object> parseJsonObject(String text, long lineNo) {
        JsonCursor cursor = new JsonCursor(text, lineNo);
        cursor.skipWhitespace();
        Map<String, @Nullable Object> obj = cursor.readObject(1);
        cursor.skipWhitespace();
        if (!cursor.eof()) {
            throw new IllegalArgumentException("trailing content after JSON object at line " + lineNo);
        }
        return obj;
    }

    /**
     * The lines of a file as the server reads them: split at LF, one CR before it dropped, strict UTF-8, bounded. It looks at each
     * byte, so it takes them from a buffer: the stream of a file would ask the system for each of them.
     */
    static final class Lines {
        private final InputStream in;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream(256);
        private final CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        @Getter(AccessLevel.PACKAGE)
        private long number;
        private boolean eof;

        Lines(InputStream content) {
            this.in = new BufferedInputStream(content);
        }

        @Nullable String next() throws IOException {
            if (eof) {
                return null;
            }
            buffer.reset();
            int b;
            while ((b = in.read()) != -1) {
                if (b == '\n') {
                    number++;
                    return decode();
                }
                if (buffer.size() >= MAX_LINE_BYTES) {
                    throw new IllegalArgumentException("line longer than " + MAX_LINE_BYTES + " bytes at line " + (number + 1));
                }
                buffer.write(b);
            }
            eof = true;
            if (buffer.size() == 0) {
                return null;
            }
            number++;
            return decode();
        }

        private String decode() {
            byte[] bytes = buffer.toByteArray();
            int length = bytes.length > 0 && bytes[bytes.length - 1] == '\r' ? bytes.length - 1 : bytes.length;
            String decoded;
            try {
                utf8.reset();
                decoded = utf8.decode(ByteBuffer.wrap(bytes, 0, length)).toString();
            } catch (CharacterCodingException notUtf8) {
                throw new IllegalArgumentException("malformed UTF-8 at line " + number, notUtf8);
            }
            return number == 1 && decoded.startsWith("\uFEFF") ? decoded.substring(1) : decoded;
        }
    }

    @RequiredArgsConstructor
    private static final class JsonCursor {

        private final String s;
        private final long lineNo;
        private int pos;

        boolean eof() {
            return pos >= s.length();
        }

        /** Skips the four whitespace characters of RFC 8259: space, tab, line feed and carriage return. */
        void skipWhitespace() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                    return;
                }
                pos++;
            }
        }

        /** An object at nesting {@code depth} (the line object is 1); its project fields are refused at the top only. */
        Map<String, @Nullable Object> readObject(int depth) {
            requireDepth(depth);
            expect('{');
            Map<String, @Nullable Object> map = new HashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                String key = readString(MAX_JSON_NAME);
                if (depth == 1 && FORBIDDEN_PROJECT_FIELDS.contains(key)) {
                    throw new IllegalArgumentException("forbidden project field at line " + lineNo);
                }
                if (map.containsKey(key)) {
                    throw new IllegalArgumentException("duplicate field '" + key + "' at line " + lineNo);
                }
                skipWhitespace();
                expect(':');
                Object val = readValue(depth);
                map.put(key, val);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                } else if (peek('}')) {
                    pos++;
                    return map;
                } else {
                    throw new IllegalArgumentException("malformed JSON object at line " + lineNo);
                }
            }
        }

        private void requireDepth(int depth) {
            if (depth > MAX_JSON_DEPTH) {
                throw new IllegalArgumentException("JSON nesting too deep at line " + lineNo);
            }
        }

        /** A value inside a container at nesting {@code depth}. */
        private @Nullable Object readValue(int depth) {
            skipWhitespace();
            if (eof()) {
                throw new IllegalArgumentException("unexpected end of JSON at line " + lineNo);
            }
            char c = s.charAt(pos);
            if (c == '"') {
                return readString(MAX_JSON_STRING);
            }
            if (c == '{') {
                return new JsonObject(readObject(depth + 1));
            }
            if (c == '[') {
                return readArray(depth + 1);
            }
            if (c == 't') {
                expectLiteral("true");
                return Boolean.TRUE;
            }
            if (c == 'f') {
                expectLiteral("false");
                return Boolean.FALSE;
            }
            if (c == 'n') {
                expectLiteral("null");
                return null;
            }
            if (c == '-' || (c >= '0' && c <= '9')) {
                return readNumber();
            }
            throw new IllegalArgumentException("unexpected JSON token at line " + lineNo);
        }

        private List<@Nullable Object> readArray(int depth) {
            requireDepth(depth);
            expect('[');
            List<@Nullable Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(readValue(depth));
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                } else if (peek(']')) {
                    pos++;
                    return list;
                } else {
                    throw new IllegalArgumentException("malformed JSON array at line " + lineNo);
                }
            }
        }

        private String readString(int maxLength) {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < s.length()) {
                if (out.length() > maxLength) {
                    throw new IllegalArgumentException("JSON string longer than " + maxLength + " at line " + lineNo);
                }
                char c = s.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    char decoded = readEscape();
                    if (Character.isHighSurrogate(decoded)) {
                        if (pos + 1 >= s.length() || s.charAt(pos) != '\\' || s.charAt(pos + 1) != 'u') {
                            throw new IllegalArgumentException("unpaired high surrogate escape at line " + lineNo);
                        }
                        pos += 2;
                        char low = readUnicodeEscape();
                        if (!Character.isLowSurrogate(low)) {
                            throw new IllegalArgumentException("unpaired high surrogate escape at line " + lineNo);
                        }
                        out.append(decoded).append(low);
                    } else if (Character.isLowSurrogate(decoded)) {
                        throw new IllegalArgumentException("unpaired low surrogate escape at line " + lineNo);
                    } else {
                        out.append(decoded);
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("unescaped control character in string at line " + lineNo);
                } else if (Character.isSurrogate(c)) {
                    if (Character.isHighSurrogate(c) && pos < s.length() && Character.isLowSurrogate(s.charAt(pos))) {
                        out.append(c).append(s.charAt(pos++));
                    } else {
                        throw new IllegalArgumentException("unpaired surrogate character in string at line " + lineNo);
                    }
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated JSON string at line " + lineNo);
        }

        private char readEscape() {
            if (pos >= s.length()) {
                throw new IllegalArgumentException("unterminated escape at line " + lineNo);
            }
            char esc = s.charAt(pos++);
            return switch (esc) {
                case '"', '\\', '/' -> esc;
                case 'b' -> '\b';
                case 'f' -> '\f';
                case 'n' -> '\n';
                case 'r' -> '\r';
                case 't' -> '\t';
                case 'u' -> readUnicodeEscape();
                default -> throw new IllegalArgumentException("invalid escape character at line " + lineNo);
            };
        }

        private char readUnicodeEscape() {
            if (pos + 4 > s.length()) {
                throw new IllegalArgumentException("invalid unicode escape at line " + lineNo);
            }
            int codeUnit = 0;
            for (int i = 0; i < 4; i++) {
                int digit = hexDigit(s.charAt(pos + i));
                if (digit < 0) {
                    throw new IllegalArgumentException("invalid unicode escape at line " + lineNo);
                }
                codeUnit = (codeUnit << 4) | digit;
            }
            pos += 4;
            return (char) codeUnit;
        }

        private static int hexDigit(char c) {
            if (c >= '0' && c <= '9') {
                return c - '0';
            }
            if (c >= 'a' && c <= 'f') {
                return 10 + (c - 'a');
            }
            if (c >= 'A' && c <= 'F') {
                return 10 + (c - 'A');
            }
            return -1;
        }

        /**
         * A number: a {@link Long} when the integer fits, a {@link BigInteger} for a longer one (a type that no field of the
         * format takes) and a {@link Double} with a fraction or an exponent. A number of more than
         * {@value #MAX_JSON_NUMBER} digits is refused; its signs, its point and the letter of its exponent do not count.
         */
        private Object readNumber() {
            int start = pos;
            if (s.charAt(pos) == '-') {
                pos++;
            }
            if (pos >= s.length()) {
                throw new IllegalArgumentException("invalid JSON number at line " + lineNo);
            }
            int digitsStart = pos;
            char firstDigit = s.charAt(pos);
            if (firstDigit == '0') {
                pos++;
                if (pos < s.length() && isDigit(s.charAt(pos))) {
                    throw new IllegalArgumentException("leading zero in JSON number at line " + lineNo);
                }
            } else if (firstDigit >= '1' && firstDigit <= '9') {
                skipDigits();
            } else {
                throw new IllegalArgumentException("invalid JSON number at line " + lineNo);
            }
            int digits = pos - digitsStart;
            boolean fractionOrExp = false;
            if (pos < s.length() && s.charAt(pos) == '.') {
                fractionOrExp = true;
                pos++;
                if (pos >= s.length() || !isDigit(s.charAt(pos))) {
                    throw new IllegalArgumentException("invalid JSON number fraction at line " + lineNo);
                }
                int fractionStart = pos;
                skipDigits();
                digits += pos - fractionStart;
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                fractionOrExp = true;
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                    pos++;
                }
                if (pos >= s.length() || !isDigit(s.charAt(pos))) {
                    throw new IllegalArgumentException("invalid JSON number exponent at line " + lineNo);
                }
                int exponentStart = pos;
                skipDigits();
                digits += pos - exponentStart;
            }
            if (digits > MAX_JSON_NUMBER) {
                throw new IllegalArgumentException("JSON number of more than " + MAX_JSON_NUMBER + " digits at line " + lineNo);
            }
            String token = s.substring(start, pos);
            if (fractionOrExp) {
                return Double.parseDouble(token);
            }
            BigInteger value = new BigInteger(token);
            return value.bitLength() < Long.SIZE ? (Object) value.longValue() : value;
        }

        private void skipDigits() {
            while (pos < s.length() && isDigit(s.charAt(pos))) {
                pos++;
            }
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }

        private void expect(char expected) {
            if (eof() || s.charAt(pos) != expected) {
                throw new IllegalArgumentException("expected '" + expected + "' at line " + lineNo);
            }
            pos++;
        }

        private void expectLiteral(String literal) {
            if (!s.startsWith(literal, pos)) {
                throw new IllegalArgumentException("invalid literal at line " + lineNo);
            }
            pos += literal.length();
        }

        private boolean peek(char c) {
            return !eof() && s.charAt(pos) == c;
        }
    }
}
