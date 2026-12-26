// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.veridger.system.InstalledProduct;
import org.veridger.system.purpose.Owner.Input;

/**
 * The installation as one test class uses it, with its owner, who adds the projects and gives the sessions their grants.
 *
 * <p>A session is of a program that signs in with OAuth ({@link #session}), or of an agent on the computer of the hook
 * ({@link #hooked}). The server judges both by the same rules once it knows who calls. Each call of the second starts the hook as a
 * process, so each purpose is shown once with such sessions, and the ways around it are tried with the first.
 *
 * @param cloud the program whose sessions sign in with OAuth
 */
public record Ledger(InstalledProduct product, Owner owner, OAuthProgram cloud) implements AutoCloseable {

    /** What a session needs to work on issues, specifications, tasks and release criteria and to report the work done. */
    static final List<String> WORK = List.of("read", "issue_create", "issue_update", "spec_create", "spec_update", "task_create",
            "task_update", "deliverable_create", "deliverable_update", "verification_record", "milestone_create", "milestone_update",
            "criterion_create", "criterion_update");

    /** What a session needs to judge the work of others. */
    static final List<String> REVIEW = List.of("read", "verify");

    /** Both, for a test in which only what a session did, and not what it may do, stands in its way. */
    static final List<String> WORK_AND_REVIEW = Stream.concat(WORK.stream(), Stream.of("verify")).toList();

    /** The ledger of one test class: the owner signs in to the installation with a browser that no other class uses. */
    public static Ledger of(InstalledProduct product) {
        Owner owner = new Owner(product);
        try {
            owner.signIn(product.adminToken());
            return new Ledger(product, owner, OAuthProgram.register(product, owner));
        } catch (RuntimeException | AssertionError failure) {
            try (owner) {
                throw failure;
            }
        }
    }

    /** Adds a project with the given values of its attributes. */
    public void project(String id, Map<String, String> attributes) {
        List<Input> inputs = new ArrayList<>(List.of(new Input("id", id), new Input("code", id.toUpperCase(Locale.ROOT)),
                new Input("title", "Purpose " + id)));
        attributes.forEach((name, value) -> {
            inputs.add(new Input("attr_names", name));
            inputs.add(new Input("attr_" + name, value));
        });
        owner.send("/projects", "/projects", inputs);
    }

    /** A new session of the program that signs in with OAuth; the owner consented to the grants on the project. */
    Session session(String project, List<String> scopes) {
        return cloud.consentedTo(UUID.randomUUID().toString(), project, scopes);
    }

    /** A new session of Claude Code with the grants on the project; the installed hook signs each of its calls. */
    public Session hooked(String project, List<String> scopes) {
        return hooked("claude", UUID.randomUUID().toString(), project, scopes);
    }

    /** The session {@code id} of the program {@code vendor}, whose calls the hook signs, with the grants on the project. */
    Session hooked(String vendor, String id, String project, List<String> scopes) {
        Session session = new Session(product, vendor, id, project);
        grant(session, project, scopes);
        return session;
    }

    /** Switches off that issues and tasks of the project need a passing check before they are reported as done. */
    void withoutChecks(String project) {
        String page = owner.page("/projects");
        Matcher version = Pattern.compile("action=\"/projects/verification\"(?:(?!</form>).)*?name=\"id\" value=\"" + project
                + "\"(?:(?!</form>).)*?name=\"version\" value=\"(\\d+)\"", Pattern.DOTALL).matcher(page);
        assertThat(version.find()).as("the page has the switch of the project").isTrue();
        owner.sendFrom(page, "/projects/verification", List.of(new Input("id", project), new Input("version", version.group(1)),
                new Input("required", "false")));
    }

    /** Gives the session its first permissions on the project; the form says which name of the session its page showed. */
    void grant(Session session, String project, List<String> scopes) {
        String page = grants(session);
        Matcher listed = Pattern.compile("data-shown-alias=\"([^\"]*)\"").matcher(page);
        Matcher unlisted = Pattern.compile("name=\"shownAlias\"[^>]* data-none=\"([^\"]*)\"").matcher(page);
        assertThat(unlisted.find()).as("the page has the form that adds permissions").isTrue();
        List<Input> inputs = new ArrayList<>(List.of(new Input("author", session.author()), new Input("project", project),
                new Input("alias", session.author()), new Input("shownAlias", listed.find() ? listed.group(1) : unlisted.group(1))));
        scopes.forEach(scope -> inputs.add(new Input("scopes", scope)));
        owner.sendFrom(page, "/grants/author", inputs);
    }

    /**
     * Saves the permissions of the session on the project as the owner edits them: exactly these stay, until {@code end}; an empty
     * end is none. The form says which permissions its page showed.
     */
    void edit(Session session, String project, List<String> scopes, String end) {
        String page = grants(session);
        Matcher shown = Pattern.compile("data-project=\"" + project + "\"[^>]* data-grants=\"([^\"]*)\"").matcher(page);
        List<Input> inputs = new ArrayList<>(List.of(new Input("author", session.author()), new Input("project", project),
                new Input("expiresAt", end), new Input("shownGrants", shown.find() ? shown.group(1) : "")));
        scopes.forEach(scope -> inputs.add(new Input("scopes", scope)));
        owner.sendFrom(page, "/grants/sync", inputs);
    }

    private String grants(Session session) {
        return owner.page("/grants?q=" + session.author() + "&session=" + session.author());
    }

    /** Closes the browser of the owner; the installation goes on for the other test classes. */
    @Override
    public void close() {
        owner.close();
    }
}
