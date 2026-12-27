#!/usr/bin/env node
// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const discover = require('./veridger-js-discover.js');

if (require.main === module) {
  try {
    discover.runCli(process.argv.slice(2), 'vitest');
  } catch (err) {
    process.stderr.write(`veridger-vitest-discover: ${err.message}\n`);
    process.exitCode = 2;
  }
}

module.exports = discover;
