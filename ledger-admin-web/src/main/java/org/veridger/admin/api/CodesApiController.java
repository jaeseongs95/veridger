// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.CommonCodeService.CodeResult;
import org.veridger.application.admin.CommonCodeService.Confirmations;
import org.veridger.application.admin.CommonCodeService.ListedCode;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The common codes as JSON: the list, the addition and the change of one code. A code is never deleted; one that is no longer
 * used is set to {@code INACTIVE}. A change names the version that the list showed and confirms what the form of the console asks
 * to confirm.
 */
@RestController
@RequiredArgsConstructor
public class CodesApiController {

    /** An addition has nothing to confirm: only a change of a code that exists asks for it. */
    private static final Confirmations NOTHING_CONFIRMED = new Confirmations(false, false);

    /** The attribute columns of a request: one that is left out keeps its value, an empty text clears it. */
    public record AttributeColumns(@Nullable String atrb01, @Nullable String atrb02, @Nullable String atrb03,
            @Nullable String atrb04, @Nullable String atrb05, @Nullable String atrb06, @Nullable String atrb07,
            @Nullable String atrb08, @Nullable String atrb09, @Nullable String atrb10) {

        static @Nullable List<@Nullable String> inOrder(@Nullable AttributeColumns columns) {
            return columns == null ? null : Arrays.asList(columns.atrb01, columns.atrb02, columns.atrb03, columns.atrb04,
                    columns.atrb05, columns.atrb06, columns.atrb07, columns.atrb08, columns.atrb09, columns.atrb10);
        }
    }

    /** A code to add; the service checks every value and fills in what is left out. */
    public record NewCode(@Nullable String group, @Nullable String code, @Nullable String nameKo, @Nullable String nameEn,
            @Nullable String descriptionKo, @Nullable String descriptionEn, @Nullable Integer sortOrder,
            @Nullable String state, @Nullable String direction, @Nullable AttributeColumns attributes) {

        CodeCommand command() {
            return new CodeCommand(group, code, nameKo, nameEn, descriptionKo, descriptionEn, sortOrder, state, direction,
                    AttributeColumns.inOrder(attributes));
        }
    }

    /** The new values of a code, the version that the caller read and what the caller confirms. */
    public record ChangedCode(@Nullable Long version, @Nullable String nameKo, @Nullable String nameEn,
            @Nullable String descriptionKo, @Nullable String descriptionEn, @Nullable Integer sortOrder,
            @Nullable String state, @Nullable String direction, @Nullable AttributeColumns attributes,
            @Nullable Boolean confirmReactivation, @Nullable Boolean confirmImpact) {

        CodeCommand command(String group, String code) {
            return new CodeCommand(group, code, nameKo, nameEn, descriptionKo, descriptionEn, sortOrder, state, direction,
                    AttributeColumns.inOrder(attributes));
        }

        Confirmations confirmations() {
            return new Confirmations(Boolean.TRUE.equals(confirmReactivation), Boolean.TRUE.equals(confirmImpact));
        }
    }

    /** A code as stored; {@code attributes} holds the columns that have a value. */
    public record CodeView(String group, String code, String nameKo, String nameEn, @Nullable String descriptionKo,
            @Nullable String descriptionEn, int sortOrder, String state, String direction, Map<String, String> attributes,
            long version) {

        static CodeView of(ListedCode listed) {
            return of(listed.code(), listed.version());
        }

        static CodeView of(CodeResult result) {
            return of(result.code(), result.version());
        }

        private static CodeView of(CommonCode code, long version) {
            return new CodeView(code.group().name(), code.code().value(), code.nameKo(), code.nameEn(),
                    code.descriptionKo(), code.descriptionEn(), code.sortOrder(), code.state().name(),
                    code.direction().name(), code.attributes().present(), version);
        }
    }

    public record CodeList(List<CodeView> codes) {

        static CodeList of(List<ListedCode> listed) {
            return new CodeList(listed.stream().map(CodeView::of).toList());
        }
    }

    private final CommonCodeService codes;

    @GetMapping("/api/codes")
    CodeList list(@RequestParam(name = "group", required = false) @Nullable String group) {
        return CodeList.of(codes.listed(group));
    }

    @PostMapping("/api/codes")
    @ResponseStatus(HttpStatus.CREATED)
    CodeView add(@RequestBody NewCode body, OwnerIdentity actor) {
        return CodeView.of(codes.set(body.command(), null, NOTHING_CONFIRMED, actor));
    }

    @PutMapping("/api/codes/{group}/{code}")
    CodeView change(@PathVariable("group") String group, @PathVariable("code") String code,
            @RequestBody ChangedCode body, OwnerIdentity actor) {
        return CodeView.of(codes.change(body.command(group, code), body.version(), body.confirmations(), actor));
    }
}
