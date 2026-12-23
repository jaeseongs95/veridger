// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.PageSessions;

/**
 * ATD-08: the model of the attachment settings page, made from the place and the policy beans alone (no attachment file is read,
 * there is no check to run): each part is there exactly when its bean is, and the places are offered once each, the place in use
 * first.
 */
@VeridgerKind("UNIT")
class AttachmentConsoleSettingsTest {

    private static final Path ROOT = Path.of("attachments").toAbsolutePath();

    private static <T> ObjectProvider<T> provider(Class<T> type, @Nullable T bean) {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        if (bean != null) {
            factory.registerSingleton(type.getSimpleName(), bean);
        }
        return factory.getBeanProvider(type);
    }

    private static AttachmentConsole console(@Nullable AttachmentLocations locations,
            @Nullable AttachmentUploadPolicy policy) {
        return new AttachmentConsole(mock(AttachmentPanels.class), provider(AttachmentLocations.class, locations),
                provider(AttachmentUploadPolicy.class, policy), mock(PageSessions.class));
    }

    private static AttachmentLocations locations(String active) {
        AttachmentLocations locations = mock(AttachmentLocations.class);
        when(locations.activePath()).thenReturn(active);
        when(locations.availablePaths()).thenReturn(List.of(ROOT, ROOT.resolveSibling("alternate")));
        when(locations.createdPaths()).thenReturn(List.of(ROOT.resolve("locations").resolve("made"),
                ROOT.resolveSibling("alternate")));
        when(locations.locationsFolder()).thenReturn(ROOT.resolve("locations"));
        return locations;
    }

    private static AttachmentUploadPolicy policy(int limit) {
        AttachmentUploadPolicy policy = mock(AttachmentUploadPolicy.class);
        when(policy.manifestLimitKiB()).thenReturn(limit);
        return policy;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0561")
    @Test
    @DisplayName("ATD-08: with both beans the model has the place in use first and every place once as text, the folder of a new "
            + "place with its separator and the limit with its range; with one bean only that part; with none it is not "
            + "configured; it never has a check result")
    void atd08_settingsModel() {
        String made = ROOT.resolve("locations").resolve("made").toString();
        Map<String, @Nullable Object> both = console(locations(made), policy(512)).settings().attributes();

        assertThat(both).containsEntry("configured", true).containsEntry("storagePath", made)
                .containsEntry("storagePaths", List.of(made, ROOT.toString(), ROOT.resolveSibling("alternate").toString()))
                .containsEntry("locationsPrefix", ROOT.resolve("locations") + ROOT.getFileSystem().getSeparator())
                .containsEntry("manifestLimit", 512).containsEntry("minManifestLimit", 16)
                .containsEntry("maxManifestLimit", 10_240).doesNotContainKey("health");

        Map<String, @Nullable Object> storageOnly = console(locations(ROOT.toString()), null).settings().attributes();
        assertThat(storageOnly).containsEntry("configured", true).containsKey("storagePath")
                .doesNotContainKeys("manifestLimit", "minManifestLimit", "maxManifestLimit");
        assertThat(storageOnly.get("storagePaths")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .first().isEqualTo(ROOT.toString());

        Map<String, @Nullable Object> policyOnly = console(null, policy(256)).settings().attributes();
        assertThat(policyOnly).containsEntry("configured", true).containsEntry("manifestLimit", 256)
                .doesNotContainKeys("storagePath", "storagePaths", "locationsPrefix");

        assertThat(console(null, null).settings().attributes()).containsExactly(Map.entry("configured", false));
    }
}
