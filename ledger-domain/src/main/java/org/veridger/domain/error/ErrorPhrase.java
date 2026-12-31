// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import lombok.Getter;

/**
 * The words that the product itself puts into the arguments of a message. A failure carries them in English, which logs and stored
 * refusals keep; a reader gets the text {@link #messageKey()} of {@code messages/ledger-subjects} in the own language. A producer
 * writes the argument with {@link #text}, so the words that are recognized are the words that are written. A value of a user, a
 * name, a path or an identifier that must be typed as it is, is not a phrase.
 */
public enum ErrorPhrase {

    SIZE("phrase.SIZE", "size", "ARTIFACT_HASH_MISMATCH"),
    SIZE_DECLARED("phrase.SIZE_DECLARED", "size {0}, declared {1}", "ARTIFACT_HASH_MISMATCH"),
    CHUNK_PAST_DECLARED_SIZE("phrase.CHUNK_PAST_DECLARED_SIZE", "Chunk bytes exceed declared size {0}", "ARTIFACT_HASH_MISMATCH"),
    CHUNK_NOT_RECORDED("phrase.CHUNK_NOT_RECORDED", "a chunk is not recorded", "ARTIFACT_INCOMPLETE"),
    RECEIVED_BYTES("phrase.RECEIVED_BYTES", "received {0} of {1} bytes", "ARTIFACT_INCOMPLETE"),
    FILE_LIST_TOO_LARGE("phrase.FILE_LIST_TOO_LARGE",
            "Normalized file list exceeds the configured {0} KiB limit ({1} bytes)", "ARTIFACT_LIMIT"),
    STAGING_BUDGET("phrase.STAGING_BUDGET", "Staging upload budget exceeded ({0} > {1})", "ARTIFACT_LIMIT"),
    ATTACHMENT_BUDGET("phrase.ATTACHMENT_BUDGET", "Total kept attachments plus open uploads budget exceeded", "ARTIFACT_LIMIT"),
    CHUNK_COUNT("phrase.CHUNK_COUNT", "Upload exceeds maximum chunk count ({0}) for declared size {1}", "ARTIFACT_LIMIT"),
    FILE_TOO_LARGE("phrase.FILE_TOO_LARGE", "File is larger than the limit ({0} > {1})", "ARTIFACT_LIMIT"),
    TEST_INGEST_BUDGET("phrase.TEST_INGEST_BUDGET", "test_ingest_budget", "ARTIFACT_LIMIT"),
    NOT_A_KEY_ID("phrase.NOT_A_KEY_ID", "(not a key id)", "ARTIFACT_KEY_MISSING"),
    LINK_IN_STORAGE("phrase.LINK_IN_STORAGE", "a link stands where a file of the storage belongs", "ARTIFACT_STORAGE_UNSAFE"),
    FOLDER_NOT_OWN("phrase.FOLDER_NOT_OWN",
            "a folder of the storage is expected, not a link or a junction", "ARTIFACT_STORAGE_UNSAFE"),
    KEYS_IN_STORAGE("phrase.KEYS_IN_STORAGE",
            "the keys must be kept outside the folder of the files that they protect", "ARTIFACT_STORAGE_UNSAFE"),
    FILE_MISSING("phrase.FILE_MISSING", "a regular file is expected, but nothing is there", "ARTIFACT_STORAGE_UNSAFE"),
    FILE_EXPECTED_NOT_LINK("phrase.FILE_EXPECTED_NOT_LINK",
            "a regular file is expected, not a link or a directory", "ARTIFACT_STORAGE_UNSAFE"),
    DIRECTORY_EXPECTED_NOT_FILE("phrase.DIRECTORY_EXPECTED_NOT_FILE",
            "a directory is expected, not a file", "ARTIFACT_STORAGE_UNSAFE"),
    FILE_EXPECTED_NOT_DIRECTORY("phrase.FILE_EXPECTED_NOT_DIRECTORY",
            "a regular file is expected, not a directory", "ARTIFACT_STORAGE_UNSAFE"),
    DIRECTORY_MISSING("phrase.DIRECTORY_MISSING", "a directory is expected, but nothing is there", "ARTIFACT_STORAGE_UNSAFE"),
    NEW_PATH_EXPOSED("phrase.NEW_PATH_EXPOSED", "newly created path is exposed: {0}", "ARTIFACT_STORAGE_UNSAFE"),
    NO_FILE_PROTECTION("phrase.NO_FILE_PROTECTION",
            "the volume has neither POSIX permissions nor ACLs", "ARTIFACT_STORAGE_UNSAFE", "OAUTH_KEY_STORAGE_UNSAFE"),
    SERVICE_ACCOUNT_UNKNOWN("phrase.SERVICE_ACCOUNT_UNKNOWN", "the service account is not known to the file system",
            "ARTIFACT_STORAGE_UNSAFE", "OAUTH_KEY_STORAGE_UNSAFE"),
    PROCESS_ACCOUNT_UNKNOWN("phrase.PROCESS_ACCOUNT_UNKNOWN", "the account of this process is not known to the file system",
            "ARTIFACT_STORAGE_UNSAFE", "OAUTH_KEY_STORAGE_UNSAFE"),
    OAUTH_DIRECTORY_EXPOSED("phrase.OAUTH_DIRECTORY_EXPOSED",
            "oauth key directory permissions are exposed", "OAUTH_KEY_STORAGE_UNSAFE"),
    OAUTH_DIRECTORY_THROUGH_LINK("phrase.OAUTH_DIRECTORY_THROUGH_LINK",
            "oauth key directory must not traverse a symbolic link", "OAUTH_KEY_STORAGE_UNSAFE"),
    OAUTH_PATH_NOT_DIRECTORY("phrase.OAUTH_PATH_NOT_DIRECTORY", "oauth key path is not a directory", "OAUTH_KEY_STORAGE_UNSAFE"),
    OAUTH_DIRECTORY_IS_LINK("phrase.OAUTH_DIRECTORY_IS_LINK",
            "oauth key directory must not be a symbolic link", "OAUTH_KEY_STORAGE_UNSAFE"),
    OAUTH_FILE_IS_LINK("phrase.OAUTH_FILE_IS_LINK", "oauth key file must not be a symbolic link", "OAUTH_KEY_STORAGE_UNSAFE"),
    OAUTH_FILE_NOT_REGULAR("phrase.OAUTH_FILE_NOT_REGULAR", "oauth key file must be a regular file", "OAUTH_KEY_STORAGE_UNSAFE"),
    OAUTH_FILE_EXPOSED("phrase.OAUTH_FILE_EXPOSED", "oauth key file permissions are exposed", "OAUTH_KEY_STORAGE_UNSAFE"),
    OAUTH_NEW_FILE_EXPOSED("phrase.OAUTH_NEW_FILE_EXPOSED", "newly created oauth key file is exposed", "OAUTH_KEY_STORAGE_UNSAFE"),
    NO_SIGNING_KEY("phrase.NO_SIGNING_KEY", "no oauth signing key on disk may sign", "OAUTH_SIGNING_KEY_UNUSABLE"),
    PASSKEY_SIGNATURE("phrase.PASSKEY_SIGNATURE", "signature", "PASSKEY_ASSERTION_INVALID"),
    PASSKEY_SESSION("phrase.PASSKEY_SESSION", "session", "PASSKEY_ASSERTION_INVALID"),
    PASSKEY_CHALLENGE("phrase.PASSKEY_CHALLENGE", "challenge", "PASSKEY_ASSERTION_INVALID"),
    PASSKEY_RESPONSE("phrase.PASSKEY_RESPONSE", "response", "PASSKEY_ASSERTION_INVALID"),
    DRIVER_REFUSED("phrase.DRIVER_REFUSED", "the jar or the class cannot be used for a driver", "DRIVER_INVALID"),
    DRIVER_JAR_PATH_MISSING("phrase.DRIVER_JAR_PATH_MISSING", "the jar path is missing", "DRIVER_INVALID"),
    DRIVER_CLASS_NAME_MISSING("phrase.DRIVER_CLASS_NAME_MISSING", "the driver class name is missing", "DRIVER_INVALID"),
    DRIVER_EMBEDDED("phrase.DRIVER_EMBEDDED",
            "the ledger database must be a database system that the operator installs; the embedded "
            + "database H2 cannot be the ledger database",
            "DRIVER_INVALID"),
    DRIVER_SETTING_MISSING("phrase.DRIVER_SETTING_MISSING", "{0} is missing", "DRIVER_INVALID"),
    DRIVER_DIGEST_MISMATCH("phrase.DRIVER_DIGEST_MISMATCH",
            "digest mismatch for {0}: registered {1} but the file is {2}", "DRIVER_INVALID"),
    DRIVER_PATH_NOT_ABSOLUTE("phrase.DRIVER_PATH_NOT_ABSOLUTE", "the jar path must be absolute: {0}", "DRIVER_INVALID"),
    DRIVER_PATH_DOT_SEGMENTS("phrase.DRIVER_PATH_DOT_SEGMENTS",
            "the jar path must not contain '..' or '.' segments: {0}", "DRIVER_INVALID"),
    DRIVER_PATH_PLACEHOLDER("phrase.DRIVER_PATH_PLACEHOLDER",
            "the jar path must not contain '${' (a configuration placeholder would be resolved when the "
            + "registration is read): {0}",
            "DRIVER_INVALID"),
    DRIVER_PATH_IS_DIRECTORY("phrase.DRIVER_PATH_IS_DIRECTORY", "the jar path is a directory: {0}", "DRIVER_INVALID"),
    DRIVER_JAR_MISSING("phrase.DRIVER_JAR_MISSING", "the jar does not exist: {0}", "DRIVER_INVALID"),
    DRIVER_JAR_UNREADABLE("phrase.DRIVER_JAR_UNREADABLE", "the jar is not readable: {0}", "DRIVER_INVALID"),
    DRIVER_JAR_NOT_REGULAR("phrase.DRIVER_JAR_NOT_REGULAR", "the jar is not a regular file: {0}", "DRIVER_INVALID"),
    DRIVER_JAR_CHANGED("phrase.DRIVER_JAR_CHANGED", "the jar changed while it was read: {0}", "DRIVER_INVALID"),
    DRIVER_CANNOT_READ("phrase.DRIVER_CANNOT_READ", "cannot read {0}", "DRIVER_INVALID"),
    DRIVER_COPY_NOT_MADE("phrase.DRIVER_COPY_NOT_MADE", "cannot make a private copy of the jar", "DRIVER_INVALID"),
    DRIVER_COPY_NOT_WRITTEN("phrase.DRIVER_COPY_NOT_WRITTEN", "cannot write the private copy of the jar", "DRIVER_INVALID"),
    DRIVER_COPY_NOT_READ("phrase.DRIVER_COPY_NOT_READ", "cannot read the private copy of the jar", "DRIVER_INVALID"),
    DRIVER_ARCHIVE_EMPTY("phrase.DRIVER_ARCHIVE_EMPTY", "the file is an empty archive: {0}", "DRIVER_INVALID"),
    DRIVER_NOT_ARCHIVE("phrase.DRIVER_NOT_ARCHIVE", "the file is not a jar archive: {0}", "DRIVER_INVALID"),
    DRIVER_CLASS_NOT_DRIVER("phrase.DRIVER_CLASS_NOT_DRIVER", "class {0} does not implement java.sql.Driver", "DRIVER_INVALID"),
    DRIVER_CLASS_NOT_IN_JAR("phrase.DRIVER_CLASS_NOT_IN_JAR", "class {0} is not in {1}", "DRIVER_INVALID"),
    DRIVER_CLASS_NO_CONSTRUCTOR("phrase.DRIVER_CLASS_NO_CONSTRUCTOR",
            "class {0} has no public no-argument constructor", "DRIVER_INVALID"),
    DRIVER_CLASS_NOT_INSTANTIABLE("phrase.DRIVER_CLASS_NOT_INSTANTIABLE",
            "class {0} cannot be instantiated: {1}", "DRIVER_INVALID"),
    DRIVER_URL_UNREADABLE("phrase.DRIVER_URL_UNREADABLE", "the driver cannot read the JDBC URL {0}", "DRIVER_INVALID"),
    DRIVER_URL_REFUSED("phrase.DRIVER_URL_REFUSED", "the driver does not accept the JDBC URL {0}", "DRIVER_INVALID"),
    DRIVER_CANNOT_CONNECT("phrase.DRIVER_CANNOT_CONNECT", "cannot connect with the registered driver", "DRIVER_INVALID"),
    REGISTRATION_UNREADABLE("phrase.REGISTRATION_UNREADABLE", "the registration file {0} cannot be read", "DRIVER_INVALID"),
    REGISTRATION_INCOMPLETE("phrase.REGISTRATION_INCOMPLETE",
            "the registration file {0} does not name the jar, the class-name, the sha256 and the "
            + "registered-at of a driver",
            "DRIVER_INVALID"),
    DEFAULT_COLLATION("phrase.DEFAULT_COLLATION", "the default collation of the database", "DATABASE_COLLATION_INSENSITIVE"),
    ANY_GRANT("phrase.ANY_GRANT", "any", "SESSION_NOT_GRANTED"),
    OAUTH_DISABLED("phrase.OAUTH_DISABLED", "disabled", "NOT_FOUND"),
    AND_MORE("phrase.AND_MORE", "{0} +{1} more", "MILESTONE_NOT_READY"),
    /* Two reasons of a list; it is taken apart before the reasons themselves. */
    BOTH("phrase.BOTH", "{0}; also {1}", "MILESTONE_NOT_READY"),
    MILESTONE_OPEN_ITEMS("phrase.MILESTONE_OPEN_ITEMS", "{0} has {1} open item(s)", "MILESTONE_NOT_READY"),
    MILESTONE_UNMET_TESTS("phrase.MILESTONE_UNMET_TESTS", "{0} has {1} unmet test case(s)", "MILESTONE_NOT_READY"),
    RECORD_NO_CASE("phrase.RECORD_NO_CASE", "{0} has no test case", "MILESTONE_NOT_READY"),
    RECORD_FAILED("phrase.RECORD_FAILED", "{0} has a failed test case", "MILESTONE_NOT_READY"),
    RECORD_NOT_RUN("phrase.RECORD_NOT_RUN", "{0} has a test case that has not passed", "MILESTONE_NOT_READY"),
    RECORD_PARTIAL("phrase.RECORD_PARTIAL", "{0} is checked only in part", "MILESTONE_NOT_READY"),
    STANDING_NO_CASE("phrase.STANDING_NO_CASE", "without a test case", "COVERAGE_INCOMPLETE"),
    STANDING_FAILED("phrase.STANDING_FAILED", "with a failed test case", "COVERAGE_INCOMPLETE"),
    STANDING_NOT_RUN("phrase.STANDING_NOT_RUN", "with a test case that has not passed", "COVERAGE_INCOMPLETE"),
    STANDING_PARTIAL("phrase.STANDING_PARTIAL", "checked only in part", "COVERAGE_INCOMPLETE"),
    ACTION_CREATE("phrase.ACTION_CREATE", "create", "EXISTS_ONLY_FOR"),
    ACTION_EDIT("phrase.ACTION_EDIT", "edit", "EXISTS_ONLY_FOR"),
    UNUSED_ATTRIBUTE("phrase.UNUSED_ATTRIBUTE", "unused attribute", "EXISTS_ONLY_FOR"),
    STATUS_IS("phrase.STATUS_IS", "status {0}", "EXISTS_ONLY_FOR"),
    IANA_TIME_ZONE("phrase.IANA_TIME_ZONE", "IANA time zone", "MUST_MATCH"),
    LIVE_DOWNLOAD_TICKET("phrase.LIVE_DOWNLOAD_TICKET", "a live download ticket", "MUST_MATCH"),
    SIZE_AND_SHA256("phrase.SIZE_AND_SHA256", "size and sha256", "MUST_BE_EXACTLY_ONE_OF"),
    DCR_CLIENT("phrase.DCR_CLIENT", "DCR oauth_client", "CANNOT_BE_SAVED"),
    TYPE_STRING("phrase.TYPE_STRING", "String", "WRONG_TYPE"),
    TYPE_JSON_STRING("phrase.TYPE_JSON_STRING", "string", "WRONG_TYPE"),
    TYPE_INTEGER("phrase.TYPE_INTEGER", "Integer", "WRONG_TYPE"),
    TYPE_INT("phrase.TYPE_INT", "int", "WRONG_TYPE"),
    TYPE_LONG("phrase.TYPE_LONG", "Long", "WRONG_TYPE"),
    TYPE_PRIMITIVE_LONG("phrase.TYPE_PRIMITIVE_LONG", "long", "WRONG_TYPE"),
    TYPE_NUMBER("phrase.TYPE_NUMBER", "Number", "WRONG_TYPE"),
    TYPE_BOOLEAN("phrase.TYPE_BOOLEAN", "Boolean", "WRONG_TYPE"),
    TYPE_PRIMITIVE_BOOLEAN("phrase.TYPE_PRIMITIVE_BOOLEAN", "boolean", "WRONG_TYPE"),
    TYPE_LIST("phrase.TYPE_LIST", "List", "WRONG_TYPE"),
    TYPE_SET("phrase.TYPE_SET", "Set", "WRONG_TYPE"),
    TYPE_ARRAY("phrase.TYPE_ARRAY", "array", "WRONG_TYPE"),
    TYPE_MAP("phrase.TYPE_MAP", "Map", "WRONG_TYPE"),
    NO_FILES_LISTED("phrase.NO_FILES_LISTED", "no files listed", "ATTACHMENTS_FILE_INVALID"),
    NOT_A_REGULAR_FILE("phrase.NOT_A_REGULAR_FILE", "not a regular file", "ATTACHMENTS_FILE_INVALID"),
    CHANGED_WHILE_SENT("phrase.CHANGED_WHILE_SENT", "changed while being sent", "ATTACHMENTS_FILE_INVALID"),
    LARGER_THAN_BYTES("phrase.LARGER_THAN_BYTES", "larger than {0} bytes", "IO_FAILED"),
    NOT_A_JSON_OBJECT("phrase.NOT_A_JSON_OBJECT", "it is not a JSON object", "TESTS_MIGRATE_FILE_INVALID"),
    NO_INSTALL_DEFAULT("phrase.NO_INSTALL_DEFAULT", "no install default named {0}", "SEED_UNAVAILABLE"),
    INSTALL_DEFAULT_NOT_NUMBER("phrase.INSTALL_DEFAULT_NOT_NUMBER", "the install default {0} is no number", "SEED_UNAVAILABLE"),
    TEMPORARY_FILE("phrase.TEMPORARY_FILE", "temp", "TESTS_OUT_FAILED"),
    EXPORT_MISSING("phrase.EXPORT_MISSING", "missing", "RULES_EXPORT_DRIFT");

