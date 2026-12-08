-- SPDX-License-Identifier: AGPL-3.0-or-later

-- Global ordering indexes for cross-project verification lists (newest recorded records and waived completions first).
CREATE INDEX ix_verification_rec ON verification (recorded_at, id);
CREATE INDEX ix_vw_waived ON verification_waiver (waived_at, history_id);
