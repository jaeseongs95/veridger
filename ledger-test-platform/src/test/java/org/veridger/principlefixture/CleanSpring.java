// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.principlefixture;

import java.util.concurrent.Executor;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The clean counterparts of {@link PlantedSpring}. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CleanSpring {

    /** A bean that makes itself in a factory method. */
    @Component
    public static class SampleBean {
        public static SampleBean of() {
            return new SampleBean();
        }
    }

    /** A value of one call: its constructor takes no bean. */
    public static class Accumulator {
        public Accumulator(int size) {
        }
    }

    /** A bean that is given its parts, and makes values only. */
    @Component
    public static class Injected implements Supplier<Accumulator> {
        private final ObjectProvider<SampleBean> beans;
        private final Executor executor;

        public Injected(ObjectProvider<SampleBean> beans, Executor executor) {
            this.beans = beans;
            this.executor = executor;
        }

        @Override
        public Accumulator get() {
            executor.execute(() -> beans.getObject());
            return new Accumulator(1);
        }
    }

    /** What a bean asks for. */
    public interface Port {
    }

    /** A bean that works with a port. */
    @Component
    public static class Whole {
        public Whole(Port port) {
        }
    }

    /** A test that makes the one bean it tests and gives it a fake of its own. */
    public static class TestsOneBean implements Supplier<Whole> {
        @Override
        public Whole get() {
            return new Whole(new Fake());
        }

        private static final class Fake implements Port {
        }
    }

    /** A test that holds a client and hands it on, and calls nothing of it. */
    public static class HandsAClientOn {
        public Object hand(java.net.http.HttpClient client) {
            return client;
        }
    }

    /** A configuration builds. */
    @Configuration
    public static class Assembly {
        @Bean
        public SampleBean sampleBean() {
            return new SampleBean();
        }

        @Bean
        public Executor executor() {
            return new SimpleAsyncTaskExecutor();
        }
    }

    /** A condition runs before the container has its beans. */
    public static class Early implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return new SampleBean() != null;
        }
    }

    /** The entry point of a program runs before there is a container. */
    public static class Program {
        public static void main(String[] args) {
            new SampleBean();
        }
    }

    /** Calls within the class that keep what the called method declares. */
    @Service
    public static class Transactions implements Runnable, Supplier<String> {
        @Override
        @Transactional
        public void run() {
            get();
            write();
        }

        @Override
        @Transactional(readOnly = true)
        public String get() {
            return read();
        }

        @Transactional(readOnly = true)
        public String read() {
            return plain();
        }

        @Transactional
        public void write() {
        }

        @Transactional
        public void rewrite() {
            replace();
        }

        /** Entered from a writing transaction only, so its call of a transactional method runs in that one. */
        private void replace() {
            write();
        }

        private String plain() {
            return "x";
        }
    }
}
