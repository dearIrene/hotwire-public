package dev.moon.hotwire.add;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.security.CodeSource;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

final class MissingMember {
    private static final Pattern FIELD = Pattern.compile("Class (\\S+) does not have member field '\\S+ (\\S+)'");
    private static final Pattern METHOD = Pattern.compile("'\\S+ ([^\\s(]+)\\.([^.\\s(]+)\\(.*\\)'");

    private static final Pattern GAME_MEMBER = Pattern.compile("(?:field|method|comp)_[0-9]+");

    private MissingMember() {
    }

    static boolean isFailingAtLaunchToo(@Nullable Throwable cause, ClassLoader loader, Predicate<String> patched) {
        for (Throwable at = cause; at != null; at = at.getCause()) {
            boolean field = at instanceof NoSuchFieldError;
            if ((field || at instanceof NoSuchMethodError) && at.getMessage() != null) {
                Matcher named = (field ? FIELD : METHOD).matcher(at.getMessage());
                return named.find() && isMissingFromAll(named.group(1), named.group(2), field, loader,
                        GAME_MEMBER.matcher(named.group(2)).matches() ? type -> false : patched);
            }
        }
        return false;
    }

    static @Nullable RunningClass findRunning(@Nullable Throwable cause, ClassLoader loader) {
        for (Throwable at = cause; at != null; at = at.getCause()) {
            boolean field = at instanceof NoSuchFieldError;
            if (!(field || at instanceof NoSuchMethodError) || at.getMessage() == null) {
                continue;
            }
            Matcher named = (field ? FIELD : METHOD).matcher(at.getMessage());
            if (!named.find()) {
                return null;
            }
            try {
                Class<?> type = Class.forName(named.group(1), false, loader);
                CodeSource from = type.getProtectionDomain().getCodeSource();
                String path = from == null || from.getLocation() == null ? "" : from.getLocation().getPath();
                String file = path.replaceAll("/+$", "");
                file = file.substring(file.lastIndexOf('/') + 1);
                return file.isEmpty() ? null : new RunningClass(type.getName(), file);
            } catch (ClassNotFoundException | LinkageError | SecurityException e) {
                return null;
            }
        }
        return null;
    }

    record RunningClass(String type, String file) {
    }

    private static boolean isMissingFromAll(String owner, String member, boolean field, ClassLoader loader,
            Predicate<String> patched) {
        try {
            Deque<Class<?>> left = new ArrayDeque<>();
            left.add(Class.forName(owner, false, loader));
            Set<Class<?>> seen = new HashSet<>();
            while (!left.isEmpty()) {
                Class<?> type = left.poll();
                if (!seen.add(type)) {
                    continue;
                }
                if (patched.test(type.getName().replace('.', '/')) || has(type, member, field)) {
                    return false;
                }
                if (type.getSuperclass() != null) {
                    left.add(type.getSuperclass());
                }
                left.addAll(Set.of(type.getInterfaces()));
            }
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    private static boolean has(Class<?> type, String member, boolean field) {
        if (field) {
            for (Field declared : type.getDeclaredFields()) {
                if (declared.getName().equals(member)) {
                    return true;
                }
            }
            return false;
        }
        for (Method declared : type.getDeclaredMethods()) {
            if (declared.getName().equals(member)) {
                return true;
            }
        }
        return "<init>".equals(member);
    }
}
