// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The secrets of a JDBC URL: the one reading of a URL for showing it ({@link #mask}) and for refusing it on a command line
 * ({@link #carriesPassword}). Only what is certainly no secret is shown; where the reading is in doubt, the whole of the doubtful
 * part is taken as secret.
 *
 * <p>Credentials end at the last {@code @} of the URL, as a password may hold any character. A user name is shown only when it is
 * a plain name followed by the separator of its password ({@code //name:password@}, or {@code name/password@} of Oracle).
 *
 * <p>A parameter is secret by the end of its name, read after percent decoding, without case, without the {@code _},
 * {@code -}, {@code .}, blanks and control characters that drivers join words with, and without the digits that number it. A
 * private key given as the value is a secret; the path of a key file is none. The value ends at the delimiter of its form:
 * {@code &} in a query, {@code ;} in a property list. Where the form or the end is not certain, all that follows is secret.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class JdbcUrlSecrets {

    private static final String SCHEME = "jdbc:";
    private static final String ORACLE = "jdbc:oracle:";
    private static final String MASK = "***";
    /**
     * The ends of the names as {@link #isSecretName} reads them. {@code privatekeybase} is the {@code private_key_base64} of
     * Snowflake, {@code keyvaultproviderclientkey} the client secret of Azure Key Vault for SQL Server (its {@code clientKey} is a
     * path), {@code pvtkey} the {@code OAuthPvtKey} of BigQuery.
     */
    private static final List<String> SECRET_NAME_ENDS = List.of("password", "passwd", "pwd", "pass", "passphrase", "passcode",
            "secret", "token", "apikey", "secretkey", "accesskey", "privatekey", "privatekeybase", "pvtkey",
            "keyvaultproviderclientkey");
    private static final String BETWEEN_WORDS = "_-.";
    /** What can stand before a parameter name; only the first three say where its value ends. */
    private static final String BEFORE_A_NAME = "?&;(,=";

    /** The part of a URL from {@code from} up to, not including, {@code to}. */
    private record Span(int from, int to) {
    }

    /** The URL with every secret replaced. */
    public static String mask(String url) {
        List<Span> secrets = new ArrayList<>(parameters(url));
        userInfo(url).ifPresent(secrets::add);
        secrets.sort(Comparator.comparingInt(Span::from));
        StringBuilder shown = new StringBuilder(url.length());
        int copied = 0;
        boolean masked = false;
        for (Span secret : secrets) {
            // one that begins inside what is already masked only makes the masked part longer
            if (!masked || secret.from() > copied) {
                shown.append(url, copied, secret.from()).append(MASK);
                masked = true;
            }
            copied = Math.max(copied, secret.to());
        }
        return shown.append(url, copied, url.length()).toString();
    }

    /**
     * Whether a value is a JDBC URL that holds a password: a secret parameter, also an empty one, or a password of the user
     * information that is not empty.
     */
    public static boolean carriesPassword(String value) {
        return value.regionMatches(true, start(value), SCHEME, 0, SCHEME.length())
                && (!parameters(value).isEmpty() || userInfo(value).filter(secret -> secret.from() < secret.to()).isPresent());
    }

    /** Behind the blanks and control characters that a URL may begin with. */
    private static int start(String url) {
        int at = 0;
        while (at < url.length() && VisibleText.isBlankOrControl(url.charAt(at))) {
            at++;
        }
        return at;
    }

    private static Optional<Span> userInfo(String url) {
        int last = url.lastIndexOf('@');
        if (last < 0) {
            return Optional.empty();
        }
        int start = start(url);
        int scheme = start;
        while (scheme < url.length() && isSchemeCharacter(url.charAt(scheme))) {
            scheme++;
        }
        boolean oracle = url.regionMatches(true, start, ORACLE, 0, ORACLE.length());
        // Oracle is looked at first: a "//" behind its user name is not the one of an authority
        if (!oracle && scheme > start && url.charAt(scheme - 1) == ':' && url.startsWith("//", scheme)) {
            return authority(url, scheme + 2, last);
        }
        int from = credentialsStart(url, start, oracle);
        if (last < from) {
            // the last @ stands inside the scheme, so nothing before it can be told apart
            return Optional.of(new Span(start, last));
        }
        int name = nameEnd(url, from, last);
        if (oracle && name > from && name < last && url.charAt(name) == '/') {
            return Optional.of(new Span(name + 1, last));
        }
        // a plain name alone is an Oracle user without a password
        boolean none = from == last || oracle && name == last;
        return none ? Optional.empty() : Optional.of(new Span(from, last));
    }

    /** The user information of {@code scheme://}, which starts at {@code from}. */
    private static Optional<Span> authority(String url, int from, int last) {
        if (last < from) {
            return Optional.of(new Span(0, last));
        }
        int name = nameEnd(url, from, last);
        if (name == last) {
            return Optional.empty();
        }
        if (name > from && url.charAt(name) == ':') {
            return Optional.of(new Span(name + 1, last));
        }
        return isInAParameter(url, from, last) ? Optional.empty() : Optional.of(new Span(from, last));
    }

    /** Where the credentials of a URL without an authority start: behind {@code jdbc:oracle:<type>:} or {@code jdbc:<name>:}. */
    private static int credentialsStart(String url, int start, boolean oracle) {
        if (!url.regionMatches(true, start, SCHEME, 0, SCHEME.length())) {
            return start;
        }
        int from = oracle ? start + ORACLE.length() : start + SCHEME.length();
        int end = nameEnd(url, from, url.length());
        return end < url.length() && url.charAt(end) == ':' ? end + 1 : from;
    }

    private static boolean isSchemeCharacter(char c) {
        return Character.isLetterOrDigit(c) || "+._-:".indexOf(c) >= 0;
    }

    /** The end of the plain name that starts at {@code from}. */
    private static int nameEnd(String url, int from, int to) {
        int at = from;
        while (at < to && (Character.isLetterOrDigit(url.charAt(at)) || "_.-$#".indexOf(url.charAt(at)) >= 0)) {
            at++;
        }
        return at;
    }

    /**
     * Whether the {@code @} at {@code last} certainly belongs to the value of a parameter: there is no colon before it, which
     * could separate a user name from a password, and a parameter with its equals sign has begun.
     */
    private static boolean isInAParameter(String url, int from, int last) {
        int delimiter = -1;
        boolean equals = false;
        for (int at = from; at < last; at++) {
            char c = url.charAt(at);
            if (c == ':' || c == '@') {
                return false;
            }
            if (c == '?' || c == '&' || c == ';') {
                delimiter = at;
                equals = false;
            } else if (c == '=') {
                equals = true;
            }
        }
        return delimiter >= 0 && equals;
    }

    private static List<Span> parameters(String url) {
        List<Span> values = new ArrayList<>();
        int query = url.indexOf('?');
        int before = -1;
        int at = 0;
        while (at < url.length()) {
            char c = url.charAt(at);
            if (c == '=' && isSecretName(url.substring(before + 1, at))) {
                int from = at + 1;
                // only plain spaces are shown: anything else behind the equals sign may be the password's own
                while (url.startsWith(" ", from)) {
                    from++;
                }
                int to = valueEnd(url, from, delimiter(url, before, query));
                values.add(new Span(from, to));
                // the delimiter that ends the value is read next, as what stands before the following name
                at = to;
                before = to - 1;
                continue;
            }
            if (BEFORE_A_NAME.indexOf(c) >= 0) {
                before = at;
            }
            at++;
        }
        return values;
    }

    private static boolean isSecretName(String written) {
        String name = decoded(written);
        StringBuilder words = new StringBuilder(name.length());
        for (int at = 0; at < name.length(); at++) {
            char c = name.charAt(at);
            if (BETWEEN_WORDS.indexOf(c) < 0 && !VisibleText.isBlankOrControl(c)) {
                words.append(c);
            }
        }
        int end = words.length();
        while (end > 0 && Character.isDigit(words.charAt(end - 1))) {
            end--;
        }
        String read = words.substring(0, end).toLowerCase(Locale.ROOT);
        return SECRET_NAME_ENDS.stream().anyMatch(read::endsWith);
    }

    /** Percent decoding in one pass, also of what was encoded more than once. */
    private static String decoded(String written) {
        StringBuilder name = new StringBuilder(written.length());
        for (int i = 0; i < written.length(); i++) {
            name.append(written.charAt(i) == '+' ? ' ' : written.charAt(i));
            int at = name.length() - 3;
            while (at >= 0 && name.charAt(at) == '%') {
                int high = Character.digit(name.charAt(at + 1), 16);
                int low = Character.digit(name.charAt(at + 2), 16);
                if (high < 0 || low < 0) {
                    break;
                }
                name.setLength(at);
                name.append((char) (high * 16 + low));
                at = name.length() - 3;
            }
        }
        return name.toString();
    }

    /**
     * What ends the value of the parameter that stands behind {@code before}: {@code &} in a query, {@code ;} in a property
     * list without a query, and 0 where neither is certain.
     */
    private static char delimiter(String url, int before, int query) {
        if (before < 0) {
            return 0;
        }
        char introducer = url.charAt(before);
        if (introducer == '?' || introducer == '&' && query >= 0 && query < before) {
            return '&';
        }
        return introducer == ';' && (query < 0 || query > before) ? ';' : 0;
    }

    /**
     * Where the value that starts at {@code start} ends: at the next {@code delimiter}. In a value that starts with a brace, as
     * SQL Server allows, a delimiter between braces is part of the password, and so is all that follows the closing brace up to
     * the delimiter. A quoted value and an escaped delimiter have no certain end, so they reach the end of the URL.
     */
    private static int valueEnd(String url, int start, char delimiter) {
        int first = start;
        while (first < url.length() && VisibleText.isBlankOrControl(url.charAt(first))) {
            first++;
        }
        if (delimiter == 0 || url.startsWith("\"", first) || url.startsWith("'", first)) {
            return url.length();
        }
        boolean braced = url.startsWith("{", first);
        int at = start;
        while (at < url.length() && url.charAt(at) != delimiter) {
            at = braced && url.charAt(at) == '{' ? afterBraces(url, at) : at + 1;
        }
        return at > start && at < url.length() && url.charAt(at - 1) == '\\' ? url.length() : at;
    }

    /** Behind the closing brace of the group at {@code open} (two closing braces stand for one inside), or the end. */
    private static int afterBraces(String url, int open) {
        int close = url.indexOf('}', open + 1);
        while (close >= 0 && url.startsWith("}", close + 1)) {
            close = url.indexOf('}', close + 2);
        }
        return close < 0 ? url.length() : close + 1;
    }
}
