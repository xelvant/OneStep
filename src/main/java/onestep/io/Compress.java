package onestep.io;

import onestep.core.GameException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.Inflater;
import java.util.zip.ZipException;

/** Raw DEFLATE and gzip helpers with bounded output and async variants. */
public final class Compress {
    private static final int BUFFER = 16 * 1024;

    private Compress() { }

    /** Raw DEFLATE (no zlib header), suitable for the {@code .deflate} format. */
    public static byte[] deflate(byte[] data) {
        byte[] input = require(data, "deflate");
        BoundedOutput out = new BoundedOutput("deflate", IoLimits.maxDecodedBytes);
        Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        try {
            byte[] buffer = new byte[BUFFER];
            def.setInput(input);
            def.finish();
            int stalls = 0;
            while (!def.finished()) {
                int n = def.deflate(buffer);
                if (n > 0) {
                    out.write(buffer, 0, n);
                    stalls = 0;
                } else if (++stalls > 8) {
                    throw new GameException("deflate: compressor stalled");
                }
            }
        } finally {
            def.end();
        }
        return out.toByteArray();
    }

    /** Inflates raw DEFLATE data; malformed or truncated streams become GameException. */
    public static byte[] inflate(byte[] data) {
        byte[] input = require(data, "inflate");
        BoundedOutput out = new BoundedOutput("inflate", inflateLimit());
        Inflater inf = new Inflater(true);
        try {
            byte[] buffer = new byte[BUFFER];
            inf.setInput(input);
            int stalls = 0;
            while (!inf.finished()) {
                int n;
                try {
                    n = inf.inflate(buffer);
                } catch (DataFormatException e) {
                    throw new GameException("inflate: malformed deflate stream: " + e.getMessage(), e);
                }
                if (n > 0) {
                    out.write(buffer, 0, n);
                    stalls = 0;
                    continue;
                }
                if (inf.needsDictionary()) throw new GameException("inflate: preset dictionary is unsupported");
                if (inf.needsInput()) throw new GameException("inflate: truncated deflate stream");
                if (++stalls > 8) throw new GameException("inflate: decompressor stalled");
            }
        } finally {
            inf.end();
        }
        return out.toByteArray();
    }

    /** Compresses bytes into a complete gzip stream. */
    public static byte[] gzip(byte[] data) {
        byte[] input = require(data, "gzip");
        BoundedOutput out = new BoundedOutput("gzip", IoLimits.maxDecodedBytes);
        OutputStream sink = new OutputStream() {
            @Override public void write(int b) { out.write(new byte[]{(byte) b}, 0, 1); }
            @Override public void write(byte[] b, int off, int len) { out.write(b, off, len); }
        };
        try (GZIPOutputStream gz = new GZIPOutputStream(sink, BUFFER)) {
            gz.write(input);
        } catch (IOException e) {
            throw new GameException("gzip: cannot compress " + input.length + " bytes: " + e.getMessage(), e);
        }
        return out.toByteArray();
    }

    /** Decompresses a complete gzip stream; malformed or truncated streams become GameException. */
    public static byte[] gunzip(byte[] data) {
        byte[] input = require(data, "gunzip");
        BoundedOutput out = new BoundedOutput("gunzip", inflateLimit());
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(input), BUFFER)) {
            byte[] buffer = new byte[BUFFER];
            int n;
            while ((n = gz.read(buffer)) != -1) {
                if (n > 0) out.write(buffer, 0, n);
            }
        } catch (EOFException e) {
            throw new GameException("gunzip: truncated gzip stream", e);
        } catch (ZipException e) {
            throw new GameException("gunzip: malformed gzip stream: " + e.getMessage(), e);
        } catch (IOException e) {
            throw new GameException("gunzip: cannot decompress: " + e.getMessage(), e);
        }
        return out.toByteArray();
    }

    public static CompletableFuture<byte[]> deflateAsync(byte[] data) {
        return CompletableFuture.supplyAsync(() -> deflate(data), IO.workerPool());
    }

    public static CompletableFuture<byte[]> inflateAsync(byte[] data) {
        return CompletableFuture.supplyAsync(() -> inflate(data), IO.workerPool());
    }

    public static CompletableFuture<byte[]> gzipAsync(byte[] data) {
        return CompletableFuture.supplyAsync(() -> gzip(data), IO.workerPool());
    }

    /** Human-readable capability list; lz4 is deliberately not implemented. */
    public static String supported() { return "deflate, gzip (lz4 NOT DONE)"; }

    /** Called reflectively by IOBuiltins. */
    public static void registerIO() {
        IO.registerLoader("deflate", (in, name) -> inflate(readBounded(in, name)));
        IO.registerExporter("deflate", (value, out, name) -> out.write(deflate(bytesOf(value, name))));
        IO.registerLoader("gz", (in, name) -> gunzip(readBounded(in, name)));
        IO.registerExporter("gz", (value, out, name) -> out.write(gzip(bytesOf(value, name))));
    }

    private static long inflateLimit() {
        long limit = Math.min(IoLimits.maxInflateBytes, IoLimits.maxDecodedBytes);
        if (limit <= 0) throw new GameException("inflate: invalid size limit " + limit);
        return limit;
    }

    private static byte[] require(byte[] data, String kind) {
        if (data == null) throw new GameException(kind + ": null input");
        return data;
    }

    private static byte[] bytesOf(Object value, String name) {
        if (value instanceof byte[] bytes) return bytes;
        if (value instanceof String text) return text.getBytes(StandardCharsets.UTF_8);
        throw new GameException(name + ": expected byte[] or String for compression, got "
                + (value == null ? "null" : value.getClass().getName()));
    }

    private static byte[] readBounded(InputStream in, String name) throws IOException {
        BoundedOutput out = new BoundedOutput(name, IoLimits.maxDecodedBytes);
        byte[] buffer = new byte[BUFFER];
        int n;
        while ((n = in.read(buffer)) != -1) {
            if (n > 0) out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    /** Grow-only sink that refuses to allocate beyond a shared safety limit. */
    private static final class BoundedOutput {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream(BUFFER);
        private final long limit;
        private final String source;

        BoundedOutput(String source, long limit) {
            this.source = source;
            this.limit = limit;
            if (limit <= 0) throw new GameException(source + ": invalid size limit " + limit);
        }

        void write(byte[] bytes, int off, int len) {
            if (bytes == null || off < 0 || len < 0 || (long) off + len > bytes.length) {
                throw new GameException(source + ": invalid output range");
            }
            if ((long) out.size() + len > limit) {
                throw new GameException(source + ": output exceeds size limit " + limit);
            }
            out.write(bytes, off, len);
        }

        byte[] toByteArray() { return out.toByteArray(); }
    }
}
