// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.json.JsonMapper;

@VeridgerKind("UNIT")
class FrontendManifestTest {

    private final FrontendManifest manifest = new FrontendManifest(JsonMapper.shared().readTree("""
            {
              "src/main.tsx": {"file": "main.js", "css": ["main.css"], "imports": ["_a"], "dynamicImports": ["_later"]},
              "_a": {"file": "a.js", "imports": ["_b"]},
              "_b": {"file": "b.js", "imports": ["_a"]},
              "_later": {"file": "later.js", "css": ["later.css"]},
              "src/devices/phone/kit.tsx": {"file": "kit.js", "css": ["kit.css"], "imports": ["_a", "src/main.tsx"]},
              "virtual:messages/ko": {"file": "ko.js"},
              "src/pages/phone/codes.tsx": {"file": "phone-codes.js", "imports": ["_b", "_c"]},
              "src/pages/shared/codes.tsx": {"file": "shared-codes.js"},
              "src/pages/shared/tasks.tsx": {"file": "tasks.js", "css": ["kit.css"], "dynamicImports": ["_later"]},
              "_c": {"file": "c.js"}
            }
            """));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8927")
    @Test
    @DisplayName("a page names what the entry, the kit, the texts and the page import, through their imports, each file once, "
            + "without the entry script and without what is imported only when asked")
    void everyImportedChunkOnce() {
        FrontendManifest.Links links = manifest.links("tasks", "phone", "ko");

        assertThat(manifest.script()).isEqualTo("/app/main.js");
        assertThat(links.modules()).containsExactly("/app/a.js", "/app/b.js", "/app/kit.js", "/app/ko.js", "/app/tasks.js");
        assertThat(links.styles()).containsExactly("/app/main.css", "/app/kit.css");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8928")
    @Test
    @DisplayName("the page of the device goes before the shared page of the same name")
    void thePageOfTheDeviceFirst() {
        assertThat(manifest.links("codes", "phone", "ko").modules())
                .contains("/app/phone-codes.js", "/app/c.js").doesNotContain("/app/shared-codes.js");
        assertThat(manifest.links("codes", "desktop", "ko").modules())
                .contains("/app/shared-codes.js").doesNotContain("/app/phone-codes.js");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8929")
    @Test
    @DisplayName("a page, device or language that the build lacks adds nothing")
    void theUnknownAddsNothing() {
        FrontendManifest.Links links = manifest.links("unknown", "watch", "fr");

        assertThat(links.modules()).containsExactly("/app/a.js", "/app/b.js");
        assertThat(links.styles()).containsExactly("/app/main.css");
    }
}
