// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.ResolvableType;
import org.springframework.format.support.DefaultFormattingConversionService;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.ServletRequestDataBinder;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.setup.DriverController.DriverForm;

/**
 * The names of the request parameters that the forms and the lists of the console send, against the records they are bound to.
 * A record is built by the names of its components alone, and a parameter without a component is dropped without a word: a
 * renamed component would lose what the owner typed.
 */
@VeridgerKind("UNIT")
class FormBindingTest {

    /** The parameters of one request, as a query, and the record they give. */
    private record Sent(String query, Record bound) {

        @Override
        public String toString() {
            return bound.getClass().getSimpleName();
        }
    }

    static Stream<Sent> lists() {
        return Stream.of(
                new Sent("project=p&status=s&q=text&limit=25&cursor=c&back=b",
                        new AdrsController.AdrFilter("p", List.of("s"), "text", 25, "c", "b")),
                new Sent("project=p&milestone=m&target=t&kind=k&check=ch&attachment=a&targetId=ti&limit=25&cursor=c&back=b",
                        new DeliverablesController.DeliverableFilter("p", "m", List.of("t"), List.of("k"), List.of("ch"), "a", "ti", 25, "c", "b")),
                new Sent("project=p&entity=e&entityId=ei&op=o&authorId=a&milestone=m&limit=25&cursor=c&back=b",
                        new HistoryController.HistoryFilter("p", List.of("e"), "ei", List.of("o"), List.of("a"), "m", 25, "c", "b")),
                new Sent("project=p&status=s&severity=sv&category=ct&attention=at&owner=o&taskId=t&milestone=m&limit=25"
                        + "&cursor=c&back=b&q=text",
                        new IssuesController.IssueFilter("p", List.of("s"), List.of("sv"), List.of("ct"), List.of("at"), List.of("o"), "t", "m", 25, "c", "b", "text")),
                new Sent("project=p&status=s&priority=pr&owner=o&attention=at&milestone=m&limit=25&cursor=c&back=b&q=text",
                        new SpecsController.SpecFilter("p", List.of("s"), List.of("pr"), List.of("o"), List.of("at"), "m", 25, "c", "b", "text")),
                new Sent("project=p&state=s&owner=o&attention=at&milestone=m&limit=25&cursor=c&back=b&q=text",
                        new TasksController.TaskFilter("p", List.of("s"), List.of("o"), List.of("at"), "m", 25, "c", "b", "text")),
                new Sent("project=p&milestoneId=m&kind=k&state=s&priority=pr&tag=t&withoutTest=true&q=text&limit=25&cursor=c&back=b&manageTags=true&unlinked=true",
                        new TestsController.CasesFilter("p", "m", List.of("k"), List.of("s"), List.of("pr"), List.of("t"), true, "text", 25, "c", "b", true, true)),
                new Sent("project=p&milestoneId=m&kind=k&view=v&q=text&runState=s&runSource=so&cursor=c&back=b&limit=25",
                        new MilestoneWorkspaceController.Shown("p", "m", "k", "v", "text", List.of("s"), List.of("so"), "c", "b", 25)),
                new Sent("project=p&show=sh&targetKind=tk&target=t&actor=a&period=pe&since=si&latest=true&limit=25"
                        + "&cursor=c&back=b",
                        new VerificationsController.VerificationFilter("p", "sh", List.of("tk"), "t", List.of("a"), "pe", "si", true, 25,
                                "c", "b")));
    }

    static Stream<Sent> grantForms() {
        return Stream.of(
                new Sent("author=a&project=p&scope=s&returnTo=r", new GrantsController.RevokeForm("a", "p", "s", "r")),
                new Sent("author=a&project=p&scopes=read&scopes=issue&expiresAt=e&note=n&shownGrants=1,2&returnTo=r",
                        new GrantsController.SyncForm("a", "p", List.of("read", "issue"), "e", "n", "1,2", "r")),
                new Sent("author=a&alias=al&shownAlias=sa&returnTo=r",
                        new GrantsController.AliasForm("a", "al", "sa", "r")),
                new Sent("author=a&sessionNo=3&confirmName=cn&returnTo=r",
                        new GrantsController.DeleteSessionForm("a", 3L, "cn", "r")),
                new Sent("presetId=pi&version=2&name=n&description=d&scopes=read&scopes=issue&defaultExpiryDays=30&returnTo=r",
                        new GrantsController.PresetForm("pi", 2L, "n", "d", List.of("read", "issue"), 30, "r")),
                new Sent("presetId=pi&version=2&name=n&returnTo=r",
                        new GrantsController.DeletePresetForm("pi", 2L, "n", "r")));
    }

