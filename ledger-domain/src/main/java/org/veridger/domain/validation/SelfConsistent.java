// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.validation;

import java.util.List;
import org.veridger.domain.error.ValidationIssue;

/**
 * A record with a rule over more than one of its values. The rule is a constraint of Jakarta Validation ({@link Consistent}, which
 * every implementation inherits), so it is checked wherever the record is validated, together with the constraints of its
 * components; a rule of a single value is one of those and not of this method.
 */
@Consistent
public interface SelfConsistent {

    /** The rules that the values break, with the path, the reason and its arguments as the caller is told; empty when none is. */
    List<ValidationIssue> inconsistencies();
}