    /** A phrase that was recognized: the key of its text and the values that stand in it. */
    public record Match(String messageKey, List<String> arguments) {
    }

    /**
     * The phrases, those without a value first, then the one that joins two and then the longer words first, so the closest
     * one is found.
     */
    private static final List<ErrorPhrase> BY_PRECEDENCE = Arrays.stream(values()).sorted(Comparator
            .comparing((ErrorPhrase phrase) -> phrase.holes)
            .thenComparing(phrase -> phrase != BOTH)
            .thenComparing(phrase -> phrase.format.length(), Comparator.reverseOrder())).toList();

    /** A place of the format: {@code {0}}, {@code {1}}, and so on. */
    private static final Pattern PLACE = Pattern.compile("\\{(\\d+)}");

    private final String messageKey;
    private final String format;
    /** The error codes and validation reasons whose arguments may be this phrase. */
    @Getter
    private final Set<String> scopes;
    private final Pattern pattern;
    private final boolean holes;

    /**
     * @param messageKey {@code phrase.<name of the constant>}, written out so that the key can be found from its text
     * @param format the English words, with {@code {0}}, {@code {1}} ... where a value stands, in that order
     * @param scopes the error codes and validation reasons whose arguments may be this phrase
     */
    ErrorPhrase(String messageKey, String format, String... scopes) {
        this.messageKey = messageKey;
        this.format = format;
        this.scopes = Set.of(scopes);
        String[] words = format.split("\\{\\d}", -1);
        this.holes = words.length > 1;
        this.pattern = Pattern.compile(String.join("(.*)", Arrays.stream(words).map(Pattern::quote).toList()), Pattern.DOTALL);
    }

    public String messageKey() {
        return messageKey;
    }

    /**
     * The English argument with {@code values} in the places of the format. The places are filled in one pass, so a value
     * that holds a place such as {@code {0}} stays as it is.
     */
    public String text(Object... values) {
        return PLACE.matcher(format).replaceAll(place -> {
            int index = Integer.parseInt(place.group(1));
            return Matcher.quoteReplacement(index < values.length ? String.valueOf(values[index]) : place.group());
        });
    }

    /** The phrase that {@code argument} is, among those of the error code or validation reason named {@code scope}. */
    public static Optional<Match> match(String scope, String argument) {
        for (ErrorPhrase phrase : BY_PRECEDENCE) {
            if (phrase.scopes.contains(scope)) {
                Matcher matcher = phrase.pattern.matcher(argument);
                if (matcher.matches()) {
                    return Optional.of(new Match(phrase.messageKey(),
                            IntStream.rangeClosed(1, matcher.groupCount()).mapToObj(matcher::group).toList()));
                }
            }
        }
        return Optional.empty();
    }
}
