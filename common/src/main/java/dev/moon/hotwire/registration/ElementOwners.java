package dev.moon.hotwire.registration;

import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.engine.ModPolicy;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.SetupHandlerStatics;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.seam.Game;
import dev.moon.hotwire.update.LiveNames;
import java.lang.reflect.Member;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.fabricmc.loader.api.ModContainer;
import org.jspecify.annotations.Nullable;

final class ElementOwners {
    private final List<String> mods;
    private final Set<String> modSet;

    private final Map<String, String> standIns;

    private final Set<String> libraryOfSome;
    private final Set<Object> registered;

    private final IdentityHashMap<Object, String> out;

    private final ModNames names;

    private final Wrappers wrappers = new Wrappers();
    private final ReflectedOwners reflected;

    private final Map<String, Set<String>> librariesOf = new ConcurrentHashMap<>();

    private final IdentityHashMap<Class<?>, Boolean> canRecord = new IdentityHashMap<>();

    ElementOwners(List<String> mods, Set<Object> registered, IdentityHashMap<Object, String> out,
            ReflectedOwners reflected) {
        this.mods = List.copyOf(mods);
        this.modSet = Set.copyOf(mods);
        Map<String, String> standIns = new HashMap<>();
        mods.forEach(mod -> LiveNames.findOwnIds(mod).forEach(own -> standIns.putIfAbsent(own, mod)));
        this.standIns = Map.copyOf(standIns);
        Set<String> libraries = new HashSet<>();
        mods.forEach(mod -> libraries.addAll(this.findLibrariesOf(mod)));
        this.libraryOfSome = Set.copyOf(libraries);
        this.registered = registered;
        this.out = out;
        this.names = new ModNames(mods, LiveNames::findOwnIds);
        this.reflected = reflected;
        SetupHandlerStatics.lookUp();
    }

    private Set<String> findLibrariesOf(String mod) {
        return this.librariesOf.computeIfAbsent(mod, Tripwire::getLibrariesOf);
    }

    private @Nullable String findClaimed(@Nullable String mod) {
        return mod == null ? null : this.modSet.contains(mod) ? mod : this.standIns.get(mod);
    }

    boolean isRegistered(@Nullable Object value) {
        return value != null && this.registered.contains(value);
    }

    ModNames getNames() {
        return this.names;
    }

    Wrappers getWrappers() {
        return this.wrappers;
    }

    static boolean isGameObject(Object item) {
        Class<?> type = item.getClass();
        String name = type.getName();

        String mod = Owners.findModOf(type);
        return !type.isHidden() && !type.isRecord() && !Proxy.isProxyClass(type)
                && (mod == null || mod.equals("minecraft"))
                && GameNames.isGame(name);
    }

    @Nullable String findOwnerAmong(Object value) {
        String left = this.findOutOwner(value);
        if (left != null) {
            return left;
        }
        String own = this.findOwnOwner(value);
        if (own != null) {
            return own;
        }

        if (isGameObject(value)) {
            return null;
        }
        String named = this.reflected.findOwnerOf(value instanceof Class<?> type ? type : value.getClass());
        return this.findClaimed(named);
    }

