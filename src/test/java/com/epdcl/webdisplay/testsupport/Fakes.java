package com.epdcl.webdisplay.testsupport;

import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * Small hand-written test doubles (no Spring context, no database, no Mockito):
 * in-memory Spring Data repositories and servlet request / response / session.
 */
public final class Fakes {

    private Fakes() { }

    // ------------------------------------------------------------------ repositories

    /** In-memory table for one entity type; ids are assigned on first save like IDENTITY columns. */
    public static final class Table<T> {
        public final Map<Object, T> rows = new LinkedHashMap<>();
        private final AtomicLong sequence = new AtomicLong();
        private final Map<String, Function<Object[], Object>> custom = new HashMap<>();

        /** Registers a handler for a repository method that is not a CRUD basic (derived queries etc.). */
        public Table<T> on(String methodName, Function<Object[], Object> handler) {
            custom.put(methodName, handler);
            return this;
        }

        public List<T> all() {
            return new ArrayList<>(rows.values());
        }

        @SuppressWarnings("unchecked")
        public T save(T entity) {
            try {
                Field idField = idField(entity.getClass());
                Object id = idField.get(entity);
                if (id == null) {
                    if (idField.getType() == Long.class) {
                        id = sequence.incrementAndGet();
                        idField.set(entity, id);
                    } else {
                        throw new IllegalStateException("No id on " + entity);
                    }
                }
                if (!rows.containsKey(id)) {
                    for (Method m : entity.getClass().getDeclaredMethods()) {
                        if (m.isAnnotationPresent(PrePersist.class)) {
                            m.setAccessible(true);
                            m.invoke(entity);
                        }
                    }
                }
                rows.put(id, entity);
                return entity;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        static Field idField(Class<?> type) {
            for (Class<?> c = type; c != null; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (f.isAnnotationPresent(Id.class)) {
                        f.setAccessible(true);
                        return f;
                    }
                }
            }
            throw new IllegalStateException("No @Id on " + type);
        }

        Object idOf(Object entity) {
            try {
                return idField(entity.getClass()).get(entity);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** Creates a repository proxy backed by the given table. */
    @SuppressWarnings("unchecked")
    public static <R, T> R repository(Class<R> type, Table<T> table) {
        return (R) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            String name = method.getName();
            Function<Object[], Object> handler = table.custom.get(name);
            if (handler != null) {
                return handler.apply(args == null ? new Object[0] : args);
            }
            switch (name) {
                case "save":
                case "saveAndFlush":
                    return table.save((T) args[0]);
                case "findById":
                    return Optional.ofNullable(table.rows.get(args[0]));
                case "existsById":
                    return table.rows.containsKey(args[0]);
                case "findAll":
                    return table.all();
                case "count":
                    return (long) table.rows.size();
                case "delete":
                    table.rows.remove(table.idOf(args[0]));
                    return null;
                case "deleteById":
                    table.rows.remove(args[0]);
                    return null;
                case "flush":
                    return null;
                case "toString":
                    return "Fake" + type.getSimpleName();
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                default:
                    throw new UnsupportedOperationException(type.getSimpleName() + "." + name + " is not faked");
            }
        });
    }

    /** Proxy for any interface where only some methods matter; others return defaults. */
    @SuppressWarnings("unchecked")
    public static <I> I stub(Class<I> type, Map<String, Function<Object[], Object>> methods) {
        return (I) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            Function<Object[], Object> f = methods.get(method.getName());
            if (f != null) return f.apply(args == null ? new Object[0] : args);
            if (method.getName().equals("toString")) return "Stub" + type.getSimpleName();
            if (method.getName().equals("hashCode")) return System.identityHashCode(proxy);
            if (method.getName().equals("equals")) return proxy == args[0];
            return defaultValue(method.getReturnType());
        });
    }

    static Object defaultValue(Class<?> t) {
        if (!t.isPrimitive()) return null;
        if (t == boolean.class) return false;
        if (t == long.class) return 0L;
        if (t == int.class) return 0;
        if (t == double.class) return 0d;
        return null;
    }

    // ------------------------------------------------------------------ servlet

    public static HttpSession session() {
        Map<String, Object> attributes = new HashMap<>();
        boolean[] invalid = {false};
        return stub(HttpSession.class, Map.of(
                "getAttribute", a -> attributes.get((String) a[0]),
                "setAttribute", a -> attributes.put((String) a[0], a[1]),
                "removeAttribute", a -> attributes.remove((String) a[0]),
                "getId", a -> "session-" + System.identityHashCode(attributes),
                "invalidate", a -> {
                    invalid[0] = true;
                    attributes.clear();
                    return null;
                }));
    }

    /** A request; params and headers may be empty maps. */
    public static HttpServletRequest request(String method, String path, String ip, HttpSession session,
                                             Map<String, String> params, Map<String, String> headers) {
        Map<String, Function<Object[], Object>> m = new HashMap<>();
        m.put("getMethod", a -> method);
        m.put("getServletPath", a -> path);
        m.put("getRequestURI", a -> path);
        m.put("getContextPath", a -> "");
        m.put("getRemoteAddr", a -> ip);
        m.put("getDispatcherType", a -> DispatcherType.REQUEST);
        m.put("getSession", a -> a.length == 0 || Boolean.TRUE.equals(a[0]) ? session : session);
        m.put("getParameter", a -> params.get((String) a[0]));
        m.put("getHeader", a -> headers.get((String) a[0]));
        m.put("changeSessionId", a -> "changed");
        return stub(HttpServletRequest.class, m);
    }

    /** Response that records what the code did with it. */
    public static final class Response {
        public int status = 200;
        public String redirect;
        public String contentType;
        public final Map<String, String> headers = new HashMap<>();
        public final StringWriter body = new StringWriter();
        public final HttpServletResponse proxy;

        public Response() {
            PrintWriter writer = new PrintWriter(body, true);
            Map<String, Function<Object[], Object>> m = new HashMap<>();
            m.put("setStatus", a -> { status = (Integer) a[0]; return null; });
            m.put("getStatus", a -> status);
            m.put("setHeader", a -> { headers.put((String) a[0], (String) a[1]); return null; });
            m.put("addHeader", a -> { headers.put((String) a[0], (String) a[1]); return null; });
            m.put("setDateHeader", a -> null);
            m.put("setContentType", a -> { contentType = (String) a[0]; return null; });
            m.put("getWriter", a -> writer);
            m.put("sendRedirect", a -> { redirect = (String) a[0]; status = 302; return null; });
            m.put("isCommitted", a -> false);
            proxy = stub(HttpServletResponse.class, m);
        }
    }
}
