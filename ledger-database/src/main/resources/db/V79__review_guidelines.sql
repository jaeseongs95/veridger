-- SPDX-License-Identifier: AGPL-3.0-or-later

-- V79: the review guidelines of the owner. Each saving is a row of its own and the newest one is in effect; an empty text means
-- that there are none. No row is written here: the server has no guidelines until the owner writes some.

CREATE TABLE review_guidelines (
  version         BIGINT       NOT NULL,
  guidelines_text ${long_text} NOT NULL,
  saved_by        VARCHAR(300) NOT NULL,
  saved_at        TIMESTAMP    NOT NULL,
  CONSTRAINT pk_review_guidelines PRIMARY KEY (version)
);
