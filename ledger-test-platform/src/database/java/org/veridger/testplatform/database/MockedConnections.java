// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.sql.Connection;
import java.sql.SQLException;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** What a test says about the end of a transaction of a mocked connection: stubbing and checking, no commit of its own. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class MockedConnections {

    public static void failRollback(Connection mock, SQLException failure) throws SQLException {
        doThrow(failure).when(mock).rollback();
    }

    public static void verifyNotCommitted(Connection mock) throws SQLException {
        verify(mock, never()).commit();
    }
}
