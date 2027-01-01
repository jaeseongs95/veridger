// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.principlefixture;

import java.net.http.HttpClient;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

/** Classes that break the rules of the three principles of Spring on purpose, one thing each; see {@link Planted}. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class PlantedSpring {

    /** A bean that others depend on. */
    @Component
    public static class SampleBean {
    }

    /** A bean that makes a bean. */
    @Component
    public static class MakesABean implements Supplier<SampleBean> {
        @Override
        public SampleBean get() {
            return new SampleBean();
        }
    }

    /** A bean with a part. */
    @Component
    public static class Whole {
        public Whole(SampleBean part) {
        }
    }

    /** A test that puts a bean together with its part by hand. */
    public static class AssemblesBeans implements Supplier<Whole> {
        @Override
        public Whole get() {
            return new Whole(new SampleBean());
        }
    }

    /** A test that fetches the part and makes the bean that takes it by hand. */
    public static class AssemblesFetchedParts {
        public Whole get(BeanFactory factory) {
            return new Whole(factory.getBean(SampleBean.class));
        }
    }

    /** A helper that hands out a part from a container. */
    public static class PartsHelper {
        public static SampleBean part(BeanFactory factory) {
            return factory.getBean(SampleBean.class);
        }
    }

    /** A test that makes the bean by hand with the part of the helper. */
    public static class AssemblesHelpedParts {
        public Whole get(BeanFactory factory) {
            return new Whole(PartsHelper.part(factory));
        }
    }

    /** A helper that answers the class asked for, from the container. */
    public static class PartsContainer {
        private final BeanFactory factory;

        public PartsContainer(BeanFactory factory) {
            this.factory = factory;
        }

        public <T> T bean(Class<T> type) {
            return factory.getBean(type);
        }
    }

    /** A helper that hands the question on to the other one. */
    public static class PartsScene {
        private final PartsContainer container;

        public PartsScene(PartsContainer container) {
            this.container = container;
        }

        public <T> T bean(Class<T> type) {
            return container.bean(type);
        }
    }

    /** A test that makes the bean by hand with a part that it asks a generic helper for. */
    public static class AssemblesAskedForParts {
        public Whole get(PartsScene scene) {
            return new Whole(scene.bean(SampleBean.class));
        }
    }

    /** A static method that puts beans together where there is no container. */
    public static class StaticAssembly {
        public static SampleBean assemble() {
            return new SampleBean();
        }
    }

    /** A collaborator that is no bean and works with one. */
    public static class Collaborator {
        public Collaborator(SampleBean bean) {
        }
    }

    /** A bean that makes its collaborator. */
    @Component
    public static class MakesACollaborator implements Supplier<Collaborator> {
        private final SampleBean bean;

        public MakesACollaborator(SampleBean bean) {
            this.bean = bean;
        }

        @Override
        public Collaborator get() {
            return new Collaborator(bean);
        }
    }

    /** A bean that fetches from the container. */
    @Component
    public static class Locator implements Supplier<SampleBean> {
        private final BeanFactory beans;

        public Locator(BeanFactory beans) {
            this.beans = beans;
        }

        @Override
        public SampleBean get() {
            return beans.getBean(SampleBean.class);
        }
    }

    /** A bean that asks to be given the container. */
    @Component
    public static class AsksForTheContainer implements ApplicationContextAware {
        @Override
        public void setApplicationContext(ApplicationContext context) {
        }
    }

    /** A method without a transaction calls a transactional one of its own class. */
    @Service
    public static class SelfCall implements Runnable, Supplier<String> {
        @Override
        public void run() {
            write();
        }

        @Override
        public String get() {
            return "x";
        }

        @Transactional
        public void write() {
        }
    }

    /** A read-only transaction calls a writing method of its own class. */
    @Service
    public static class WriteInAReading implements Runnable {
        @Override
        @Transactional(readOnly = true)
        public void run() {
            write();
        }

        @Transactional
        public void write() {
        }
    }

    /** A private method that is entered with and without a transaction calls a transactional one of its own class. */
    @Service
    public static class SelfCallThroughAHelper implements Runnable, Supplier<String> {
        @Override
        @Transactional
        public void run() {
            replace();
        }

        @Override
        public String get() {
            replace();
            return "x";
        }

        private void replace() {
            write();
        }

        @Transactional
        public void write() {
        }
    }

    /** An annotation that no proxy reaches. */
    @Service
    public static class PrivateTransaction {
        @Transactional
        private void write() {
        }
    }

    /** A commit by hand on a connection. */
    public static class CommitsAConnection {
        public void commit(Connection connection) throws SQLException {
            connection.commit();
        }
    }

    /** A transaction opened by hand on the manager. */
    public static class AsksTheManager {
        public Object open(PlatformTransactionManager manager) {
            return manager.getTransaction(null);
        }
    }

    /** A service bound to the HTTP client of the JDK. */
    public static class BoundToHttp {
        public HttpClient client() {
            return HttpClient.newHttpClient();
        }
    }

    /** A service that opens its own connection. */
    public static class BoundToJdbc {
        public Connection open(String url) throws SQLException {
            return DriverManager.getConnection(url);
        }
    }

    /** A bean with an executor of its own. */
    @Component
    public static class OwnExecutor implements Supplier<Executor> {
        @Override
        public Executor get() {
            return Executors.newSingleThreadExecutor();
        }
    }

    /** A bean with a pool of its own. */
    @Component
    public static class OwnPool implements Supplier<Executor> {
        @Override
        public Executor get() {
            return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
        }
    }

    /** A bean that starts a thread. */
    @Component
    public static class OwnThread implements Runnable {
        @Override
        public void run() {
            Thread.ofPlatform().start(() -> { });
        }
    }

    /** A bean that makes a thread. */
    @Component
    public static class NewThread implements Supplier<Thread> {
        @Override
        public Thread get() {
            return new Thread();
        }
    }
}
