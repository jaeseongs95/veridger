// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Import;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.validation.BindingResult;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.WebUtils;
import org.veridger.admin.web.ViewModeService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes a page model in the protocol of Inertia, the client library of the pages: the first request of a browser gets a small
 * HTML document that holds the page as JSON, and every later request of the page itself (it carries {@value #INERTIA}) gets the
 * JSON alone. The JSON names the React component, its properties, the address and the build of the frontend.
 */
@Component
@Import(PageValuesConfiguration.class)
public class PageRenderer {

    /** The address of the page that sent a form (src/lib/requests.ts). */
    private static final String PAGE_ADDRESS = "X-Veridger-Page";
    static final String INERTIA = "X-Inertia";
    static final String INERTIA_VERSION = "X-Inertia-Version";
    static final String INERTIA_LOCATION = "X-Inertia-Location";
    /** What an answer of a page depends on: the protocol and the build of the asking page, and the kind of its device. */
    static final String VARY = "X-Inertia, X-Inertia-Version, User-Agent, Sec-CH-UA-Mobile";

    /**
     * How an HTML page is kept: not at all, and as it is. A script that a proxy puts into a page is one the content security
     * policy refuses, so the proxy is told not to change it.
     */
    public static final CacheControl HTML_CACHE_CONTROL = CacheControl.noStore().noTransform();

    /** The component of the sign-in page (src/pages/shared/login.tsx). */
    private static final String SIGN_IN_PAGE = "login";
    /**
     * A browser sends the Fetch Metadata headers only to an address that it trusts (HTTPS, or the machine itself), which is also
     * where it can encrypt. Where it cannot, a page that asks for an encrypted history is never shown.
     */
    private static final String TRUSTED_ADDRESS_SIGN = "Sec-Fetch-Mode";

    private static final MediaType JSON_TYPE = new MediaType(MediaType.APPLICATION_JSON, StandardCharsets.UTF_8);
    private static final MediaType HTML_TYPE = new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8);

    private final PageAssets assets;
    private final PageShell shell;
    private final JsonMapper json;
    private final MessageSource messages;

    PageRenderer(PageAssets assets, PageShell shell, JsonMapper json,
            @Qualifier(PageValuesConfiguration.PERMISSION_VALUES) PermissionValues permissions, MessageSource messages) {
        this.assets = assets;
        this.shell = shell;
        this.json = json.rebuild().annotationIntrospector(new PageProperties()).addModule(permissions).build();
        this.messages = messages;
    }

    /** A page ready to be sent. */
    public record Rendered(MediaType type, HttpHeaders headers, String body) {
    }

    /** True for a request that a page of this console sent by itself, which gets the JSON of the next page. */
    public static boolean fromPage(HttpServletRequest request) {
        return "true".equals(request.getHeader(INERTIA));
    }

    /** True when the page that sent the request belongs to another build of the frontend, so the browser has to load it anew. */
    boolean outdated(HttpServletRequest request) {
        String version = request.getHeader(INERTIA_VERSION);
        return fromPage(request) && "GET".equals(request.getMethod()) && version != null && !Objects.equals(assets.version(), version);
    }

    /** The page {@code component} with the properties {@code model}, and what every page is told about the application. */
    public Rendered render(String component, Map<String, ? extends @Nullable Object> model, HttpServletRequest request,
            Locale locale) {
        Map<String, @Nullable Object> properties = new LinkedHashMap<>();
        model.forEach((name, value) -> {
            if (!name.startsWith(BindingResult.MODEL_KEY_PREFIX)) {
                properties.put(name, value);
            }
        });
        JsonNode own = json.valueToTree(properties);
        properties.put("errors", model.get("fieldErrors") == null ? Map.of() : model.get("fieldErrors"));
        Map<String, @Nullable Object> app = shell.of(component, own, request, locale);
        properties.put("app", app);
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("component", component);
        page.put("props", properties);
        page.put("url", shownAddress(request));
        page.put("version", assets.version());
        protectHistory(page, component, app, request);
        String data = json.writeValueAsString(page);
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.VARY, VARY);
        if (fromPage(request)) {
            headers.add(INERTIA, "true");
            return new Rendered(JSON_TYPE, headers, data);
        }
        String title = HtmlUtils.htmlEscape(messages.getMessage("app.name", null, locale));
        String device = String.valueOf(app.get("device"));
        headers.setCacheControl(HTML_CACHE_CONTROL);
        return new Rendered(HTML_TYPE, headers, assets.document(locale, title, data, component, device));
    }

    /**
     * Has the browser keep the pages of a signed-in console encrypted in its history, and forget the key of that when the sign-in
     * page arrives, so that going back after a sign-out shows none of them.
     */
    private static void protectHistory(Map<String, Object> page, String component, Map<String, @Nullable Object> app,
            HttpServletRequest request) {
        if (SIGN_IN_PAGE.equals(component)) {
            page.put("clearHistory", true);
        } else if (Boolean.TRUE.equals(app.get("console")) && Boolean.TRUE.equals(app.get("signedIn"))
                && request.getHeader(TRUSTED_ADDRESS_SIGN) != null) {
            page.put("encryptHistory", true);
        }
    }

    /** The address the browser shows: that of the page, also when the page came as the answer to one of its forms. */
    private static String shownAddress(HttpServletRequest request) {
        String sender = request.getHeader(PAGE_ADDRESS);
        boolean form = !"GET".equals(request.getMethod()) && !"HEAD".equals(request.getMethod());
        return form && sender != null && ViewModeService.isLocalAddress(sender) ? sender : address(request);
    }

    /** The address the browser asked for, also when the error page of the container answers it. */
    static String address(HttpServletRequest request) {
        Object failed = request.getAttribute(WebUtils.ERROR_REQUEST_URI_ATTRIBUTE);
        String path = failed instanceof String address ? address : request.getRequestURI();
        String query = request.getQueryString();
        return query == null || query.isEmpty() ? path : path + "?" + query;
    }
}
