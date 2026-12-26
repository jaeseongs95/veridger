// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.veridger.domain.value.Token;

/** The languages of the headings of an exported work-rule document. */
@Getter
@RequiredArgsConstructor
public enum ExportLanguage implements Token {
    EN("en"),
    KO("ko");

    private final String token;
}
