package onestep.io;

import onestep.core.GameException;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.InaccessibleObjectException;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.CRC32;

/**
 * Versioned binary serializer built on {@link ByteWriter}/{@link ByteReader}.
 *
 * <p>The stream carries a magic/version header, a schema version, the root type name, a payload
 * length and a CRC-32. Only classes explicitly registered here (or the root type explicitly
 * requested by the caller) may be named in the stream; class names found in data never cause a
 * class to be loaded or instantiated. The reflection-based {@link #autoFor(Class)} handles fields,
 * records, enums, arrays, collections, maps, nulls and nested objects. Fields can be given stable
 * numeric ids with {@link FieldId} so new optional fields can be added compatibly; unknown ids are
 * skipped on read. Cycles and excessive depth/element counts fail with clear GameExceptions.</p>
 */
public final class Serializer {
    private static final byte[] MAGIC = {'O', 'S', 'E', 'R'};
    private static final int FORMAT_VERSION = 1;
    private static final String SOURCE = "<serialized>";

    private static final int TAG_NULL = 0;
    private static final int TAG_BOOLEAN = 1;
    private static final int TAG_BYTE = 2;
    private static final int TAG_SHORT = 3;
    private static final int TAG_INT = 4;
    private static final int TAG_LONG = 5;
    private static final int TAG_FLOAT = 6;
    private static final int TAG_DOUBLE = 7;
    private static final int TAG_CHAR = 8;
    private static final int TAG_STRING = 9;
    private static final int TAG_ENUM = 10;
    private static final int TAG_BIGINT = 11;
    private static final int TAG_BIGDEC = 12;
    private static final int TAG_CLASSREF = 13;
    private static final int TAG_ARRAY = 14;
    private static final int TAG_LIST = 15;
    private static final int TAG_MAP = 16;
    private static final int TAG_OBJECT = 17;
    private static final int TAG_CUSTOM = 18;

    private static final int AC_BOOLEAN = 0, AC_BYTE = 1, AC_CHAR = 2, AC_SHORT = 3,
            AC_INT = 4, AC_LONG = 5, AC_FLOAT = 6, AC_DOUBLE = 7, AC_OBJECT = 8;

    private static final Map<Class<?>, Registration> REGISTRY = new ConcurrentHashMap<>();
    private static final Map<String, Class<?>> BY_NAME = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Schema> SCHEMAS = new ConcurrentHashMap<>();
    private static final Map<String, Class<?>> SAFE = safeClasses();

    /** Custom binary codec for one class; {@code type} is the declared class at this boundary. */
    public interface SerializerFn {
        void write(Object value, ByteWriter out);
        Object read(ByteReader in, Class<?> type);
    }

    @FunctionalInterface public interface Writer<T> { void write(T value, ByteWriter out); }
    @FunctionalInterface public interface Reader<T> { T read(ByteReader in); }

    /** Gives a field a stable numeric wire id so fields can be added without breaking old saves. */
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    @java.lang.annotation.Target(java.lang.annotation.ElementType.FIELD)
    public @interface FieldId { int value(); }

    private record Registration(Class<?> type, int version, SerializerFn codec) { }

    private Serializer() { }

    public static void registerIO() {
        IO.registerLoader("ser", (in, name) -> fromBytes(Json.readBounded(in, name), Object.class));
        IO.registerExporter("ser", (value, out, name) -> out.write(toBytes(value)));
    }

    public static void register(Class<?> type, SerializerFn codec) { register(type, 0, codec); }

    public static <T> void register(Class<T> type, Writer<T> writer, Reader<T> reader) {
        if (writer == null || reader == null) throw new GameException("Serializer: null codec for " + type);
        register(type, new SerializerFn() {
            @Override public void write(Object value, ByteWriter out) { writer.write(type.cast(value), out); }
            @Override public Object read(ByteReader in, Class<?> declared) { return reader.read(in); }
        });
    }

    public static void register(Class<?> type, int version, SerializerFn codec) {
        if (type == null || codec == null) throw new GameException("Serializer: null registration");
        if (version < 0) throw new GameException("Serializer: negative schema version for " + type.getName());
        Registration previous = REGISTRY.put(type, new Registration(type, version, codec));
        BY_NAME.put(type.getName(), type);
        if (previous != null && previous.codec() != codec) {
            onestep.core.Log.warn("Serializer: replacing codec for %s", type.getName());
        }
    }

