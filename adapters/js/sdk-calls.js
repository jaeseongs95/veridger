// SPDX-License-Identifier: AGPL-3.0-or-later

'use strict';

const sdk = require('./veridger-sdk.js');

/** Calls a function of the SDK by its name: in the file of the tests the call would be a declaration of that file. */
function callSdk(name, ...args) {
  return sdk[name](...args);
}

module.exports = { callSdk };
