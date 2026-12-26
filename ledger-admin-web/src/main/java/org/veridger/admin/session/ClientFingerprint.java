// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.session;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Classifies an HTTP client into a coarse, update-tolerant {@code <Browser> / <OS>} family so stolen persistent
 * tokens cannot silently cross browser/tool or OS boundaries while benign minor browser updates keep working.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ClientFingerprint {

    private static final int MAX_UA_LENGTH = 512;

    public static String classify(HttpServletRequest request) {
        return classifyUserAgent(request.getHeader("User-Agent"));
    }

    public static String classifyUserAgent(@Nullable String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return "Other / Other";
        }
        String clipped = userAgent.length() > MAX_UA_LENGTH ? userAgent.substring(0, MAX_UA_LENGTH) : userAgent;
        String ua = clipped.toLowerCase(Locale.ROOT);
        return browserOf(ua) + " / " + osOf(ua);
    }

    private static String browserOf(String ua) {
        if (ua.contains("edg/")) {
            return "Edge";
        }
        if (ua.contains("opr/") || ua.contains("opera")) {
            return "Opera";
        }
        if (ua.contains("firefox/") || ua.contains("fxios/")) {
            return "Firefox";
        }
        if (ua.contains("chrome/") || ua.contains("crios/")) {
            return "Chrome";
        }
        if (ua.contains("safari/") && !ua.contains("chrome")) {
            return "Safari";
        }
        if (ua.contains("java-http-client/")) {
            return "Java-HttpClient";
        }
        if (ua.contains("curl/")) {
            return "Curl";
        }
        return "Other";
    }

    private static String osOf(String ua) {
        if (ua.contains("windows")) {
            return "Windows";
        }
        if (ua.contains("iphone") || ua.contains("ipad") || ua.contains("ipod")) {
            return "iOS";
        }
        if (ua.contains("android")) {
            return "Android";
        }
        if (ua.contains("mac os x") || ua.contains("macintosh")) {
            return "macOS";
        }
        if (ua.contains("linux") || ua.contains("x11")) {
            return "Linux";
        }
        return "Other";
    }
}