    public static int schemaVersion(Class<?> type) {
        Registration r = type == null ? null : REGISTRY.get(type);
        return r == null ? 0 : r.version();
    }

    /** Reflection-based codec for a type; equivalent to the automatic fallback used by toBytes. */
    public static <T> SerializerFn autoFor(Class<T> type) {
        if (type == null) throw new GameException("Serializer: null auto type");
        return new SerializerFn() {
            @Override public void write(Object value, ByteWriter out) {
                if (value != null && !type.isInstance(value)) {
                    throw new GameException("Serializer: " + value.getClass().getName() + " is not a " + type.getName());
                }
                writeValue(value, type, null, out, 0, new WriteContext(type));
            }
            @Override public Object read(ByteReader in, Class<?> declared) {
                return readValue(type, null, in, 0, new ReadContext(type));
            }
        };
    }

    // ------------------------------------------------------------------ stream

    public static byte[] toBytes(Object value) {
        if (value == null) throw new GameException("Serializer: cannot serialize a null root");
        Class<?> root = value.getClass();
        Registration registration = REGISTRY.get(root);
        int version = registration == null ? 0 : registration.version();
        ByteWriter body = ByteWriter.create();
        if (registration != null && registration.codec() != null) {
            body.writeU8(TAG_CUSTOM);
            body.writeString(root.getName());
            registration.codec().write(value, body);
        } else {
            writeValue(value, root, null, body, 0, new WriteContext(root));
        }
        byte[] payload = body.toBytes();
        ByteWriter out = ByteWriter.create(64 + payload.length);
        out.writeBytes(MAGIC);
        out.writeInt(FORMAT_VERSION);
        out.writeInt(version);
        out.writeByte(0); // reserved flags
        out.writeString(root.getName());
        out.writeInt(payload.length);
        long crc = crc(payload, 0, payload.length, headerPrefix(root.getName(), version));
        out.writeLong(crc);
        out.writeBytes(payload);
        return out.toBytes();
    }

    public static <T> T fromBytes(byte[] bytes, Class<T> type) {
        if (type == null) throw new GameException("Serializer: null target type");
        if (bytes == null || bytes.length < 40) throw new GameException(SOURCE + ": truncated stream");
        ByteReader in = ByteReader.of(bytes, SOURCE);
        byte[] magic = in.readBytes(4);
        if (!java.util.Arrays.equals(magic, MAGIC)) throw new GameException(SOURCE + ": bad magic");
        int format = in.readInt();
        if (format != FORMAT_VERSION) {
            throw new GameException(SOURCE + ": unsupported format version " + format + " (expected " + FORMAT_VERSION + ")");
        }
        int version = in.readInt();
        int flags = in.readU8();
        if (flags != 0) throw new GameException(SOURCE + ": unknown header flags " + flags);
        String className = in.readString();
        int length = in.readInt();
        long expectedCrc = in.readLong();
        int crcOffset = in.position();
        if (length < 0 || length > IoLimits.maxDecodedBytes) {
            throw new GameException(SOURCE + ": invalid payload length " + length);
        }
        if (in.remaining() != length) {
            throw new GameException(SOURCE + ": payload length " + length + " does not match remaining "
                    + in.remaining() + " bytes");
        }
        long actualCrc = crc(bytes, crcOffset, length, headerPrefix(className, version));
        if (actualCrc != expectedCrc) throw new GameException(SOURCE + ": CRC mismatch (corrupt stream)");

        Class<?> resolved = resolveClass(className, type);
        if (type != Object.class && !type.isAssignableFrom(resolved)) {
            throw new GameException(SOURCE + ": stream type " + className + " is not a " + type.getName());
        }
        Registration registration = REGISTRY.get(resolved);
        if (version > (registration == null ? 0 : registration.version())) {
            throw new GameException(SOURCE + ": stream schema version " + version + " is newer than supported version "
                    + (registration == null ? 0 : registration.version()) + " for " + className);
        }
        Object value;
        if (registration != null && registration.codec() != null) {
            int tag = in.readU8();
            if (tag != TAG_CUSTOM) throw new GameException(SOURCE + ": expected custom payload tag");
            String codecName = in.readString();
            if (!codecName.equals(className)) throw new GameException(SOURCE + ": codec name mismatch");
            value = registration.codec().read(in, resolved);
        } else {
            value = readValue(resolved, null, in, 0, new ReadContext(resolved));
        }
        if (in.remaining() != 0) throw new GameException(SOURCE + ": trailing bytes after payload");
        if (value != null && !resolved.isInstance(value)) {
            throw new GameException(SOURCE + ": decoder returned " + value.getClass().getName()
                    + " for " + className);
        }
        return type.cast(value);
    }

