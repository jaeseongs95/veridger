// SPDX-License-Identifier: AGPL-3.0-or-later
import "./styles.css";
import { fetchAhead } from "./lib/fetch-ahead";
import type { Device } from "./lib/types";
import { firstPage, start } from "./start";

await start();
fetchAhead(firstPage().props, document.documentElement.dataset.device as Device);