    private @Nullable String findOutOwner(Object value) {
        if (this.out.isEmpty()) {
            return null;
        }
        String mod = this.out.get(value);
        if (mod == null && value.getClass().isRecord()) {
            try {
                for (FieldSlots.Slot part : Fields.getRecordParts(value.getClass())) {
                    Object inner = part.getType().isPrimitive() ? null : part.get(value);
                    mod = inner == null ? null : this.out.get(inner);
                    if (mod != null) {
                        break;
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                return null;
            }
        }
        return mod != null && this.modSet.contains(mod) ? mod : null;
    }

    @Nullable String findOwnOwner(Object value) {
        Class<?> type = value instanceof Class<?> named ? named : value.getClass();
        String mod = Owners.findModOf(type);
        if (this.findClaimed(mod) != null) {
            return this.findClaimed(mod);
        }

        String code = mod == null ? Owners.findCodeMod(type) : null;
        if (this.findClaimed(code) != null) {
            return this.findClaimed(code);
        }
        String lambda = type.isHidden() ? ValueOwners.findLambdaOwner(type) : null;
        return this.findClaimed(lambda);
    }

    @Nullable String findOwnerOf(Object item, boolean inSmall) {
        if (this.registered.contains(item)) {
            return null;
        }
        String left = this.findOutOwner(item);
        if (left != null) {
            return left;
        }
        String handed = this.findClaimed(SetupHandlerStatics.findOwner(item));
        if (handed != null) {
            return handed;
        }

        if (isGameObject(item)) {
            return null;
        }

        String madeBy = ValueOwners.isLambda(item) ? Owners.findModOrShipper(item.getClass().getNestHost())
                : null;
        if (madeBy != null && this.findClaimed(madeBy) == null && ModPolicy.isSwitchable(madeBy)
                && this.findClaimed(ValueOwners.findForwardedTo(item)) == null) {
            return inSmall ? this.findCapturedWrapperOf(item) : null;
        }
        String owner = this.findOwnerAmong(item);
        if (owner != null) {
            return owner;
        }

        if (Proxy.isProxyClass(item.getClass())) {
            String handler = this.findOwnerAmong(Proxy.getInvocationHandler(item));
            if (handler != null) {
                return handler;
            }
        }

        if (item instanceof Member member) {
            String declaring = this.findOwnerAmong(member.getDeclaringClass());
            if (declaring != null) {
                return declaring;
            }
        }

        String whole = !Fields.getRecordParts(item.getClass()).isEmpty() ? Wrappers.findWhollyOwner(item)
                : ValueOwners.isLambda(item) ? ValueOwners.findForwardedTo(item) : null;
        if (this.findClaimed(whole) != null) {
            return this.findClaimed(whole);
        }
        String registered = this.findRegisteredBy(item);
        if (registered != null) {
            return registered;
        }
        String wrapped = null;
        if (inSmall) {
            wrapped = this.isAskingCaptured ? this.wrappers.findNear(item, this.mods)
                    : this.wrappers.find(item, this.mods);
        }
        if (wrapped != null) {
            return wrapped;
        }

        String captured = inSmall && ValueOwners.isLambda(item) ? this.findCapturedWrapperOf(item) : null;
        if (captured != null) {
            return captured;
        }

        String nested = Owners.findNestedModOf(item.getClass());
        return nested != null && this.modSet.contains(nested) ? nested : null;
    }

    private boolean isAskingCaptured;

    private @Nullable String findOwnerOfCaptured(Object part) {
        this.isAskingCaptured = true;
        try {
            return this.findOwnerOf(part, true);
        } finally {
            this.isAskingCaptured = false;
        }
    }

    private @Nullable String findCapturedWrapperOf(Object lambda) {
        String owner = null;
        try {
            for (FieldSlots.Slot field : Fields.getReferenceFields(lambda.getClass(), false)) {
                Object part = field.get(lambda);
                if (part == null || ValueOwners.isPlain(part) || ValueOwners.isGame(part)) {
                    continue;
                }

                @SuppressWarnings("ReferenceEquality")
                boolean itself = part == lambda;
                String of = itself || this.isAskingCaptured || ValueOwners.isLambda(part) ? null
                        : this.findOwnerOfCaptured(part);
                if (of == null || (owner != null && !owner.equals(of))) {
                    return null;
                }
                owner = of;
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
        return owner;
    }

    void addRecordedCandidates(@Nullable Object item, List<String> found) {
        if (item == null) {
            return;
        }

        if (ValueOwners.isLambda(item)) {
            for (FieldSlots.Slot captured : Fields.getReferenceFields(item.getClass(), false)) {
                Object part = CollectionParts.read(captured, item);
                if (part != null && !ValueOwners.isLambda(part)) {
                    this.addRecordedCandidates(part, found);
                }
            }
            return;
        }
        String library = Owners.findModOf(item.getClass());
        boolean nested = library == null && Owners.findShippedBy(item.getClass()) != null;
        if (!nested && (library == null || !this.libraryOfSome.contains(library))) {
            return;
        }
        for (FieldSlots.Slot field : Fields.getReferenceFields(item.getClass(), false)) {
            Object inner = CollectionParts.read(field, item);
            addRecorded(found, inner);
            String named = nested ? null : this.findClaimedByName(inner);
            if (named != null) {
                found.add(named);
            }
            if (inner != null && ValueOwners.isLambda(inner)) {
                for (FieldSlots.Slot captured : Fields.getReferenceFields(inner.getClass(), false)) {
                    addRecorded(found, CollectionParts.read(captured, inner));
                }
            }
        }
    }

    private static void addRecorded(List<String> found, @Nullable Object value) {
        if (value == null || value instanceof CharSequence || value instanceof Number || value instanceof Boolean) {
            return;
        }

        if (value instanceof ModContainer container) {
            found.add(container.getMetadata().getId());
            return;
        }
        Class<?> type = value instanceof Member member ? member.getDeclaringClass()
                : value instanceof Class<?> named ? named : value.getClass();
        String mod = Owners.findModOf(type);
        mod = mod != null ? mod : Owners.findCodeMod(type);
        mod = mod != null ? mod : Owners.findNestedModOf(type);
        mod = mod != null || !type.isHidden() ? mod : ValueOwners.findLambdaOwner(type);
        if (mod != null) {
            found.add(mod);
        }
    }

    static boolean isRecordOfStaying(@Nullable Object key, @Nullable Object item, Predicate<String> off) {
        if (item == null) {
            return false;
        }
        String library = Owners.findModOf(item.getClass());
        if (library == null || !off.test(library)) {
            return false;
        }
        List<@Nullable Object> parts = new ArrayList<>();
        parts.add(key);
        Fields.getReferenceFields(item.getClass(), false).forEach(field -> parts.add(CollectionParts.read(field, item)));
        List<String> named = new ArrayList<>();
        for (Object part : parts) {
            if (part instanceof String id) {
                named.add(id);
            } else if (part instanceof Class<?> type) {
                String mod = Owners.findModOf(type);
                if (mod != null && !off.test(mod)) {
                    return true;
                }
            } else {
                addRecorded(named, part);
            }
        }
        return named.stream().anyMatch(mod -> !off.test(mod) && Tripwire.getLibrariesOf(mod).contains(library));
    }

    @Nullable String findRecordOfAnother(Object item) {
        return this.findRegisteredBy(item);
    }

    private @Nullable String findClaimedByName(@Nullable Object value) {
        return value instanceof String id ? this.findClaimed(id) : null;
    }

    boolean canRecordAnother(Class<?> type) {
        return this.canRecord.computeIfAbsent(type, any -> {
            String library = Owners.findModOf(type);
            boolean nested = library == null && Owners.findShippedBy(type) != null;
            return (nested || (library != null && this.libraryOfSome.contains(library)))
                    && !Fields.getReferenceFields(type, false).isEmpty();
        });
    }

    private @Nullable String findRegisteredBy(Object item) {
        String library = Owners.findModOf(item.getClass());
        boolean nested = library == null && Owners.findShippedBy(item.getClass()) != null;
        if (!nested && (library == null || !this.libraryOfSome.contains(library))) {
            return null;
        }

        String self = nested ? Owners.findNestedModOf(item.getClass()) : library;
        List<FieldSlots.Slot> fields = Fields.getReferenceFields(item.getClass(), false);
        for (int at = 0; at < fields.size(); at++) {
            FieldSlots.Slot field = fields.get(at);
            try {
                Object inner = field.get(item);
                String mod = inner == null ? null : this.findRecordedOwner(inner, nested);
                mod = mod != null || nested ? mod : this.findClaimedByName(inner);
                mod = mod != null && mod.equals(self) ? null : mod;
                if (mod == null && inner != null && ValueOwners.isLambda(inner)) {
                    for (FieldSlots.Slot captured : Fields.getReferenceFields(inner.getClass(), false)) {
                        Object value = captured.get(inner);
                        String of = mod != null || value == null ? null : this.findRecordedOwner(value, nested);
                        mod = of != null && !of.equals(self) ? of : mod;
                    }
                }

                if (mod != null && (nested
                        || (!mod.equals(library) && this.findLibrariesOf(mod).contains(library)))) {
                    return mod;
                }
            } catch (IllegalAccessException | RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    @Nullable String findOwnerOfEntry(@Nullable Object key, @Nullable Object element, boolean inSmall) {
        if (element != null && this.registered.contains(element)) {
            return null;
        }
        if (key != null && this.registered.contains(key)) {
            if (element == null) {
                return null;
            }

            String left = this.findOutOwner(element);
            if (left != null) {
                return left;
            }
            String handed = this.findClaimed(SetupHandlerStatics.findOwner(element));
            if (handed != null) {
                return handed;
            }
            String mod = this.findOwnerAmong(element);
            return mod != null && ElementTakes.findWrappedValue(element, mod) != null ? mod : null;
        }
        if (this.isStayingModsType(key)) {
            return element == null ? null : this.findOwnOwner(element);
        }
        String mod = key == null ? null : this.findOwnerAmong(key);
        if (mod == null && element != null) {
            mod = this.findOwnerOf(element, inSmall);
        }
        return mod != null ? mod : Wrappers.findNamed(key, element, this.names);
    }

    boolean isOut(Object value) {
        return this.out.containsKey(value);
    }

    boolean isAmong(String mod) {
        return this.modSet.contains(mod);
    }

    boolean isStayingModsType(@Nullable Object key) {
        String mod = key instanceof Class<?> type ? Owners.findModOf(type) : null;
        return mod != null && this.findClaimed(mod) == null;
    }

    @Nullable String findWholeOwnerOfSlot(Object item) {
        String whole = this.findOwnerAmong(item);
        if (whole == null && ValueOwners.isLambda(item)) {
            whole = Wrappers.findFirstAmong(ValueOwners.findForwardedToAll(item), this.mods);
        }
        return whole;
    }

    @Nullable String findOwnerOfSlot(Object item) {
        String whole = this.findWholeOwnerOfSlot(item);
        return whole != null ? whole : this.findPartsOwnerOfSlot(item);
    }

    private @Nullable String findRecordedOwner(Object value, boolean nested) {
        if (value instanceof ModContainer container) {
            String id = container.getMetadata().getId();
            return this.modSet.contains(id) ? id : null;
        }
        Class<?> type = value instanceof Member member ? member.getDeclaringClass() : null;
        String mod = this.findOwnOwner(type != null ? type : value);
        if (mod != null || !nested) {
            return mod;
        }
        String of = Owners.findNestedModOf(type != null ? type
                : value instanceof Class<?> named ? named : value.getClass());
        return of != null && this.modSet.contains(of) ? of : null;
    }

    @Nullable String findPartsOwnerOfSlot(Object item) {
        if (Fields.getRecordParts(item.getClass()).isEmpty()) {
            return null;
        }
        Object first = Wrappers.findFirstPart(item);
        if (first == null) {
            return null;
        }
        boolean any = first instanceof Class<?> || first.getClass().isHidden();
        String ofClass = any ? null : Owners.findModOf(first.getClass());
        String ofId = any ? null : ValueOwners.findIdOwner(first);
        Set<String> wholly = Wrappers.findWhollyOfAll(item);
        if (!any) {
            wholly.retainAll(Arrays.asList(ofClass, ofId));
        }
        return Wrappers.findFirstAmong(wholly, this.mods);
    }

    @Nullable String findModNamespaceOf(@Nullable Object key, @Nullable Object value) {
        String named = CollectionParts.findNamespaceOf(key);
        if (named == null || this.modSet.contains(named)) {
            return named;
        }
        if (value == null || ClassKinds.is(value, Game.ID)) {
            return null;
        }
        for (FieldSlots.Slot field : Fields.getReferenceFields(value.getClass(), false)) {
            try {
                String inner = CollectionParts.findNamespaceOf(field.get(value));
                if (inner != null && this.modSet.contains(inner)) {
                    return inner;
                }
            } catch (IllegalAccessException e) {
            }
        }
        return null;
    }
}
