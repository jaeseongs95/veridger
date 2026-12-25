// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.validation;

import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import java.io.Serial;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.aopalliance.aop.Advice;
import org.aopalliance.intercept.MethodInterceptor;
import org.jspecify.annotations.NullMarked;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.boot.validation.beanvalidation.MethodValidationExcludeFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.validation.beanvalidation.MethodValidationInterceptor;
import org.springframework.validation.beanvalidation.MethodValidationPostProcessor;

/**
 * Method validation of the repositories and the services: the class is {@code @Validated}, the records carry Jakarta Validation
 * constraints and the parameters are {@code @Valid} or carry a constraint themselves. The schema has no CHECK, so the constraints
 * of what a repository writes are what keeps a wrong value out of the database; the aggregates that Spring Data writes are
 * validated by {@link AggregateValidation}. It is part of the JDBC configuration, so there is no context with the repositories and
 * without it. A violation is raised as the domain's
 * {@link org.veridger.domain.error.ValidationException}; the translation is the {@link ViolationTranslator}. The
 * advice runs before the transaction of the service is opened, so an invalid request touches no connection. Spring
 * Boot's own post processor backs off because this one is a bean of the same type; the {@link Validator} still comes
 * from Boot's validation auto-configuration, which is imported here for a context that does not auto-configure everything.
 */
@Configuration(proxyBeanMethods = false)
@Import(AggregateValidation.class)
@ImportAutoConfiguration(ValidationAutoConfiguration.class)
public class LedgerValidationConfiguration {

    /** The one translator of the violations; the prefix of an element of a request is the business of the code that has the element. */
    @Bean
    static ViolationTranslator violationTranslator() {
        return new ViolationTranslator("");
    }

    /**
     * A bean method and not a component: Boot's own post processor makes the advice that raises Spring's
     * {@code ConstraintViolationException}, and the only way to raise the domain's failure instead is to replace that
     * advice, which is done by subclassing the processor. The method is static so that the processor exists before the
     * configuration class does (a {@code BeanPostProcessor} bean method).
     */
    @Bean
    static MethodValidationPostProcessor methodValidationPostProcessor(ObjectProvider<Validator> validator,
            ObjectProvider<MethodValidationExcludeFilter> excludeFilters, ObjectProvider<ViolationTranslator> translator) {
        List<MethodValidationExcludeFilter> filters = new ArrayList<>(excludeFilters.orderedStream().toList());
        // a @Validated settings record is validated when Boot binds it; it must not become a method-validation proxy
        filters.add(MethodValidationExcludeFilter.byAnnotation(ConfigurationProperties.class));
        MethodValidationPostProcessor processor = new TranslatingPostProcessor(filters, translator);
        processor.setValidatorProvider(validator);
        processor.setProxyTargetClass(true);
        processor.setBeforeExistingAdvisors(true);
        return processor;
    }

    /** The post processor of Spring's method validation whose advice raises the domain's failure. */
    @NullMarked
    static final class TranslatingPostProcessor extends MethodValidationPostProcessor {

        @Serial
        private static final long serialVersionUID = 1L;

        private final transient List<MethodValidationExcludeFilter> excludeFilters;

        /** Asked for at the first violation: the processor is made before the ordinary beans are. */
        private final transient ObjectProvider<ViolationTranslator> translator;

        TranslatingPostProcessor(List<MethodValidationExcludeFilter> excludeFilters, ObjectProvider<ViolationTranslator> translator) {
            this.excludeFilters = List.copyOf(excludeFilters);
            this.translator = translator;
        }

        @Override
        protected boolean isEligible(Object bean, String beanName) {
            Class<?> target = AopUtils.getTargetClass(bean);
            return excludeFilters.stream().noneMatch(filter -> filter.isExcluded(target))
                    && super.isEligible(bean, beanName);
        }

        @Override
        protected Advice createMethodValidationAdvice(Supplier<Validator> validator) {
            MethodValidationInterceptor validation = new MethodValidationInterceptor(validator);
            return (MethodInterceptor) invocation -> {
                try {
                    return validation.invoke(invocation);
                } catch (ConstraintViolationException violations) {
                    throw translator.getObject().translate(violations.getConstraintViolations(), violations);
                }
            };
        }
    }
}
