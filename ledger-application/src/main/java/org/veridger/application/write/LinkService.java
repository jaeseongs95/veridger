// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.WriteResult.LinkResult;
import org.veridger.domain.rule.Channel;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Link or unlink two entities through the author channel. */
@Service
@Transactional
@RequiredArgsConstructor
public class LinkService {

    private final LinkOperation operation;

    public LinkResult link(@Nullable String actor, LinkCommand command) {
        return operation.run(actor, Channel.AUTHOR, command);
    }
}