    static Stream<Sent> oauthForms() {
        return Stream.of(
                new Sent("clientName=cn&redirectUrisText=ru&authMethod=am&returnTo=r",
                        new OAuthClientsController.ClientForm("cn", "ru", "am", "r")),
                new Sent("clientId=ci&clientName=cn&redirectUrisText=ru&shown=sh&returnTo=r",
                        new OAuthClientsController.EditClientForm("ci", "cn", "ru", "sh", "r")),
                new Sent("clientId=ci&confirmName=cn&returnTo=r",
                        new OAuthClientsController.RevokeClientForm("ci", "cn", "r")),
                new Sent("familyId=f&returnTo=r", new OAuthClientsController.RevokeFamilyForm("f", "r")),
                new Sent("accessTokenTtl=at&refreshTokenTtl=rt&shown=sh&returnTo=r",
                        new OAuthClientsController.TokenPolicyForm("at", "rt", "sh", "r")),
                new Sent("shown=sh&returnTo=r", new OAuthClientsController.ResetTokenPolicyForm("sh", "r")),
                new Sent("returnTo=r", new OAuthClientsController.ReturnForm("r")),
                new Sent("familyIds=f1&familyIds=f2&returnTo=r",
                        new OAuthClientsController.RevokeSelectedForm(List.of("f1", "f2"), "r")),
                new Sent("reason=re&returnTo=r", new OAuthClientsController.RevokeAllForm("re", "r")),
                new Sent("keyId=k&confirmKeyId=ck&returnTo=r", new OAuthClientsController.RetireKeyForm("k", "ck", "r")),
                new Sent("note=n&returnTo=r", new OAuthClientsController.RotateKeyForm("n", "r")),
                new Sent("tokenId=t&returnTo=r", new OAuthClientsController.CiTokenRevokeForm("t", "r")),
                new Sent("policyId=pi&state=s&version=v&returnTo=r",
                        new OAuthClientsController.CiTrustStateForm("pi", "s", "v", "r")),
                new Sent("clientId=ci&redirectUri=ru&responseType=rt&state=s&codeChallenge=cc&codeChallengeMethod=cm"
                        + "&resource=re&scope=sc&author=a&projectScopes=p:read&projectScopes=p:issue&note=n&decision=d"
                        + "&handoffMode=h&consentId=co",
                        new OAuthAuthorizeController.ConsentForm("ci", "ru", "rt", "s", "cc", "cm", "re", "sc", "a",
                                List.of("p:read", "p:issue"), "n", "d", "h", "co")));
    }

    static Stream<Sent> itemForms() {
        return Stream.of(
                new Sent("project=p&milestoneId=m&version=2&name=n&description=d&tab=t",
                        new MilestonesController.MilestoneForm("p", "m", 2L, "n", "d", "t")),
                new Sent("name=n&nameKo=nk&nameEn=ne&type=t&codeGroup=cg&multi=true&main=false&required=true&maxCount=4"
                        + "&defaultValue=dv&showWhen=sw&sortOrder=7&state=s&version=2",
                        new ProjectAttributesController.DefinitionForm("n", "nk", "ne", "t", "cg", true, false, true, 4,
                                "dv", "sw", 7, "s", 2L)),
                new Sent("project=p&kind=k&title=t&purpose=pu&preconditions=pc&inputs=in&steps=st&expectedResult=er"
                        + "&postconditions=po&environment=en&priority=pr&tags=T1&tags=T2&milestoneIds=m1&milestoneIds=m2&operationKey=ok",
                        new TestsController.NewCaseInput("p", "k", "t", null, "pu", "pc", "in", "st", "er", "po", "en", "pr",
                                List.of("T1", "T2"), List.of("m1", "m2"), "ok")),
                new Sent("projectId=p&expectedVersion=2&title=t&purpose=pu&preconditions=pc&inputs=in&steps=st&expectedResult=er"
                        + "&postconditions=po&environment=en&priority=pr&tags=T1&tags=T2&state=s&reason=re&operationKey=ok",
                        new TestsController.EditCaseInput("p", 2L, "t", null, "pu", "pc", "in", "st", "er", "po", "en", "pr",
                                List.of("T1", "T2"), "s", "re", "ok")),
                new Sent("project=p&code=c&name=n&state=s&expectedVersion=2&operationKey=ok&returnTo=r",
                        new TestsController.TagInput("p", "c", "n", "s", 2L, "ok", "r")),
                new Sent("jar=j&className=cn", new DriverForm("j", "cn")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7304")
    @ParameterizedTest
    @MethodSource({"lists", "grantForms", "oauthForms", "itemForms"})
    @DisplayName("every parameter of a list or of a form of the console reaches the component of its record")
    void everyParameterReachesItsComponent(Sent sent) {
        assertThat(bind(sent.query(), sent.bound().getClass())).isEqualTo(sent.bound());
    }

    /** Binds a request the way Spring MVC builds the argument of a handler from its parameters. */
    private static @Nullable Object bind(String query, Class<? extends Record> type) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        UriComponentsBuilder.newInstance().query(query).build().getQueryParams()
                .forEach((name, values) -> request.setParameter(name, values.toArray(String[]::new)));
        ServletRequestDataBinder binder = new ServletRequestDataBinder(null);
        binder.setTargetType(ResolvableType.forClass(type));
        binder.setConversionService(new DefaultFormattingConversionService());
        binder.construct(request);
        assertThat(binder.getBindingResult().getAllErrors()).isEmpty();
        return binder.getTarget();
    }
}
