// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.security.web.DefaultRedirectStrategy;
import org.veridger.admin.console.OAuthCeiling;
import org.veridger.admin.console.OAuthClientsController;
import org.veridger.admin.console.OAuthPages;
import org.veridger.admin.console.ProjectCiController;
import org.veridger.admin.console.ProjectCiPages;
import org.veridger.admin.console.WorkRuleConsoleService;
import org.veridger.admin.page.PageAssets;
import org.veridger.admin.page.PageRenderer;
import org.veridger.admin.page.PageShell;
import org.veridger.admin.reauth.ReauthController;
import org.veridger.admin.reauth.ReauthService;
import org.veridger.admin.reauth.StepUpReauthResolver;
import org.veridger.admin.security.AdminTokenProvider;
import org.veridger.admin.security.LoginAttempts;
import org.veridger.admin.security.OwnerActorResolver;
import org.veridger.admin.session.AdminSessionContextRepository;
import org.veridger.admin.session.AdminSessionCookies;
import org.veridger.admin.session.AdminSessionFilter;
import org.veridger.admin.session.AdminSessionLogoutHandler;
import org.veridger.admin.session.SessionSignIn;
import org.veridger.admin.web.AdminHttpExceptionAdvice;
import org.veridger.admin.web.AdminProblems;
import org.veridger.admin.web.FormErrors;
import org.veridger.admin.web.SecurityErrorPages;
import org.veridger.admin.web.ViewModeService;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.application.ServiceAccountProperties;
import org.veridger.application.attachment.AttachmentConfiguration;
import org.veridger.application.attachment.AttachmentKeys;
import org.veridger.application.attachment.PrivateFiles;
import org.veridger.application.attachment.SegmentCipher;
import org.veridger.database.validation.LedgerValidationConfiguration;
import org.veridger.files.WindowsServiceAccount;

/**
 * The containers of the small tests. A test gives its doubles and values; Spring makes the parts and connects them. Each
 * test has its own instance (a field with {@code @AutoClose}), so what a part counts or keeps stays in that test.
 */
public final class AdminTestBeans implements AutoCloseable {

    /** The check of the admin token and the step-up re-authentication that a proof of it gives. */
    @Import({LoginAttempts.class, AdminTokenProvider.class, ReauthService.class})
    public static class Reauth {
    }

    /** The pages of the step-up re-authentication. */
    @Import({Reauth.class, ReauthController.class})
    public static class ReauthPages {
    }

    /** The console of the work rules, whose sensitive actions ask for a re-authentication. */
    @Import({Reauth.class, StepUpReauthResolver.class, WorkRuleConsoleService.class})
    public static class RuleConsole {
    }

    /** The answer of the console to a failed request. */
    @Import({AdminHttpExceptionAdvice.class, AdminProblems.class, SecurityErrorPages.class})
    public static class ErrorAnswers {
    }

    /** The failures of the forms, with the validation of the ledger. */
    @Import({FormErrors.class, LedgerValidationConfiguration.class})
    public static class Forms {
    }

    /** The controllers of the CI and OAuth pages with their page models. */
    @Import({ProjectCiController.class, ProjectCiPages.class, OAuthClientsController.class, OAuthCeiling.class,
            OAuthPages.class})
    public static class CiAndOAuthPages {
    }

    /** The shell that the pages of the console are told. */
    @Import({PageShell.class, ViewModeService.class})
    public static class Shell {
    }

    /** The rendering of a page with its shell, with the JSON mapper of Boot. */
    @Import({Shell.class, PageAssets.class, PageRenderer.class})
    @ImportAutoConfiguration(JacksonAutoConfiguration.class)
    public static class Rendering {
    }

    /** The files of the attachments: the keys, the cipher and the store of the installation directory. */
    @Import({AttachmentConfiguration.class, PrivateFiles.class, AttachmentKeys.class, SegmentCipher.class,
            LedgerIdConfiguration.class})
    public static class Attachments {
    }

    /** The settings of attachments in the folders of a test, with the double of the places that uploads are written to. */
    public static Consumer<GenericApplicationContext> attachmentsIn(Path directory, Path keyDirectory,
            String activeKeyId) {
        return givens -> {
            givens.getEnvironment().getPropertySources().addFirst(new MapPropertySource("attachments of the test",
                    Map.of("ledger.attachments.directory", directory.toString(), "ledger.attachments.key-directory",
                            keyDirectory.toString(), "ledger.attachments.active-key-id", activeKeyId)));
            givens.registerBean(ServiceAccountProperties.class,
                    () -> new ServiceAccountProperties(WindowsServiceAccount.LOCAL_SERVICE, ""));
            givens.registerBean(AttachmentKeys.UploadPlaces.class, () -> List::of);
        };
    }

    /** The session of the console: its cookie, its sign-in binding and what restores and ends it. */
    @Import({AdminSessionCookies.class, OwnerActorResolver.class, SessionSignIn.class,
            AdminSessionContextRepository.class, AdminSessionLogoutHandler.class, AdminSessionFilter.class,
            DefaultRedirectStrategy.class})
    public static class Sessions {
    }

    private final List<AnnotationConfigApplicationContext> opened = new ArrayList<>();

    /** A container with the doubles of {@code givens} and the parts of {@code parts}, closed with this object. */
    public BeanFactory open(Consumer<GenericApplicationContext> givens, Class<?>... parts) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        opened.add(context);
        givens.accept(context);
        context.register(parts);
        context.refresh();
        return context.getBeanFactory();
    }

    @Override
    public void close() {
        opened.forEach(AnnotationConfigApplicationContext::close);
        opened.clear();
    }
}
