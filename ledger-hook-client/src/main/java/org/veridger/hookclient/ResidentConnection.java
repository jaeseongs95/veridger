// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * One connection over the loopback, for one HTTP request to the resident program and its answer. It is made before anything is sent,
 * and what is sent goes over this connection and no other one, so {@link ResidentClient} can look in between who has taken it.
 *
 * <p>The clients of the JDK do not allow that: {@code HttpURLConnection} makes another connection by itself and sends the headers once
 * more when the first one fails, and {@code java.net.http.HttpClient} does not tell when it has made one. What the resident program
 * answers with is little of HTTP: a status, a few headers, and a body that has a length, comes in chunks or lasts until the end.
 */
final class ResidentConnection implements Closeable {

    private static final byte[] LOOPBACK = {127, 0, 0, 1};
    private static final String POST = "POST";
    private static final String LINE_END = "\r\n";
    /** The header and its value of a request whose body waits for the program to take it. */
    static final String EXPECT = "Expect";
    static final String CONTINUE_FIRST = "100-continue";
    private static final int CONTINUE = 100;
    private static final int STATUS_BEGIN = "HTTP/1.1 ".length();
    private static final int STATUS_END = STATUS_BEGIN + 3;
    private static final int NO_CONTENT = 204;
    /** The most that the head of an answer may take, and what stands between two chunks: the program sends a few short headers. */
    static final int MAX_HEAD_BYTES = 64 * 1024;
    /** The length of a body whose sender declared none. */
    private static final long UNDECLARED = -1;

    private final Socket socket;
    private final InputStream in;
    private final Map<String, String> headers = new LinkedHashMap<>();
    private int status;
    /** What the head that is being read, or what stands between two chunks, may still take. */
    private int headBytesLeft = MAX_HEAD_BYTES;

    private ResidentConnection(Socket socket) throws IOException {
        this.socket = socket;
        this.in = new BufferedInputStream(socket.getInputStream());
    }

    /**
     * A connection to the program that listens at this port.
     *
     * @param readTimeoutMillis how long each wait for the answer lasts, or 0 for one that takes the time that it takes
     * @throws java.net.ConnectException if nothing listens there
     */
    static ResidentConnection to(int port, int connectTimeoutMillis, int readTimeoutMillis) throws IOException {
        Socket socket = new Socket(Proxy.NO_PROXY);
        try {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(readTimeoutMillis);
            socket.connect(new InetSocketAddress(InetAddress.getByAddress(LOOPBACK), port), connectTimeoutMillis);
            return new ResidentConnection(socket);
        } catch (IOException | RuntimeException failure) {
            OwnerOnlyFiles.closeQuietly(socket, failure);
            throw failure;
        }
    }

