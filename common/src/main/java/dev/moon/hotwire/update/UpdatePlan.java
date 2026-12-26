package dev.moon.hotwire.update;

import dev.moon.hotwire.update.JarDiff.ShapeChange;
import java.util.List;
import java.util.Set;

public record UpdatePlan(String modId, String runningVersion, String incomingVersion, UpdateTier tier,
        List<ClassAction> actions, List<UpdateNotice> notices, List<UpdateBlocker> blockers) {
    public UpdatePlan {
        actions = List.copyOf(actions);
        notices = List.copyOf(notices);
        blockers = List.copyOf(blockers);
        UpdateTier forced = UpdateTier.IN_PLACE;
        for (UpdateBlocker blocker : blockers) {
            forced = forced.raiseTo(blocker.getTier());
        }
        if (forced != tier) {
            throw new IllegalArgumentException("The update of " + modId + " is planned " + tier + " but its blockers "
                    + "force " + forced);
        }
    }

    public record ClassAction(String className, Kind kind) {
        public enum Kind {
            REDEFINE,

            SPLIT,

            NEEDS_RESTART,

            SERVE,

            DEFINE,

            LEAVE_AS_IS,

            DROP
        }
    }

    public enum UpdateTier {
        IN_PLACE,
        RESTART_MOD,
        NEXT_START;

        UpdateTier raiseTo(UpdateTier other) {
            return this.compareTo(other) >= 0 ? this : other;
        }
    }

    public sealed interface UpdateNotice {
        record ResourcesChanged(List<String> paths) implements UpdateNotice {
            public ResourcesChanged {
                paths = List.copyOf(paths);
            }
        }

        record PatchedClass(String className, Set<String> mods) implements UpdateNotice {
            public PatchedClass {
                mods = Set.copyOf(mods);
            }
        }

        record UpdatedWhileOff() implements UpdateNotice {
        }

        record ChangedBefore(boolean updated) implements UpdateNotice {
        }

        record EntrypointRuns(String key, String value) implements UpdateNotice {
        }

        record ConstructorChains(List<String> lines) implements UpdateNotice {
            public ConstructorChains {
                lines = List.copyOf(lines);
            }
        }

        record ListsRefilled(List<String> makers) implements UpdateNotice {
            public ListsRefilled {
                makers = List.copyOf(makers);
            }
        }

        record AbstractsGained(List<String> methods) implements UpdateNotice {
            public AbstractsGained {
                methods = List.copyOf(methods);
            }
        }

        record AccessOpens(List<String> lines) implements UpdateNotice {
            public AccessOpens {
                lines = List.copyOf(lines);
            }
        }

        record SetupCarried(List<String> classes) implements UpdateNotice {
            public SetupCarried {
                classes = List.copyOf(classes);
            }
        }

        record WidenerOpens() implements UpdateNotice {
        }

        record OwnParents(List<String> lines) implements UpdateNotice {
            public OwnParents {
                lines = List.copyOf(lines);
            }
        }
    }

    public sealed interface UpdateBlocker {
        default UpdateTier getTier() {
            return switch (this) {
                case ShapeNotCarried s -> UpdateTier.RESTART_MOD;
                case PatchedByRunningMod p -> UpdateTier.RESTART_MOD;
                case MixinConfigChanged m -> UpdateTier.RESTART_MOD;
                case EntrypointAdded e -> UpdateTier.RESTART_MOD;
                case ComponentAdded c -> UpdateTier.NEXT_START;
                case KindAdded k -> UpdateTier.NEXT_START;
                case NestedJarChanged n -> UpdateTier.RESTART_MOD;
                case AccessWidenerChanged a -> UpdateTier.NEXT_START;
                case NativeLibraryChanged n -> UpdateTier.NEXT_START;
                case BoundByDependents b -> UpdateTier.NEXT_START;
                case Downgrade d -> UpdateTier.NEXT_START;
                case DependencyUnmet u -> UpdateTier.NEXT_START;
                case DependencyQueued q -> UpdateTier.NEXT_START;
                case IdChanged i -> UpdateTier.NEXT_START;
                case ModIsOff o -> UpdateTier.NEXT_START;
                case NotLoaded o -> UpdateTier.NEXT_START;
                case AddedThisSession t -> UpdateTier.NEXT_START;
                case UpdatedEarlierThisSession w -> UpdateTier.NEXT_START;
                case NeverSwitched n -> UpdateTier.NEXT_START;
                case UsedByOthers p -> UpdateTier.NEXT_START;
                case LiveUpdatesOff l -> UpdateTier.NEXT_START;
            };
        }

        record ShapeNotCarried(String className, Set<ShapeChange> parts) implements UpdateBlocker {
            public ShapeNotCarried {
                parts = Set.copyOf(parts);
            }
        }

        record PatchedByRunningMod(String className, Set<String> mods) implements UpdateBlocker {
            public PatchedByRunningMod {
                mods = Set.copyOf(mods);
            }
        }

        record MixinConfigChanged(String config) implements UpdateBlocker {
        }

        record ComponentAdded(String component) implements UpdateBlocker {
        }

        record KindAdded(String kind) implements UpdateBlocker {
        }

        record EntrypointAdded(String key, String value, boolean replaces) implements UpdateBlocker {
        }

        record NestedJarChanged(String path) implements UpdateBlocker {
        }

        record AccessWidenerChanged() implements UpdateBlocker {
        }

        record LiveUpdatesOff() implements UpdateBlocker {
        }

        record NativeLibraryChanged(String path) implements UpdateBlocker {
        }

        record BoundByDependents(Set<String> mods) implements UpdateBlocker {
            public BoundByDependents {
                mods = Set.copyOf(mods);
            }
        }

        record Downgrade(String running, String incoming) implements UpdateBlocker {
        }

        record DependencyUnmet(String mod, List<String> ranges) implements UpdateBlocker {
            public DependencyUnmet {
                ranges = List.copyOf(ranges);
            }
        }

        record DependencyQueued(String mod, String version) implements UpdateBlocker {
        }

        record IdChanged(String from, String to) implements UpdateBlocker {
        }

        record ModIsOff() implements UpdateBlocker {
        }

        record NotLoaded() implements UpdateBlocker {
        }

        record AddedThisSession() implements UpdateBlocker {
        }

        record UpdatedEarlierThisSession() implements UpdateBlocker {
        }

        record NeverSwitched() implements UpdateBlocker {
        }

        record UsedByOthers() implements UpdateBlocker {
        }
    }
}
