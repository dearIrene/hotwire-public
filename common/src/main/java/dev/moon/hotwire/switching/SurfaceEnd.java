package dev.moon.hotwire.switching;

import org.jspecify.annotations.Nullable;

public final class SurfaceEnd {
    private SurfaceEnd() {
    }

    public interface Surface {
        boolean isTaken();

        boolean copyDrawn();

        void copyBlank();

        void submit();

        void show();
    }

    public static void end(Surface surface) {
        RuntimeException refused = surface.isTaken() ? copy(surface) : null;
        try {
            surface.submit();
        } catch (IllegalStateException closed) {
            if (!String.valueOf(closed.getMessage()).contains("closed Submission")) {
                throw closed;
            }
        } finally {
            if (surface.isTaken()) {
                show(surface, refused);
            }
        }
    }

    private static @Nullable RuntimeException copy(Surface surface) {
        try {
            if (surface.copyDrawn()) {
                return null;
            }
        } catch (RuntimeException e) {
        }
        try {
            surface.copyBlank();
            return null;
        } catch (RuntimeException e) {
            return e;
        }
    }

    private static void show(Surface surface, @Nullable RuntimeException refused) {
        try {
            surface.show();
        } catch (RuntimeException e) {
            if (refused != null) {
                e.addSuppressed(refused);
            }
            throw e;
        }
    }
}
