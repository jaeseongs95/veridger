// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archfixture;

import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.VirtualThreadTaskExecutor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Deliberately bad code on Spring and Jackson (negative control), like {@link BadCode}: each nested class does one thing that an
 * architecture rule must refuse, and the ones whose name starts with {@code Good} are as they should be.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class BadSpringCode {

    // ---- virtual threads

    public static final class VirtualExecutor implements Supplier<AsyncTaskExecutor> {
        @Override
        public AsyncTaskExecutor get() {
            return new VirtualThreadTaskExecutor("virtual-");
        }
    }

    public static final class VirtualSwitch implements Supplier<AsyncTaskExecutor> {
        @Override
        public AsyncTaskExecutor get() {
            SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor();
            executor.setVirtualThreads(true);
            return executor;
        }
    }

    // ---- a mapper beside the one of the container

    public static final class BuiltMapper implements Supplier<JsonMapper> {
        @Override
        public JsonMapper get() {
            return JsonMapper.builder().build();
        }
    }

    public static final class SharedMapper implements Supplier<JsonMapper> {
        @Override
        public JsonMapper get() {
            return JsonMapper.shared();
        }
    }

    public static final class NewMapper implements Supplier<ObjectMapper> {
        @Override
        public ObjectMapper get() {
            return new ObjectMapper();
        }
    }

    public static final class MapperReference implements Supplier<Supplier<JsonMapper>> {
        @Override
        public Supplier<JsonMapper> get() {
            return JsonMapper::new;
        }
    }

    /** Uses the mapper that it is given. */
    public static final class GoodMapper implements Function<JsonMapper, String> {
        @Override
        public String apply(JsonMapper mapper) {
            return mapper.writeValueAsString("x");
        }
    }

    // ---- database plumbing outside a configuration

    public static final class OwnClient implements Function<DataSource, JdbcClient> {
        @Override
        public JdbcClient apply(DataSource source) {
            return JdbcClient.create(source);
        }
    }

    public static final class OwnManager implements Function<DataSource, PlatformTransactionManager> {
        @Override
        public PlatformTransactionManager apply(DataSource source) {
            return new DataSourceTransactionManager(source);
        }
    }

    public static final class OwnTemplate implements Function<PlatformTransactionManager, TransactionTemplate> {
        @Override
        public TransactionTemplate apply(PlatformTransactionManager manager) {
            return new TransactionTemplate(manager);
        }
    }

    /** The plumbing of a second data source, in a configuration. */
    @Configuration
    public static class GoodPlumbing {
        @Bean
        JdbcClient secondClient(DataSource source) {
            return JdbcClient.create(source);
        }
    }

    // ---- transactions outside a service

    @Transactional
    public static class TransactionalClass implements Supplier<String> {
        @Override
        public String get() {
            return "x";
        }
    }

    public static class TransactionalMethod implements Supplier<String> {
        @Override
        @Transactional
        public String get() {
            return "x";
        }
    }

    @Service
    @Transactional
    public static class GoodService implements Supplier<String> {
        @Override
        @Transactional(readOnly = true)
        public String get() {
            return "x";
        }
    }

    // ---- beans with more than one constructor

    @Component
    public static class TwoWays implements Supplier<String> {

        private final String text;

        public TwoWays(String text) {
            this.text = text;
        }

        public TwoWays() {
            this("x");
        }

        @Override
        public String get() {
            return text;
        }
    }

    /** What the bean methods below answer: an interface says nothing about the constructors. */
    public interface Port extends IntFunction<String> {
    }

    public static class MadeInTheMethod implements Port {

        private final String text;

        public MadeInTheMethod(String text) {
            this.text = text;
        }

        public MadeInTheMethod() {
            this("x");
        }

        @Override
        public String apply(int times) {
            return text.repeat(times);
        }
    }

    public static class MadeByAFactory extends MadeInTheMethod {

        public MadeByAFactory(String text) {
            super(text);
        }

        public MadeByAFactory() {
            this("y");
        }

        static Port made() {
            return new MadeByAFactory();
        }
    }

    public static class MadeAsAnObject extends MadeInTheMethod {

        public MadeAsAnObject(String text) {
            super(text);
        }

        public MadeAsAnObject() {
            this("o");
        }

        static Object made() {
            return new MadeAsAnObject();
        }
    }

    public static class MadeForAField extends MadeInTheMethod {

        static final Object MADE = new MadeForAField();

        public MadeForAField(String text) {
            super(text);
        }

        public MadeForAField() {
            this("f");
        }
    }

    public static class MadeByAnObject extends MadeInTheMethod {

        public MadeByAnObject(String text) {
            super(text);
        }

        public MadeByAnObject() {
            this("i");
        }
    }

    /** The bean method knows only the interface of what makes its bean. */
    public static class PortFactory implements Supplier<Object> {
        @Override
        public Object get() {
            return new MadeByAnObject();
        }
    }

    public static class GoodPort implements Port {
        @Override
        public String apply(int times) {
            return "z".repeat(times);
        }
    }

    /** The class with two constructors that no bean method makes. */
    public static class NoBean extends MadeInTheMethod {

        public NoBean(String text) {
            super(text);
        }

        public NoBean() {
            this("n");
        }
    }

    @Configuration
    public static class Ports {
        @Bean
        Port madeHere() {
            return new MadeInTheMethod();
        }

        @Bean
        Port madeElsewhere() {
            return MadeByAFactory.made();
        }

        @Bean
        Port madeAsAnObject() {
            return (Port) MadeAsAnObject.made();
        }

        @Bean
        Port madeForAField() {
            return (Port) MadeForAField.MADE;
        }

        @Bean
        Port madeByAnObject() {
            Supplier<Object> factory = new PortFactory();
            return (Port) factory.get();
        }

        @Bean
        Port good() {
            return new GoodPort();
        }
    }
}
