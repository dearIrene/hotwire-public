package dev.moon.hotwire.fabric.version;

import java.util.List;
//? if <26.4 {
import java.util.stream.Collectors;
import oshi.SystemInfo;
import oshi.hardware.GraphicsCard;
import oshi.hardware.HardwareAbstractionLayer;
//?}

public final class HardwareNames {
    private HardwareNames() {
    }

    public static List<String> find() {
        //? if <26.4 {
        try {
            HardwareAbstractionLayer hardware = new SystemInfo().getHardware();

            String cpu = hardware.getProcessor().toString().lines().findFirst().orElse("unknown").strip();
            List<GraphicsCard> cards = hardware.getGraphicsCards();
            String gpu = cards.isEmpty() ? "unknown"
                    : cards.stream().map(card -> card.getName().strip()).collect(Collectors.joining(", "));
            return List.of(cpu, gpu);
        } catch (RuntimeException | LinkageError e) {
            return List.of();
        }
        //?} else {
        /*return List.of();
        *///?}
    }
}
