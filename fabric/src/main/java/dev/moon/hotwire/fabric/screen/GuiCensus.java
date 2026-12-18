package dev.moon.hotwire.fabric.screen;

//? if >=26.2 {
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
//?}

public final class GuiCensus {
    private GuiCensus() {
    }

    //? if >=26.2 {
    public static String describe() {
        try {
            return read();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "";
        }
    }

    public static String read() throws ReflectiveOperationException {
        GuiRenderer gui = (GuiRenderer) find(GameRenderer.class, GuiRenderer.class)
                .get(Minecraft.getInstance().gameRenderer);
        GuiRenderState state = (GuiRenderState) find(GuiRenderer.class, GuiRenderState.class).get(gui);
        List<?> strata = (List<?>) find(GuiRenderState.class, List.class).get(state);
        int layers = 0;
        long elements = 0;
        int most = 0;
        for (Object stratum : List.copyOf(strata)) {
            for (Object node = stratum; node != null; node = findUp(node).get(node)) {
                layers++;
                int here = 0;
                for (Field field : node.getClass().getDeclaredFields()) {
                    if (List.class.isAssignableFrom(field.getType())) {
                        field.setAccessible(true);
                        if (field.get(node) instanceof List<?> list) {
                            here += list.size();
                        }
                    }
                }
                elements += here;
                most = Math.max(most, here);
            }
        }
        return "gui " + strata.size() + " strata " + layers + " layers " + elements + " elements, at most " + most
                + " in one";
    }

    private static Field find(Class<?> holder, Class<?> type) throws NoSuchFieldException {
        for (Field field : holder.getDeclaredFields()) {
            if (field.getType() == type && !Modifier.isStatic(field.getModifiers())) {
                field.setAccessible(true);
                return field;
            }
        }
        throw new NoSuchFieldException(holder.getName() + " has no " + type.getName());
    }

    private static Field findUp(Object node) throws NoSuchFieldException {
        for (Field field : node.getClass().getDeclaredFields()) {
            if (field.getType() == node.getClass() && !Modifier.isFinal(field.getModifiers())) {
                field.setAccessible(true);
                return field;
            }
        }
        throw new NoSuchFieldException(node.getClass().getName() + " has no layer above");
    }
    //?} else {
    /*public static String describe() {
        return "";
    }

    public static String read() throws ReflectiveOperationException {
        return "";
    }
    *///?}
}
