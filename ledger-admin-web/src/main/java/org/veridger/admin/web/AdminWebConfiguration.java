// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import java.util.List;
import org.veridger.admin.reauth.StepUpReauthResolver;
import org.veridger.admin.security.OwnerActorResolver;
import org.veridger.admin.session.AdminSessionFilter;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * What the web layer of the admin adds to Spring MVC: the resolver of the owner identity that the controllers take as an
 * argument, the error page of a navigation that meets a standard exception, the answer to the icon address a browser asks
 * for by itself, and the place of the size check in the filter chain.
 */
@Configuration(proxyBeanMethods = false)
public class AdminWebConfiguration implements WebMvcConfigurer {

    private final OwnerActorResolver owners;
    private final StepUpReauthResolver stepUp;
    private final NavigationErrorPages errorPages;
    private final ViewModeInterceptor viewModeInterceptor;

    public AdminWebConfiguration(OwnerActorResolver owners, StepUpReauthResolver stepUp,
            NavigationErrorPages errorPages, ViewModeInterceptor viewModeInterceptor) {
        this.owners = owners;
        this.stepUp = stepUp;
        this.errorPages = errorPages;
        this.viewModeInterceptor = viewModeInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(viewModeInterceptor)
                .excludePathPatterns("/css/**", "/js/**", "/favicon.*", "/actuator/**");
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(owners);
        resolvers.add(stepUp);
    }

    /** The error page of a navigation comes before the handler of the problem details ({@link NavigationErrorPages}). */
    @Override
    public void extendHandlerExceptionResolvers(List<HandlerExceptionResolver> resolvers) {
        resolvers.addFirst(errorPages);
    }

    /**
     * Every page declares its icon ({@code /favicon.svg}); a browser that shows something without a declared icon (a file it
     * opens, a response that is not a page) still asks for {@code /favicon.ico}. That address has no icon and answers that
     * there is nothing to show (204), not a failure, so no failed request is left in the console of the browser.
     */
    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addStatusController("/favicon.ico", HttpStatus.NO_CONTENT);
    }

    /**
     * A {@code @Bean} method because a registration bean is the Spring Boot type that puts a filter into the servlet
     * container at a URL pattern and an order, and it is built from values (the pattern and the order), not injected: the
     * filter itself is the component {@link RequestSizeFilter}. It runs before the security chain: the chain answers some
     * paths itself (the passkey sign-in, the registration, the sign-in forms) and reads the body of a request that is not
     * signed in, so the limit has to stand in front of it.
     */
    @Bean
    static FilterRegistrationBean<RequestSizeFilter> requestSizeFilterRegistration(RequestSizeFilter filter) {
        FilterRegistrationBean<RequestSizeFilter> registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns("/*");
        registration.setOrder(SecurityFilterProperties.DEFAULT_FILTER_ORDER - 1);
        return registration;
    }

    /** Runs {@link AdminSessionFilter} inside the Spring Security filter chain only, never twice in the servlet container. */
    @Bean
    static FilterRegistrationBean<AdminSessionFilter> adminSessionFilterRegistration(AdminSessionFilter filter) {
        FilterRegistrationBean<AdminSessionFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}
