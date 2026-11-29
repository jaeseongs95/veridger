// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Optional;
import org.veridger.domain.model.HostKey;
import org.springframework.data.repository.Repository;

/** Host keys: insert and read. Closing a key is a statement of {@link HostKeyStateRepository}. */
public interface HostKeyRepository extends Repository<HostKey, Long>, Insertable<HostKey> {

    Optional<HostKey> findById(Long id);
}
