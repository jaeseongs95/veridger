// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.value.CodeValue;

/** The stored values of the attributes of a project. */
class ProjectAttrValueTest {

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.model.ProjectAttributesDomainBoundaryTest.projectAttrValueRejectsMixedCodeTextAndInvalidMainFlag()")
    void projectAttrValueRejectsMixedCodeTextAndInvalidMainFlag() {
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "WEB", CodeGroup.PROJECT_KIND, null, "text", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "WEB", null, CodeValue.of("WEB"), null, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "WEB", null, null, null, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "WEB", CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), "both", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "WEB", CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), null, 2))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "WEB", CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), null, -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("memo", ProjectAttrValue.SINGLE, null, null, "txt", 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("a code is main or not, a text never is; the value shown is the code or the text; a value is a code with its group or a "
            + "text, never both or neither")
    void aValueIsACodeOrAText() {
        ProjectAttrValue main = ProjectAttrValue.ofCode("kind", CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), true);
        ProjectAttrValue other = ProjectAttrValue.ofCode("kind", CodeGroup.PROJECT_KIND, CodeValue.of("CLI"), false);
        ProjectAttrValue text = ProjectAttrValue.ofText("memo", "x");

        assertThat(main.isMainCode()).isTrue();
        assertThat(main.mainFlag()).isEqualTo(1);
        assertThat(other.isMainCode()).isFalse();
        assertThat(other.key()).isEqualTo("CLI");
        assertThat(text.isMainCode()).isFalse();
        assertThat(text.key()).isEqualTo(ProjectAttrValue.SINGLE);
        assertThat(main.display()).isEqualTo("WEB");
        assertThat(text.display()).isEqualTo("x");
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "WEB", CodeGroup.PROJECT_KIND, null, null, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "WEB", null, CodeValue.of("WEB"), null, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "-", CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), "x", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("memo", "-", null, null, "x", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "WEB", CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), null, 2))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
