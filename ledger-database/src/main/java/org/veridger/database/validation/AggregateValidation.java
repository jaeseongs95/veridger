// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.validation;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.relational.core.mapping.event.BeforeConvertCallback;
import org.springframework.stereotype.Component;

/** Validates every aggregate that Spring Data JDBC is about to insert or update, whichever repository method writes it. */
@Component
public class AggregateValidation implements BeforeConvertCallback<Object> {

    private final ObjectProvider<Validator> validator;
    private final ViolationTranslator translator = new ViolationTranslator();

    public AggregateValidation(ObjectProvider<Validator> validator) {
        this.validator = validator;
    }

    @Override
    public Object onBeforeConvert(Object aggregate) {
        Set<ConstraintViolation<Object>> violations = validator.getObject().validate(aggregate);
        if (!violations.isEmpty()) {
            throw translator.translate(violations);
        }
        return aggregate;
    }
}
