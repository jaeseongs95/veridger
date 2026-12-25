// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.veridger.admin.LedgerAdminApplication;
import org.veridger.admin.api.CodesApiController;

/**
 * The routes of the application, from the mapping that Spring MVC serves from: a route that is added is in the list by itself.
 * A list that lost its routes fails here, so a test that asks every route never passes by asking none.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AdminRoutes {

    private static final Pattern VARIABLE = Pattern.compile("\\{[^/]*}");

    /** One route: how it is asked, the pattern of its address and whether it reads fields from a body. */
    public record Route(HttpMethod method, String pattern, boolean readsFields) {

        public boolean writes() {
            return method != HttpMethod.GET;
        }

        public boolean ofTheApi() {
            return pattern.startsWith("/api/");
        }

        /** An address of the route: every variable is {@code value}. */
        public String address(String value) {
            return VARIABLE.matcher(pattern).replaceAll(value);
        }

        @Override
        public String toString() {
            return method + " " + pattern;
        }
    }

    /** Every route of the application, without the ones that a library or a test adds. */
    public static List<Route> all(RequestMappingHandlerMapping mapping) {
        List<Route> routes = new ArrayList<>();
        mapping.getHandlerMethods().forEach((info, handler) -> {
            if (handler.getBeanType().getProtectionDomain().equals(LedgerAdminApplication.class.getProtectionDomain())) {
                for (String pattern : info.getPatternValues()) {
                    for (RequestMethod method : info.getMethodsCondition().getMethods()) {
                        routes.add(new Route(method.asHttpMethod(), pattern, readsFields(handler)));
                    }
                }
            }
        });
        List<Route> all = routes.stream().distinct().sorted(Comparator.comparing(Route::toString)).toList();
        assertThat(all).as("the routes of the application").hasSizeGreaterThan(100);
        assertThat(mapping.getHandlerMethods().values()).as("the controllers of the management API are part of the application")
                .anyMatch(handler -> Objects.equals(handler.getBeanType().getPackageName(),
                        CodesApiController.class.getPackageName()));
        assertThat(all).as("the routes below /api").anyMatch(route -> route.ofTheApi() && !route.writes())
                .anyMatch(route -> route.ofTheApi() && route.writes() && route.readsFields());
        return all;
    }

    /** A body that is taken as a text or as bytes has no fields. */
    private static boolean readsFields(HandlerMethod handler) {
        return Arrays.stream(handler.getMethodParameters())
                .anyMatch(parameter -> parameter.hasParameterAnnotation(RequestBody.class)
                        && parameter.getParameterType() != String.class && parameter.getParameterType() != byte[].class);
    }
}
