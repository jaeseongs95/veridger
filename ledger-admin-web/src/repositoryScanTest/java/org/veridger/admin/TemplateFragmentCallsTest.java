// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The reader of fragment calls on small templates written here, so each rule of the contract is seen to fail and to pass. */
@VeridgerKind("UNIT")
class TemplateFragmentCallsTest {

    private static final String FRAGMENTS = """
            <html xmlns:th="http://www.thymeleaf.org"><body>
            <nav th:fragment="pager" class="pager" th:attr="aria-label=${a > b}">
              <!--/*@thymesVar id="pages" type="org.example.Paging"*/--> <!--/* read out */--><!-- short -->
              <!--/*@thymesVar id="label" type="java.lang.String"*/-->
              <p th:text="${pages.number()}">1</p>
              <!--/*@thymesVar id="inner" type="java.lang.String"*/-->
            </nav>
            <span th:fragment="badge(value)" th:text="${value}">OPEN</span>
            <div th:fragment="footer">footer</div>
            </body></html>
            """;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7048")
    @Test
    @DisplayName("a call that passes every declared name, and only those, as named arguments is accepted")
    void correctCallPasses() {
        TemplateFragmentCalls.Result result = check("<nav th:replace=\"~{fragments :: pager(pages=${paging}, label=#{paging.label})}\"></nav>");

        assertThat(result.checkedCalls()).isEqualTo(1);
        assertThat(result.violations()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7049")
    @Test
    @DisplayName("a call that leaves a declared name out is named with its template, its line and the missing name")
    void missingNameFails() {
        TemplateFragmentCalls.Result result = check("<p>x</p>\n<nav th:replace=\"~{fragments :: pager(pages=${paging})}\"></nav>");

        assertThat(result.violations()).containsExactly("page.html:2 fragments :: pager - missing [label]");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7050")
    @Test
    @DisplayName("a call that passes a name the fragment does not declare fails")
    void undeclaredNameFails() {
        TemplateFragmentCalls.Result result = check(
                "<nav th:replace=\"~{fragments :: pager(pages=${paging}, label='x', limit=50)}\"></nav>");

        assertThat(result.violations()).containsExactly("page.html:1 fragments :: pager - not declared by the fragment [limit]");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7051")
    @Test
    @DisplayName("a positional argument to a fragment without a parameter list fails, and a comparison is not read as a name")
    void positionalArgumentFails() {
        TemplateFragmentCalls.Result result = check(
                "<nav th:replace=\"~{fragments :: pager(${paging}, label=${a} == 1)}\"></nav>"
                        + "<nav th:insert=\"~{fragments :: pager(pages == null, label='x')}\"></nav>");

        assertThat(result.violations()).containsExactly(
                "page.html:1 fragments :: pager - positional arguments [${paging}]; missing [pages]",
                "page.html:1 fragments :: pager - positional arguments [pages == null]; missing [pages]");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7052")
    @Test
    @DisplayName("commas, parentheses and quotes inside an argument value do not split it")
    void nestedValuesStayWhole() {
        TemplateFragmentCalls.Result result = check("<nav th:replace=\"~{fragments :: pager("
                + "pages=@{/p/{id}/r(id=${p.id()},tab='a, b')}, label=${x != null ? f(x, ')') : 'y, (z)'})}\"></nav>");

        assertThat(result.violations()).isEmpty();
        assertThat(TemplateFragmentCalls.splitArguments("a=@{/x(id=${p.id()},t='1,2')}, b='c, (d)', ${e[1, 2]}"))
                .containsExactly("a=@{/x(id=${p.id()},t='1,2')}", "b='c, (d)'", "${e[1, 2]}");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7053")
    @Test
    @DisplayName("the short form without ~{...}, data-th attributes and a call inside a conditional are read as calls too")
    void otherSyntaxesAreRead() {
        TemplateFragmentCalls.Result result = check(
                "<nav th:replace=\"fragments :: pager(pages=${paging})\"></nav>\n"
                        + "<nav data-th-insert=\"${show} ? ~{fragments :: pager(label='x')} : ~{}\"></nav>");

        assertThat(result.violations()).containsExactly(
                "page.html:1 fragments :: pager - missing [label]",
                "page.html:2 fragments :: pager - missing [pages]");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7054")
    @Test
    @DisplayName("only the hints that open the fragment are its contract, also when an ordinary comment stands between them; a fragment with no hints takes no arguments")
    void contractIsTheOpeningHints() {
        assertThat(TemplateFragmentCalls.fragments("fragments", FRAGMENTS))
                .containsExactly(new TemplateFragmentCalls.Fragment("fragments", "pager", List.of("pages", "label")),
                        new TemplateFragmentCalls.Fragment("fragments", "footer", List.of()));

        TemplateFragmentCalls.Result result = check("<div th:replace=\"~{fragments :: footer}\"></div>"
                + "<div th:replace=\"~{fragments :: footer(x=1)}\"></div>"
                + "<nav th:replace=\"~{fragments :: pager}\"></nav>");

        assertThat(result.violations()).containsExactly(
                "page.html:1 fragments :: footer - not declared by the fragment [x]",
                "page.html:1 fragments :: pager - missing [pages, label]");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7055")
    @Test
    @DisplayName("a fragment with a parameter list is left to Thymeleaf, which checks its calls itself")
    void parameterListFragmentsAreNotChecked() {
        TemplateFragmentCalls.Result result = check("<span th:replace=\"~{fragments :: badge(${status})}\"></span>");

        assertThat(result.checkedCalls()).isZero();
        assertThat(result.violations()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7056")
    @Test
    @DisplayName("a call of a fragment of the same template (~{::name} or this :: name) is checked against that template")
    void sameTemplateCalls() {
        Map<String, String> templates = Map.of("page", FRAGMENTS + "<nav th:replace=\"~{::pager(pages=${p})}\"></nav>"
                + "<nav th:replace=\"~{this :: pager(pages=${p}, label='x')}\"></nav>");

        assertThat(TemplateFragmentCalls.check(templates).violations())
                .containsExactly("page.html:11 page :: pager - missing [label]");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7057")
    @Test
    @DisplayName("an element with the name of a called fragment as its tag is found outside the fragment, also when it is a call "
            + "itself; one inside the fragment, in a comment or of a fragment nobody calls is not")
    void elementsWithTheNameOfAFragment() {
        String fragments = """
                <time th:fragment="time(instant)" th:text="${instant > now}">t</time>
                <div th:fragment="footer"><div>a</div><footer>b</footer></div>
                <aside th:fragment="aside">c</aside>
                <!-- <time>an example</time> -->
                <td><time th:replace="~{fragments :: time(${at})}">t</time></td>
                <footer>d</footer><aside>e</aside><timer>f</timer>
                """;
        String page = "<p th:replace=\"~{fragments :: footer}\"></p><time>g</time>";

        assertThat(TemplateFragmentCalls.elementsTakenForFragments(Map.of("fragments", fragments, "page", page)))
                .containsExactly("fragments.html:5 <time> is taken for the fragment of line 1",
                        "fragments.html:6 <footer> is taken for the fragment of line 2");
    }

    private static TemplateFragmentCalls.Result check(String page) {
        Map<String, String> templates = new LinkedHashMap<>();
        templates.put("fragments", FRAGMENTS);
        templates.put("page", page);
        return TemplateFragmentCalls.check(templates);
    }
}
