package hotswap.attach;

import com.sun.tools.attach.VirtualMachine;

/**
 * Tiny helper program. The Forge mod starts it as a separate Java process, because a Java
 * process is not allowed to attach to itself. It attaches to the game (its parent), loads the
 * agent into it, prints OK and exits.
 *
 * Usage: java -cp hotswap-agent.jar hotswap.attach.Attacher &lt;game pid&gt; &lt;agent jar&gt; &lt;agent options&gt;
 *
 * Needs a Java that includes the jdk.attach module. Exit code 0 means the agent was loaded.
 */
public final class Attacher {

    private Attacher() {
    }

    public static void main(String[] args) {
        if (args.length < 3) {
            System.out.println("FAIL: expected <pid> <agent jar> <agent options>");
            System.exit(2);
        }
        VirtualMachine vm = null;
        try {
            vm = VirtualMachine.attach(args[0]);
            vm.loadAgent(args[1], args[2]);
            System.out.println("OK");
        } catch (Throwable t) {
            System.out.println("FAIL: " + t);
            System.exit(1);
        } finally {
            if (vm != null) {
                try {
                    vm.detach();
                } catch (Throwable ignored) {
                    // Nothing useful to do.
                }
            }
        }
    }
}