    private static byte[] headerPrefix(String className, int version) {
        ByteWriter w = ByteWriter.create(32 + className.length());
        w.writeBytes(MAGIC);
        w.writeInt(FORMAT_VERSION);
        w.writeInt(version);
        w.writeByte(0);
        w.writeString(className);
        w.writeInt(0); // length is not covered; payload length is checked separately
        return w.toBytes();
    }

    private static long crc(byte[] payload, int offset, int length, byte[] header) {
        CRC32 crc = new CRC32();
        crc.update(header, 0, header.length);
        crc.update(payload, offset, length);
        return crc.getValue();
    }

    // ------------------------------------------------------------------ contexts

    private static final class WriteContext {
        final IdentityHashMap<Object, Boolean> active = new IdentityHashMap<>();
        final Class<?> root;
        int count;
        WriteContext(Class<?> root) { this.root = root; }
    }

    private static final class ReadContext {
        final Class<?> root;
        int count;
        ReadContext(Class<?> root) { this.root = root; }
    }

    private static void checkDepth(int depth) {
        if (depth > IoLimits.maxNestingDepth) {
            throw new GameException("Serializer: nesting depth exceeds " + IoLimits.maxNestingDepth);
        }
    }

    private static void checkCount(WriteContext ctx) {
        if (++ctx.count > IoLimits.maxElements) {
            throw new GameException("Serializer: element count exceeds " + IoLimits.maxElements);
        }
    }

    private static void checkCount(ReadContext ctx) {
        if (++ctx.count > IoLimits.maxElements) {
            throw new GameException("Serializer: element count exceeds " + IoLimits.maxElements);
        }
    }

    // ------------------------------------------------------------------ value codec

    private static void writeValue(Object value, Class<?> declared, Type generic, ByteWriter out,
                                   int depth, WriteContext ctx) {
        checkDepth(depth);
        checkCount(ctx);
        if (value == null) { out.writeU8(TAG_NULL); return; }
        Class<?> runtime = value.getClass();
        Class<?> expected = declared == null ? Object.class : declared;
        boolean containerExpected = expected.isArray() || Collection.class.isAssignableFrom(expected)
                || Map.class.isAssignableFrom(expected);
        boolean polymorphic = runtime != expected && isStructured(runtime) && !containerExpected;
        if (polymorphic) {
            String name = allowedName(runtime, ctx.root);
            if (name == null) {
                throw new GameException("Serializer: runtime type " + runtime.getName()
                        + " is not registered; register it with Serializer.register()");
            }
            out.writeU8(TAG_CLASSREF).writeString(name);
            writeValue(value, runtime, runtime, out, depth + 1, ctx);
            return;
        }
        Registration custom = REGISTRY.get(runtime);
        if (custom != null && custom.codec() != null) {
            out.writeU8(TAG_CUSTOM).writeString(runtime.getName());
            custom.codec().write(value, out);
            return;
        }
        if (value instanceof Boolean v) { out.writeU8(TAG_BOOLEAN).writeU8(v ? 1 : 0); return; }
        if (value instanceof Byte v) { out.writeU8(TAG_BYTE).writeByte(v); return; }
        if (value instanceof Short v) { out.writeU8(TAG_SHORT).writeShort(v); return; }
        if (value instanceof Integer v) { out.writeU8(TAG_INT).writeInt(v); return; }
        if (value instanceof Long v) { out.writeU8(TAG_LONG).writeLong(v); return; }
        if (value instanceof Float v) { out.writeU8(TAG_FLOAT).writeFloat(v); return; }
        if (value instanceof Double v) { out.writeU8(TAG_DOUBLE).writeDouble(v); return; }
        if (value instanceof Character v) { out.writeU8(TAG_CHAR).writeShort(v); return; }
        if (value instanceof String v) { out.writeU8(TAG_STRING).writeString(v); return; }
        if (value instanceof BigInteger v) { out.writeU8(TAG_BIGINT).writeString(v.toString()); return; }
        if (value instanceof BigDecimal v) { out.writeU8(TAG_BIGDEC).writeString(v.toString()); return; }
        if (value instanceof Enum<?> v) { out.writeU8(TAG_ENUM).writeString(v.name()); return; }
        if (visit(value, ctx)) {
            try {
                if (runtime.isArray()) {
                    writeArray(value, runtime, generic, out, depth, ctx);
                } else if (value instanceof Collection<?> list) {
                    out.writeU8(TAG_LIST).writeVarint(list.size());
                    Type elementType = generic instanceof ParameterizedType p && p.getActualTypeArguments().length == 1
                            ? p.getActualTypeArguments()[0] : Object.class;
                    for (Object item : list) writeValue(item, rawClass(elementType), elementType, out, depth + 1, ctx);
                } else if (value instanceof Map<?, ?> map) {
                    out.writeU8(TAG_MAP).writeVarint(map.size());
                    Type kt = Object.class, vt = Object.class;
                    if (generic instanceof ParameterizedType p && p.getActualTypeArguments().length == 2) {
                        kt = p.getActualTypeArguments()[0];
                        vt = p.getActualTypeArguments()[1];
                    }
                    for (Map.Entry<?, ?> e : map.entrySet()) {
                        writeValue(e.getKey(), rawClass(kt), kt, out, depth + 1, ctx);
                        writeValue(e.getValue(), rawClass(vt), vt, out, depth + 1, ctx);
                    }
                } else {
                    writeObject(value, runtime, out, depth, ctx);
                }
            } finally {
                ctx.active.remove(value);
            }
        }
    }

