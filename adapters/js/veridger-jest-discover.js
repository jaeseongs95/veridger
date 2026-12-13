#!/usr/bin/env node
// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const discover = require('./veridger-js-discover.js');

if (require.main === module) {
  try {
    discover.runCli(process.argv.slice(2), 'jest');
  } catch (err) {
    process.stderr.write(`veridger-jest-discover: ${err.message}\n`);
    process.exit(1);
  }
}

module.exports = discover;