    /**
     * Sends the request and waits for the head of its answer. With the header {@link #EXPECT} the body is sent only after the
     * program answered that it goes on; when it answers with anything else, that is the answer and the body is never sent.
     */
    void send(String method, String path, Map<String, String> requestHeaders, byte[] body) throws IOException {
        StringBuilder head = new StringBuilder(method).append(' ').append(path).append(" HTTP/1.1").append(LINE_END);
        head.append("Host: 127.0.0.1:").append(socket.getPort()).append(LINE_END);
        head.append("Connection: close").append(LINE_END);
        for (Map.Entry<String, String> header : requestHeaders.entrySet()) {
            String value = header.getValue();
            if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
                throw new IOException("the value of the header " + header.getKey() + " has more than one line");
            }
            head.append(header.getKey()).append(": ").append(value).append(LINE_END);
        }
        if (body.length > 0 || POST.equals(method)) {
            head.append("Content-Length: ").append(body.length).append(LINE_END);
        }
        head.append(LINE_END);
        OutputStream out = socket.getOutputStream();
        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (!CONTINUE_FIRST.equals(requestHeaders.get(EXPECT))) {
            out.write(body);
            readHead();
            return;
        }
        readHead();
        if (status == CONTINUE) {
            headers.clear();
            headBytesLeft = MAX_HEAD_BYTES;
            out.write(body);
            readHead();
        }
    }

    private void readHead() throws IOException {
        String first = line();
        if (!first.startsWith("HTTP/1.") || first.length() < STATUS_END) {
            throw new IOException("the answer is not one of HTTP");
        }
        try {
            status = Integer.parseInt(first.substring(STATUS_BEGIN, STATUS_END));
        } catch (NumberFormatException noStatus) {
            throw new IOException("the answer has no status", noStatus);
        }
        for (String line = line(); !line.isEmpty(); line = line()) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                throw new IOException("the answer has a header without a name");
            }
            headers.putIfAbsent(line.substring(0, colon).toLowerCase(Locale.ROOT), line.substring(colon + 1).strip());
        }
    }

    /**
     * A line of the head, or of what stands between two chunks, without its end.
     *
     * @throws IOException when the lines since the head or the last chunk began take more than {@link #MAX_HEAD_BYTES}
     */
    private String line() throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        for (int next = in.read(); next != '\n'; next = in.read()) {
            if (next < 0) {
                throw new EOFException("the connection ended before the answer did");
            }
            headBytesLeft--;
            if (headBytesLeft < 0) {
                throw new IOException("the head of the answer is larger than " + MAX_HEAD_BYTES + " bytes");
            }
            if (next != '\r') {
                line.write(next);
            }
        }
        return line.toString(StandardCharsets.ISO_8859_1);
    }

    /** The status of the answer. */
    int status() {
        return status;
    }

    /** The value of this header of the answer, or null if it has none. */
    @Nullable String header(String name) {
        return headers.get(name.toLowerCase(Locale.ROOT));
    }

    /** The length of the body as the program declared it, or -1 when it declared none. */
    long declaredLength() throws IOException {
        String declared = header("Content-Length");
        if (declared == null) {
            return UNDECLARED;
        }
        try {
            long length = Long.parseLong(declared);
            if (length >= 0) {
                return length;
            }
        } catch (NumberFormatException noNumber) {
            throw new IOException("the answer has an unusable length", noNumber);
        }
        throw new IOException("the answer has an unusable length");
    }

    /**
     * The body of the answer, to be asked for once: it is read from the connection and ends with it. One that breaks off before its
     * declared end is an {@link IOException} and never an end of the body.
     */
    InputStream body() throws IOException {
        boolean chunked = "chunked".equalsIgnoreCase(header("Transfer-Encoding"));
        return new Body(chunked, chunked || status == NO_CONTENT ? 0 : declaredLength());
    }

    /** Ends the connection; a read that waits in another thread ends with it. */
    @Override
    public void close() throws IOException {
        socket.close();
    }

    /** The bytes of the body, without the signs that stand between its chunks. */
    private final class Body extends InputStream {

        private final boolean chunked;
        /** What is left of the body, or of the chunk that is being read; {@link #UNDECLARED}: all that comes. */
        private long left;
        private boolean first = true;
        private boolean ended;

        Body(boolean chunked, long left) {
            this.chunked = chunked;
            this.left = left;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] bytes, int from, int length) throws IOException {
            Objects.checkFromIndexSize(from, length, bytes.length);
            if (length == 0) {
                return 0;
            }
            if (left == 0 && chunked && !ended) {
                nextChunk();
            }
            if (left == 0) {
                return -1;
            }
            int count = in.read(bytes, from, left < 0 ? length : (int) Math.min(length, left));
            if (count < 0 && left > 0) {
                throw new EOFException("the connection ended before the answer did");
            }
            if (left > 0) {
                left -= count;
            }
            return count;
        }

        private void nextChunk() throws IOException {
            headBytesLeft = MAX_HEAD_BYTES;
            if (!first && !line().isEmpty()) {
                throw new IOException("the answer has a chunk that is longer than its length");
            }
            first = false;
            String size = line();
            int extension = size.indexOf(';');
            try {
                left = Long.parseLong((extension < 0 ? size : size.substring(0, extension)).strip(), 16);
            } catch (NumberFormatException noNumber) {
                throw new IOException("the answer has a chunk of an unusable length", noNumber);
            }
            if (left < 0) {
                throw new IOException("the answer has a chunk of an unusable length");
            }
            if (left == 0) {
                ended = true;
                // the headers after the last chunk say nothing that a client of the program asks for
                String trailer = line();
                while (!trailer.isEmpty()) {
                    trailer = line();
                }
            }
        }
    }
}
