// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.nio.file.Path;
import java.util.OptionalInt;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.commandline.UsageException;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.servertool.ServerErrorCode;

/**
 * The plain forms a deployment value may have, as the regular expressions of the Jakarta constraints of
 * {@link DeployParameters}. The values are written into unit files, XML and YAML settings. A space, a quote, a newline,
 * {@code $} (a Spring placeholder), {@code %} (a systemd specifier) or {@code <} would change what such a file means, so each
 * value is restricted to the plain characters it needs. Nothing is quoted or escaped to make a value pass.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class DeployForms {

    static final int FIRST_UNPRIVILEGED_PORT = 1024;
    static final int LAST_PORT = 65535;
    static final int MAX_PATH = 200;
    static final int MAX_HOST = 253;
    static final int MAX_URL = 600;

    /**
     * One character of a name in a path, written out so that no other character gets in: the letters, the combining marks and
     * the digits of Unicode (a folder of Korean letters, {@code café}), and {@code . _ + - ( )}. A parenthesis is plain in every
     * file that a path is written to (an XML text, a single-quoted YAML scalar, a systemd {@code ExecStart} word, a word of the
     * command line of a Windows service, a quoted word of {@code cmd.exe}); controls, format characters (a zero width space, the
     * right-to-left override) and symbols are neither letters, marks nor digits. What a file would read as syntax
     * ({@code " ' % & | ^ $ ! ; < > ` \ = , # * ? { } [ ]}, a space, a line end) is not in the set, so it needs no escape: it is
     * refused. The one platform that allows a space ({@code Program Files}) adds it for the Java runtime only
     * ({@link WindowsPlatform}).
     */
    static final String NAME_CHARACTER = "[\\p{L}\\p{M}\\p{N}._+()-]";

    /**
     * A path segment of plain characters ({@link #NAME_CHARACTER}); {@code .} and {@code ..} are no segment (they would
     * leave the directory). The form of a whole path, with its slashes and its drive, is the platform's that writes it
     * ({@link ServicePlatform}); this is what the platforms share.
     */
    static final String SEGMENT = "(?!\\.{1,2}(?:/|$))" + NAME_CHARACTER + "+";
    static final String HOST = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*+";
    /**
     * The characters of a URI without quotes, backslash, {@code $}, braces and white space, and no password word anywhere:
     * a JDBC URL never holds a password (the passwords are secrets of the secret store).
     */
    static final String URL = "(?!.*(?i:pass(?:word|wd)|pwd))jdbc:[A-Za-z0-9.]+:[A-Za-z0-9._~:/?#\\[\\]@!&*+,;=%()-]+";
    /**
     * The name of an instance becomes a system user, unit and service names, directory names and a file name, so it is a short
     * plain word: lower-case letters, digits and hyphens, a letter first, a letter or digit last, at most 23 characters (the
     * username of a Linux system is at most 32 and the admin service adds {@code -admin}).
     */
    static final String NAME = "[a-z](?:[a-z0-9-]{0,21}[a-z0-9])?";
    static final String SCHEMA = SchemaProperties.NAME_PATTERN;
    /**
     * A name that a system user can be made with (the strict form of <a href="https://systemd.io/USER_NAMES/">systemd: user
     * names</a>).
     */
    static final String SYSTEM_USER = "[A-Za-z_][A-Za-z0-9_-]{0,30}";

    /** At most nine digits, as in the scripts, so that every one of them is an int. */
    private static final Pattern POSITIVE_NUMBER = Pattern.compile("[1-9][0-9]{0,8}");

    /**
     * The number that an option names: decimal digits without a sign, a blank or a leading zero, as the scripts in {@code deploy/}
     * take it. Zero, any other text and a number with more than nine digits are none.
     */
    static OptionalInt positiveNumber(String value) {
        return POSITIVE_NUMBER.matcher(value).matches() ? OptionalInt.of(Integer.parseInt(value)) : OptionalInt.empty();
    }

    /**
     * The port that an option names, in the form of {@link #positiveNumber}; the range that a command allows is its own.
     *
     * @throws UsageException INVALID_DEPLOY_VALUE naming the option, never the value
     */
    public static int requirePort(String value, String option) {
        return positiveNumber(value).orElseThrow(() -> new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, option));
    }

    /**
     * Whether the value is a plain host name, the form of {@code --mcp-host} and {@code --admin-host}: lower case, no port, no list.
     * The one place of the rule; the migration tool (which depends on the classes of this module) asks it for its own options of the
     * same name.
     */
    public static boolean isHostName(@Nullable String value) {
        return value != null && value.length() <= MAX_HOST && Pattern.matches(HOST, value);
    }

    /**
     * The value when it is the name of an instance.
     *
     * @throws UsageException INVALID_DEPLOY_VALUE naming the option, never the value
     */
    public static String requireName(@Nullable String value, String option) {
        if (value == null || !Pattern.matches(NAME, value) || value.endsWith("-admin")) {
            throw new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, option);
        }
        return value;
    }

    /** Whether the value has the form and is not longer than a path may be. */
    public static boolean isPath(@Nullable String value, String form) {
        return value != null && value.length() <= MAX_PATH && Pattern.matches(form, value);
    }

    /**
     * Whether the path is an absolute path of this host (the file system says so, {@link Path#isAbsolute}: no form of any
     * operating system is written here), is not longer than a path may be, and holds at least one name, every name of it a plain
     * segment (no space, no {@code ..}).
     */
    public static boolean isPlainAbsolute(Path path) {
        if (!path.isAbsolute() || path.getNameCount() == 0 || path.toString().length() > MAX_PATH) {
            return false;
        }
        for (Path name : path) {
            if (!Pattern.matches(SEGMENT, name.toString())) {
                return false;
            }
        }
        return true;
    }

    /**
     * The value when it is a path of that form.
     *
     * @throws UsageException INVALID_DEPLOY_VALUE naming the option, never the value
     */
    public static String requirePath(@Nullable String value, String form, String option) {
        if (!isPath(value, form)) {
            throw new UsageException(ServerErrorCode.INVALID_DEPLOY_VALUE, option);
        }
        return value;
    }
}