    private static boolean visit(Object value, WriteContext ctx) {
        if (ctx.active.put(value, Boolean.TRUE) != null) {
            throw new GameException("Serializer: cycle detected at " + value.getClass().getName()
                    + " (self-referential objects are not supported)");
        }
        return true;
    }

    private static void writeArray(Object value, Class<?> runtime, Type generic, ByteWriter out,
                                   int depth, WriteContext ctx) {
        Class<?> component = runtime.getComponentType();
        int length = Array.getLength(value);
        int code = componentCode(component);
        out.writeU8(TAG_ARRAY).writeU8(code).writeVarint(length);
        if (code != AC_OBJECT) {
            for (int i = 0; i < length; i++) writePrimitive(component, Array.get(value, i), out);
            return;
        }
        Type genericComponent = generic instanceof GenericArrayType g ? g.getGenericComponentType() : component;
        for (int i = 0; i < length; i++) {
            writeValue(Array.get(value, i), component, genericComponent, out, depth + 1, ctx);
        }
    }

    private static void writePrimitive(Class<?> component, Object value, ByteWriter out) {
        if (component == boolean.class) out.writeU8((Boolean) value ? 1 : 0);
        else if (component == byte.class) out.writeByte((Byte) value);
        else if (component == char.class) out.writeShort((Character) value);
        else if (component == short.class) out.writeShort((Short) value);
        else if (component == int.class) out.writeInt((Integer) value);
        else if (component == long.class) out.writeLong((Long) value);
        else if (component == float.class) out.writeFloat((Float) value);
        else if (component == double.class) out.writeDouble((Double) value);
        else throw new GameException("Serializer: unsupported primitive " + component.getName());
    }

