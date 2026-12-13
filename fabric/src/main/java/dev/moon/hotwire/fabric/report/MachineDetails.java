package dev.moon.hotwire.fabric.report;

import com.sun.management.OperatingSystemMXBean;
import dev.moon.hotwire.engine.LoadedMods;
import dev.moon.hotwire.fabric.version.HardwareNames;
import dev.moon.hotwire.report.ReportDetails;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.launch.MixinBootstrap;

public final class MachineDetails implements ReportDetails {
    private static final long MIB = 1024L * 1024L;

    @Override
    public String getMixinVersion() {
        return MixinBootstrap.VERSION;
    }

    @Override
    public String getPlayerName() {
        return Minecraft.getInstance().getUser().getName();
    }

    @Override
    public List<String> describeMachine() {
        List<String> out = new ArrayList<>();
        out.add("Hotwire: " + findVersionOf("hotwire"));
        out.add("Minecraft: " + findVersionOf("minecraft"));
        out.add("Fabric Loader: " + findVersionOf("fabricloader"));
        out.add("Java: " + System.getProperty("java.version") + ", " + System.getProperty("java.vendor"));
        out.add("OS: " + System.getProperty("os.name") + " (" + System.getProperty("os.arch") + ") version "
                + System.getProperty("os.version"));
        List<String> hardware = HardwareNames.find();
        String cpu = hardware.isEmpty() ? "unknown" : hardware.get(0);
        String gpu = hardware.isEmpty() ? "unknown" : hardware.get(1);
        out.add("CPU: " + cpu + " (" + Runtime.getRuntime().availableProcessors() + " threads)");
        out.add("GPUs: " + gpu);
        long machine = ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean bean
                ? bean.getTotalMemorySize() / MIB : 0;
        out.add("Memory: " + Runtime.getRuntime().maxMemory() / MIB + " MiB for the game"
                + (machine > 0 ? ", " + machine + " MiB in the machine" : "") + ", "
                + (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / MIB + " MiB in use now");

        out.add("JVM: " + System.getProperty("java.vm.name") + " " + System.getProperty("java.vm.version") + ", "
                + ManagementFactory.getGarbageCollectorMXBeans().stream().map(GarbageCollectorMXBean::getName)
                .collect(Collectors.joining(", ")));
        out.add("JVM switches: " + ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                .filter(argument -> argument.startsWith("-X")).collect(Collectors.joining(" ")));
        return out;
    }

    private static String findVersionOf(String id) {
        return LoadedMods.findVersion(id, "unknown");
    }
}
