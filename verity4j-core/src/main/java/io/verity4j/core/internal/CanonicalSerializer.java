package io.verity4j.core.internal;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Array;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cross-JVM deterministic recursive canonical serializer for workflow states, transition arguments,
 * and graph fingerprinting. Never relies on {@code Set.of}/{@code Map.of} per-JVM randomized
 * iteration order, and caches reflected record component accessors per record type.
 */
public final class CanonicalSerializer {

    private static final ConcurrentHashMap<Class<?>, RecordField[]> RECORD_FIELD_CACHE =
            new ConcurrentHashMap<>();

    private record RecordField(String name, MethodHandle accessor) {}

    private CanonicalSerializer() {}

    public static String serialize(Object value) {
        StringBuilder sb = new StringBuilder();
        appendCanonical(value, sb);
        return sb.toString();
    }

    private static void appendCanonical(Object value, StringBuilder sb) {
        if (value == null) {
            sb.append("NULL");
            return;
        }
        if (value instanceof Boolean b) {
            sb.append("BOOL(").append(b).append(')');
            return;
        }
        if (value instanceof Integer i) {
            sb.append("INT(").append(i).append(')');
            return;
        }
        if (value instanceof Long l) {
            sb.append("LONG(").append(l).append(')');
            return;
        }
        if (value instanceof Short s) {
            sb.append("SHORT(").append(s).append(')');
            return;
        }
        if (value instanceof Byte b) {
            sb.append("BYTE(").append(b).append(')');
            return;
        }
        if (value instanceof Character c) {
            sb.append("CHAR(\"");
            appendEscaped(String.valueOf(c), sb);
            sb.append("\")");
            return;
        }
        if (value instanceof Float f) {
            sb.append("FLOAT(").append(f).append(')');
            return;
        }
        if (value instanceof Double d) {
            sb.append("DOUBLE(").append(d).append(')');
            return;
        }
        if (value instanceof String s) {
            sb.append("S\"");
            appendEscaped(s, sb);
            sb.append('"');
            return;
        }
        if (value instanceof Enum<?> e) {
            sb.append("E(").append(e.getDeclaringClass().getName()).append('#').append(e.name()).append(')');
            return;
        }
        if (value instanceof Class<?> c) {
            sb.append("C(").append(c.getName()).append(')');
            return;
        }
        if (value instanceof Optional<?> opt) {
            sb.append("OPT(");
            if (opt.isPresent()) {
                appendCanonical(opt.get(), sb);
            }
            sb.append(')');
            return;
        }

        Class<?> cls = value.getClass();
        if (cls.isRecord()) {
            sb.append("R:").append(cls.getName()).append('(');
            RecordField[] fields = getRecordFields(cls);
            for (int i = 0; i < fields.length; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                RecordField field = fields[i];
                sb.append(field.name()).append('=');
                Object fieldValue;
                try {
                    fieldValue = field.accessor().invokeExact(value);
                } catch (RuntimeException re) {
                    throw re;
                } catch (Error err) {
                    throw err;
                } catch (Throwable t) {
                    throw new IllegalStateException(
                            "Failed to canonically serialize record component '" + field.name() + "'", t);
                }
                appendCanonical(fieldValue, sb);
            }
            sb.append(')');
            return;
        }

        if (value instanceof Set<?> set) {
            List<String> elems = new ArrayList<>(set.size());
            for (Object elem : set) {
                elems.add(serialize(elem));
            }
            Collections.sort(elems);
            sb.append("SET{");
            for (int i = 0; i < elems.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(elems.get(i));
            }
            sb.append('}');
            return;
        }

        if (value instanceof List<?> list) {
            sb.append("LIST[");
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                appendCanonical(list.get(i), sb);
            }
            sb.append(']');
            return;
        }

        if (value instanceof Map<?, ?> map) {
            List<String> entries = new ArrayList<>(map.size());
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                entries.add(serialize(entry.getKey()) + "=>" + serialize(entry.getValue()));
            }
            Collections.sort(entries);
            sb.append("MAP{");
            for (int i = 0; i < entries.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(entries.get(i));
            }
            sb.append('}');
            return;
        }

        if (cls.isArray()) {
            int len = Array.getLength(value);
            sb.append("ARR:").append(cls.getComponentType().getName()).append('[');
            for (int i = 0; i < len; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                appendCanonical(Array.get(value, i), sb);
            }
            sb.append(']');
            return;
        }

        sb.append("OBJ:").append(cls.getName()).append("(\"");
        appendEscaped(String.valueOf(value), sb);
        sb.append("\")");
    }

    private static RecordField[] getRecordFields(Class<?> recordClass) {
        return RECORD_FIELD_CACHE.computeIfAbsent(recordClass, cls -> {
            RecordComponent[] components = cls.getRecordComponents();
            RecordField[] fields = new RecordField[components.length];
            for (int i = 0; i < components.length; i++) {
                MethodHandle accessor = SpecReflection.unreflectRecordAccessor(components[i].getAccessor());
                fields[i] = new RecordField(components[i].getName(), accessor);
            }
            return fields;
        });
    }

    private static void appendEscaped(String s, StringBuilder sb) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\0' -> sb.append("\\0");
                default -> sb.append(ch);
            }
        }
    }
}
