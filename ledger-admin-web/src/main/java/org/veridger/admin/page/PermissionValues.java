// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import java.io.Serial;
import org.veridger.domain.rule.ProvidedPreset;
import org.veridger.domain.rule.Scope;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.StdSerializer;

/** The permissions as the forms of the pages send them back: a scope is its token, a provided preset its name and its scopes. */
final class PermissionValues extends SimpleModule {

    @Serial
    private static final long serialVersionUID = 1L;

    PermissionValues() {
        addSerializer(Scope.class, new ScopeToken());
        addSerializer(ProvidedPreset.class, new PresetScopes());
    }

    private static final class ScopeToken extends StdSerializer<Scope> {

        ScopeToken() {
            super(Scope.class);
        }

        @Override
        public void serialize(Scope scope, JsonGenerator json, SerializationContext context) {
            json.writeString(scope.token());
        }
    }

    private static final class PresetScopes extends StdSerializer<ProvidedPreset> {

        PresetScopes() {
            super(ProvidedPreset.class);
        }

        @Override
        public void serialize(ProvidedPreset preset, JsonGenerator json, SerializationContext context) {
            json.writeStartObject();
            json.writeStringProperty("name", preset.token());
            json.writePOJOProperty("scopes", preset.scopes());
            json.writeEndObject();
        }
    }
}