    private static Object readValue(Class<?> declared, Type generic, ByteReader in,
                                    int depth, ReadContext ctx) {
        checkDepth(depth);
        checkCount(ctx);
        Class<?> expected = declared == null ? Object.class : declared;
        int tag = in.readU8();
        switch (tag) {
            case TAG_NULL:
                if (expected.isPrimitive()) throw new GameException(SOURCE + ": null for primitive " + expected.getName());
                return null;
            case TAG_BOOLEAN: return expectBoolean(in.readU8() != 0, expected);
            case TAG_BYTE: return expectNumber(in.readByte(), expected, byte.class);
            case TAG_SHORT: return expectNumber(in.readShort(), expected, short.class);
            case TAG_INT: return expectNumber(in.readInt(), expected, int.class);
            case TAG_LONG: return expectNumber(in.readLong(), expected, long.class);
            case TAG_FLOAT: return expectNumber(in.readFloat(), expected, float.class);
            case TAG_DOUBLE: return expectNumber(in.readDouble(), expected, double.class);
            case TAG_CHAR: return expectNumber((char) in.readShort(), expected, char.class);
            case TAG_STRING: {
                String v = in.readString();
                if (expected != Object.class && expected != CharSequence.class && expected != String.class) {
                    throw typeMismatch(expected, "string");
                }
                return v;
            }
            case TAG_BIGINT: {
                try { return new BigInteger(in.readString()); }
                catch (NumberFormatException e) { throw new GameException(SOURCE + ": invalid BigInteger", e); }
            }
            case TAG_BIGDEC: {
                try { return new BigDecimal(in.readString()); }
                catch (NumberFormatException e) { throw new GameException(SOURCE + ": invalid BigDecimal", e); }
            }
            case TAG_ENUM: {
                String name = in.readString();
                if (!expected.isEnum()) throw typeMismatch(expected, "enum");
                try {
                    @SuppressWarnings({"rawtypes", "unchecked"})
                    Object v = Enum.valueOf((Class<? extends Enum>) expected, name);
                    return v;
                } catch (IllegalArgumentException e) {
                    throw new GameException(SOURCE + ": unknown enum constant " + name + " for " + expected.getName(), e);
                }
            }
            case TAG_CLASSREF: {
                String name = in.readString();
                Class<?> runtime = resolveClass(name, ctx.root);
                if (!expected.isAssignableFrom(runtime) && expected != Object.class) {
                    throw new GameException(SOURCE + ": class " + name + " is not compatible with " + expected.getName());
                }
                return readValue(runtime, runtime, in, depth + 1, ctx);
            }
            case TAG_CUSTOM: {
                String name = in.readString();
                Class<?> runtime = resolveClass(name, ctx.root);
                Registration registration = REGISTRY.get(runtime);
                if (registration == null || registration.codec() == null) {
                    throw new GameException(SOURCE + ": no codec for " + name);
                }
                return registration.codec().read(in, runtime);
            }
            case TAG_ARRAY: return readArray(expected, in, depth, ctx);
            case TAG_LIST: return readCollection(expected, generic, in, depth, ctx);
            case TAG_MAP: return readMap(generic, in, depth, ctx);
            case TAG_OBJECT: return readObject(expected, in, depth, ctx);
            default: throw new GameException(SOURCE + ": unknown type tag " + tag);
        }
    }

    private static Object expectBoolean(boolean v, Class<?> expected) {
        Class<?> boxed = expected == boolean.class ? Boolean.class : expected;
        if (boxed != Object.class && boxed != Boolean.class) throw typeMismatch(expected, "boolean");
        return v;
    }

    private static Object expectNumber(Object v, Class<?> expected, Class<?> wireType) {
        Class<?> boxed = box(expected);
        if (boxed == Object.class || boxed.isAssignableFrom(box(wireType))) return v;
        throw typeMismatch(expected, wireType.getSimpleName().toLowerCase(java.util.Locale.ROOT));
    }

    private static GameException typeMismatch(Class<?> expected, String actual) {
        return new GameException(SOURCE + ": wire type " + actual + " does not match declared type "
                + expected.getName());
    }

    private static Object readArray(Class<?> expected, ByteReader in, int depth, ReadContext ctx) {
        int code = in.readU8();
        long length = in.readVarint();
        if (length > IoLimits.maxElements) throw new GameException(SOURCE + ": array length exceeds limit");
        if (!expected.isArray()) throw typeMismatch(expected, "array");
        Class<?> component = expected.getComponentType();
        int expectedCode = componentCode(component);
        if (expectedCode != code) {
            throw new GameException(SOURCE + ": array component mismatch for " + expected.getName());
        }
        Object array = Array.newInstance(component, (int) length);
        if (code != AC_OBJECT) {
            for (int i = 0; i < length; i++) Array.set(array, i, readPrimitive(component, in));
        } else {
            Type genericComponent = component;
            for (int i = 0; i < length; i++) {
                Array.set(array, i, readValue(component, genericComponent, in, depth + 1, ctx));
            }
        }
        return array;
    }

    private static Object readPrimitive(Class<?> component, ByteReader in) {
        if (component == boolean.class) return in.readU8() != 0;
        if (component == byte.class) return in.readByte();
        if (component == char.class) return (char) in.readShort();
        if (component == short.class) return in.readShort();
        if (component == int.class) return in.readInt();
        if (component == long.class) return in.readLong();
        if (component == float.class) return in.readFloat();
        if (component == double.class) return in.readDouble();
        throw new GameException(SOURCE + ": unsupported primitive array " + component.getName());
    }

