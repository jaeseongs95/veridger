// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.io.UnsupportedEncodingException;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the server gives a page of the console: the React component that draws it and its properties. How the page looks and
 * reads is tested with the components (frontend/test); the tests here ask what the server tells the page.
 *
 * @param component the name of the component
 * @param url       the address that the browser shows
 * @param props     the properties of the page; {@code app} is what every page is told
 */
public record Page(String component, String url, JsonNode props) {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern DATA =
            Pattern.compile("<script data-page=\"app\" type=\"application/json\">(.*?)</script>", Pattern.DOTALL);

    /** The page of an answer, which is the document of a first visit or the JSON that a page asked for itself. */
    public static Page of(ResultActions answer) throws UnsupportedEncodingException {
        MockHttpServletResponse response = answer.andReturn().getResponse();
        String body = response.getContentAsString();
        String type = response.getContentType();
        return type != null && type.startsWith("application/json") ? read(body) : ofDocument(body);
    }

    /** The page that an HTML document of the console starts. */
    public static Page ofDocument(String html) {
        Matcher data = DATA.matcher(html);
        if (!data.find()) {
            throw new AssertionError("the answer holds no page: " + html.substring(0, Math.min(html.length(), 300)));
        }
        return read(data.group(1));
    }

    private static Page read(String json) {
        JsonNode page = JSON.readTree(json);
        return new Page(page.path("component").asString(), page.path("url").asString(), page.path("props"));
    }

    /** The property at a JSON pointer, such as {@code /page/items/0/id}; it is missing where the page has none. */
    public JsonNode at(String pointer) {
        return props.at(pointer);
    }

    /** The text of the property at the pointer; null where the page has none or says null. */
    public @Nullable String text(String pointer) {
        JsonNode value = at(pointer);
        return value.isMissingNode() || value.isNull() ? null : value.asString();
    }

    /** True when the property at the pointer is true. */
    public boolean flag(String pointer) {
        return at(pointer).booleanValue(false);
    }

    /** The texts at {@code field} of every entry of the list at {@code list}; the entries themselves for an empty field. */
    public List<String> texts(String list, String field) {
        return at(list).valueStream().map(entry -> field.isEmpty() ? entry : entry.at(field)).map(JsonNode::asString).toList();
    }

    /** The entry of the list at {@code list} whose {@code field} (a pointer) has the text {@code value}. */
    public JsonNode entry(String list, String field, String value) {
        return at(list).valueStream().filter(one -> value.equals(one.at(field).asString(""))).findFirst()
                .orElseThrow(() -> new AssertionError("no entry with " + field + " = " + value + " in " + at(list)));
    }

    /** What is wrong with the fields of a refused form, by the name of the field. */
    public Map<String, String> fieldErrors() {
        return at("/fieldErrors").propertyStream().collect(Collectors.toMap(Map.Entry::getKey, error -> error.getValue().asString()));
    }

    /** The sentence that tells why a form was refused; null when none was. */
    public @Nullable String refusal() {
        return text("/formErrorDetail");
    }

    /** The key of the message of the write that led to this page; null when there was none. */
    public @Nullable String flash() {
        return text("/flashKey");
    }

    /** The CSRF token that the forms of the page send. */
    public String csrf() {
        String token = text("/app/csrf");
        if (token == null) {
            throw new AssertionError("the page " + component + " has no CSRF token");
        }
        return token;
    }

    /** All that the page holds as one text, to show that something is, or is not, told to the browser. */
    public String everything() {
        return props.toString();
    }
}
