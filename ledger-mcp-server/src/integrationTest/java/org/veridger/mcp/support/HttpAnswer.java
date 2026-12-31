// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import org.veridger.testing.TestHttp;

/** What the server answered, with the body as text or as bytes. */
public record HttpAnswer<B>(int statusCode, TestHttp.Headers headers, B body) {

    public static HttpAnswer<String> text(TestHttp.Reply reply) {
        return new HttpAnswer<>(reply.status(), reply.headers(), reply.text());
    }

    public static HttpAnswer<byte[]> bytes(TestHttp.Reply reply) {
        return new HttpAnswer<>(reply.status(), reply.headers(), reply.bytes());
    }
}