    private static Object readCollection(Class<?> expected, Type generic, ByteReader in,
                                         int depth, ReadContext ctx) {
        long count = in.readVarint();
        if (count > IoLimits.maxElements) throw new GameException(SOURCE + ": collection too large");
        Collection<Object> out = newCollection(expected);
        Type elementType = generic instanceof ParameterizedType p && p.getActualTypeArguments().length == 1
                ? p.getActualTypeArguments()[0] : Object.class;
        for (long i = 0; i < count; i++) {
            out.add(readValue(rawClass(elementType), elementType, in, depth + 1, ctx));
        }
        return out;
    }

    private static Object readMap(Type generic, ByteReader in, int depth, ReadContext ctx) {
        long count = in.readVarint();
        if (count > IoLimits.maxElements) throw new GameException(SOURCE + ": map too large");
        Map<Object, Object> out = new LinkedHashMap<>();
        Type kt = Object.class, vt = Object.class;
        if (generic instanceof ParameterizedType p && p.getActualTypeArguments().length == 2) {
            kt = p.getActualTypeArguments()[0];
            vt = p.getActualTypeArguments()[1];
        }
        for (long i = 0; i < count; i++) {
            Object key = readValue(rawClass(kt), kt, in, depth + 1, ctx);
            Object value = readValue(rawClass(vt), vt, in, depth + 1, ctx);
            out.put(key, value);
        }
        return out;
    }

    private static void skipValue(int tag, ByteReader in, int depth) {
        checkDepth(depth);
        switch (tag) {
            case TAG_NULL -> { }
            case TAG_BOOLEAN, TAG_BYTE -> in.readU8();
            case TAG_SHORT, TAG_CHAR -> in.readShort();
            case TAG_INT, TAG_FLOAT -> in.readInt();
            case TAG_LONG, TAG_DOUBLE -> in.readLong();
            case TAG_STRING, TAG_BIGINT, TAG_BIGDEC, TAG_ENUM, TAG_CLASSREF -> in.readString();
            case TAG_CUSTOM -> {
                String name = in.readString();
                throw new GameException(SOURCE + ": cannot skip payload of custom codec '" + name
                        + "' in an unknown field; give the field a stable id and keep its codec");
            }
            case TAG_ARRAY -> {
                int code = in.readU8();
                long length = in.readVarint();
                if (length > IoLimits.maxElements) throw new GameException(SOURCE + ": array too large to skip");
                if (code != AC_OBJECT) {
                    long bytes = length * primitiveSize(code);
                    if (bytes > in.remaining()) throw new GameException(SOURCE + ": truncated primitive array");
                    in.skip((int) bytes);
                } else {
                    for (long i = 0; i < length; i++) skipValue(in.readU8(), in, depth + 1);
                }
            }
            case TAG_LIST -> {
                long count = in.readVarint();
                if (count > IoLimits.maxElements) throw new GameException(SOURCE + ": list too large to skip");
                for (long i = 0; i < count; i++) skipValue(in.readU8(), in, depth + 1);
            }
            case TAG_MAP -> {
                long count = in.readVarint();
                if (count > IoLimits.maxElements) throw new GameException(SOURCE + ": map too large to skip");
                for (long i = 0; i < count; i++) {
                    skipValue(in.readU8(), in, depth + 1);
                    skipValue(in.readU8(), in, depth + 1);
                }
            }
            case TAG_OBJECT -> {
                long fields = in.readVarint();
                if (fields > IoLimits.maxElements) throw new GameException(SOURCE + ": object too large to skip");
                for (long i = 0; i < fields; i++) {
                    in.readVarint();
                    skipValue(in.readU8(), in, depth + 1);
                }
            }
            default -> throw new GameException(SOURCE + ": unknown type tag " + tag + " while skipping");
        }
    }

    private static int primitiveSize(int code) {
        return switch (code) {
            case AC_BOOLEAN, AC_BYTE -> 1;
            case AC_CHAR, AC_SHORT -> 2;
            case AC_INT, AC_FLOAT -> 4;
            case AC_LONG, AC_DOUBLE -> 8;
            default -> throw new GameException(SOURCE + ": invalid array component code " + code);
        };
    }

    // ------------------------------------------------------------------ object schema

    private record FieldEntry(int id, Field field, Type generic) { }

    private static final class Schema {
        final FieldEntry[] entries;
        final Map<Integer, FieldEntry> byId;
        final boolean record;
        final Constructor<?> constructor;
        final int[] componentOrder;

        Schema(FieldEntry[] entries, boolean record, Constructor<?> constructor, int[] componentOrder) {
            this.entries = entries;
            this.byId = new HashMap<>();
            for (FieldEntry e : entries) {
                if (byId.put(e.id(), e) != null) {
                    throw new GameException("Serializer: duplicate field id " + e.id() + " in "
                            + e.field().getDeclaringClass().getName());
                }
            }
            this.record = record;
            this.constructor = constructor;
            this.componentOrder = componentOrder;
        }
    }

    private static Schema schema(Class<?> type) {
        return SCHEMAS.computeIfAbsent(type, Serializer::buildSchema);
    }

    private static Schema buildSchema(Class<?> type) {
        List<Field> fields = new ArrayList<>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                int mods = f.getModifiers();
                if (Modifier.isStatic(mods) || Modifier.isTransient(mods) || f.isSynthetic()) continue;
                if (!f.trySetAccessible()) continue;
                fields.add(f);
            }
        }
        List<FieldEntry> entries = new ArrayList<>();
        Set<Integer> used = new LinkedHashSet<>();
        List<Field> unnumbered = new ArrayList<>();
        for (Field f : fields) {
            FieldId id = f.getAnnotation(FieldId.class);
            if (id != null) {
                if (id.value() <= 0) throw new GameException("Serializer: field id must be positive for " + f.getName());
                if (!used.add(id.value())) {
                    throw new GameException("Serializer: duplicate field id " + id.value() + " in " + type.getName());
                }
                entries.add(new FieldEntry(id.value(), f, f.getGenericType()));
            } else unnumbered.add(f);
        }
        int next = 1;
        for (Field f : unnumbered) {
            while (used.contains(next)) next++;
            used.add(next);
            entries.add(new FieldEntry(next++, f, f.getGenericType()));
        }
        entries.sort(java.util.Comparator.comparingInt(FieldEntry::id));

        boolean isRecord = type.isRecord();
        Constructor<?> ctor = null;
        int[] componentOrder = null;
        if (isRecord) {
            RecordComponent[] components = type.getRecordComponents();
            if (fields.size() != components.length) {
                throw new GameException("Serializer: not all record components of " + type.getName()
                        + " are accessible");
            }
            componentOrder = new int[components.length];
            Class<?>[] params = new Class<?>[components.length];
            Map<String, Integer> index = new HashMap<>();
            for (int i = 0; i < components.length; i++) {
                index.put(components[i].getName(), i);
                params[i] = components[i].getType();
            }
            for (int i = 0; i < entries.size(); i++) {
                Integer at = index.get(entries.get(i).field().getName());
                if (at == null) throw new GameException("Serializer: record component missing for " + entries.get(i).field());
                componentOrder[i] = at;
            }
            try {
                ctor = type.getDeclaredConstructor(params);
                if (!ctor.trySetAccessible()) throw new InaccessibleObjectException(ctor.toString());
            } catch (ReflectiveOperationException | InaccessibleObjectException e) {
                throw new GameException("Serializer: no accessible canonical constructor for " + type.getName(), e);
            }
        } else {
            try {
                ctor = type.getDeclaredConstructor();
                if (!ctor.trySetAccessible()) throw new InaccessibleObjectException(ctor.toString());
            } catch (NoSuchMethodException | InaccessibleObjectException e) {
                throw new GameException("Serializer: " + type.getName()
                        + " needs an accessible no-arg constructor for automatic deserialization", e);
            }
        }
        return new Schema(entries.toArray(new FieldEntry[0]), isRecord, ctor, componentOrder);
    }

    private static void writeObject(Object value, Class<?> runtime, ByteWriter out,
                                    int depth, WriteContext ctx) {
        Schema schema = schema(runtime);
        try {
            out.writeVarint(schema.entries.length);
            for (FieldEntry entry : schema.entries) {
                out.writeVarint(entry.id());
                Object fieldValue;
                try { fieldValue = entry.field().get(value); }
                catch (IllegalAccessException e) {
                    throw new GameException("Serializer: cannot read " + runtime.getName() + "."
                            + entry.field().getName(), e);
                }
                writeValue(fieldValue, entry.field().getType(), entry.generic(), out, depth + 1, ctx);
            }
        } finally {
            ctx.active.remove(value);
        }
    }

    private static Object readObject(Class<?> type, ByteReader in, int depth, ReadContext ctx) {
        Schema schema = schema(type);
        long count = in.readVarint();
        if (count > IoLimits.maxElements) throw new GameException(SOURCE + ": too many fields for " + type.getName());
        Map<Integer, Object> values = new HashMap<>();
        for (long i = 0; i < count; i++) {
            long id = in.readVarint();
            if (id < 0 || id > Integer.MAX_VALUE) {
                throw new GameException(SOURCE + ": invalid field id " + id + " for " + type.getName());
            }
            int tag = in.readU8();
            FieldEntry entry = schema.byId.get((int) id);
            if (entry == null) {
                skipValue(tag, in, depth + 1);
                continue;
            }
            values.put((int) id, readValue(entry.field().getType(), entry.generic(), in, depth + 1, ctx));
        }
        try {
            if (schema.record) {
                Object[] args = new Object[schema.componentOrder.length];
                for (int i = 0; i < schema.entries.length; i++) {
                    args[schema.componentOrder[i]] = values.get(schema.entries[i].id());
                }
                return schema.constructor.newInstance(args);
            }
            Object instance = schema.constructor.newInstance();
            for (FieldEntry entry : schema.entries) {
                if (values.containsKey(entry.id())) entry.field().set(instance, values.get(entry.id()));
            }
            return instance;
        } catch (ReflectiveOperationException | IllegalArgumentException e) {
            throw new GameException(SOURCE + ": cannot construct " + type.getName(), e);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static boolean isStructured(Class<?> type) {
        return !type.isPrimitive() && !Number.class.isAssignableFrom(type)
                && type != Boolean.class && type != Character.class && type != String.class;
    }

    private static String allowedName(Class<?> type, Class<?> root) {
        if (BY_NAME.containsKey(type.getName())) return type.getName();
        if (root != null && root == type) return type.getName();
        if (SAFE.containsKey(type.getName())) return type.getName();
        return null;
    }

    private static Class<?> resolveClass(String name, Class<?> root) {
        if (name == null || name.isEmpty()) throw new GameException(SOURCE + ": empty class name in stream");
        if (root != null && name.equals(root.getName())) return root;
        Class<?> registered = BY_NAME.get(name);
        if (registered != null) return registered;
        Class<?> safeClass = SAFE.get(name);
        if (safeClass != null) return safeClass;
        throw new GameException(SOURCE + ": class '" + name
                + "' is not registered; refusing to instantiate data-supplied class names");
    }

    private static Collection<Object> newCollection(Class<?> type) {
        if (!type.isInterface() && !Modifier.isAbstract(type.getModifiers())) {
            try {
                @SuppressWarnings("unchecked")
                Collection<Object> value = (Collection<Object>) type.getDeclaredConstructor().newInstance();
                return value;
            } catch (ReflectiveOperationException e) {
                throw new GameException(SOURCE + ": cannot create " + type.getName(), e);
            }
        }
        if (Set.class.isAssignableFrom(type)) return new LinkedHashSet<>();
        return new ArrayList<>();
    }

    private static Class<?> rawClass(Type type) {
        if (type instanceof Class<?> c) return c;
        if (type instanceof ParameterizedType p && p.getRawType() instanceof Class<?> c) return c;
        return Object.class;
    }

    private static Class<?> box(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == boolean.class) return Boolean.class;
        if (type == byte.class) return Byte.class;
        if (type == short.class) return Short.class;
        if (type == float.class) return Float.class;
        if (type == double.class) return Double.class;
        if (type == char.class) return Character.class;
        return type;
    }

    private static int componentCode(Class<?> component) {
        if (component == boolean.class) return AC_BOOLEAN;
        if (component == byte.class) return AC_BYTE;
        if (component == char.class) return AC_CHAR;
        if (component == short.class) return AC_SHORT;
        if (component == int.class) return AC_INT;
        if (component == long.class) return AC_LONG;
        if (component == float.class) return AC_FLOAT;
        if (component == double.class) return AC_DOUBLE;
        return AC_OBJECT;
    }

    private static Map<String, Class<?>> safeClasses() {
        Map<String, Class<?>> map = new HashMap<>();
        for (Class<?> c : new Class<?>[]{String.class, Boolean.class, Byte.class, Short.class, Integer.class,
                Long.class, Float.class, Double.class, Character.class, BigInteger.class, BigDecimal.class,
                ArrayList.class, LinkedList.class, HashSet.class, LinkedHashSet.class, HashMap.class,
                LinkedHashMap.class, Object.class}) {
            map.put(c.getName(), c);
        }
        return Collections.unmodifiableMap(map);
    }
}
