package dev.moon.hotwire.registration;

import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.InitialValues;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.report.Causes;
import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class FieldGiveBacks {
    private static final Logger LOGGER = LoggerFactory.getLogger(FieldGiveBacks.class);
    private final FieldReferences owner;

    FieldGiveBacks(FieldReferences owner) {
        this.owner = owner;
    }

    void giveBack(Class<?> owner, @Nullable Object holder, String mod, List<FieldReferences.Replacement> mine,
            List<FieldReferences.RemainingReference> retained, boolean looksInto) {
        List<FieldSlots.Slot> fields = Fields.getReferenceFields(owner, holder == null);
        for (FieldSlots.Slot field : fields) {
            if (field.getType().isPrimitive()) {
                continue;
            }
            try {
                Object value = field.get(holder);

                boolean proxied = value != null && Proxy.isProxyClass(value.getClass());
                Object calls = proxied && value != null ? Proxy.getInvocationHandler(value) : value;
                if (value != null && calls != null && holder != null
                        && (mod.equals(this.owner.lambdas.findModOf(calls.getClass()))
                        || (proxied && mod.equals(Owners.findModOf(calls.getClass().getNestHost()))))) {
                    Object inner = Lambdas.findWrapped(calls, field.getType(), mod, proxied);
                    if (inner != null) {
                        mine.add(new FieldReferences.Replacement(field, holder, value, inner));
                    }
                    continue;
                }
                if (value == null || (!mod.equals(Owners.findModOf(value.getClass()))
                        && !(looksInto && CallbackCheck.callsInto(value, mod, this.owner.lambdas::findModOf)))) {
                    continue;
                }
                Class<?> declaring = field.getDeclaringClass();
                byte[] original = this.owner.originalBytes.apply(Type.getInternalName(declaring));
                String descriptor = field.getType().descriptorString();

                if (original != null && !ClassFileSummary.isDeclaredBy(original, field.getName(), descriptor)) {
                    continue;
                }

                Optional<Object> replaced = InterfaceDefaults.findReplaced(value, mod)
                        .filter(field.getType()::isInstance);

                if (original != null && ClassFileSummary.isFilledWhenNull(original, field.getName(), descriptor,
                        holder == null)) {
                    mine.add(new FieldReferences.Replacement(field, holder, value, replaced.orElse(null)));
                    continue;
                }

                boolean handed = holder == null && looksInto;
                if (original != null && !handed
                        && ClassFileSummary.isSetAgainLater(original, field.getName(), descriptor, holder == null)) {
                    LOGGER.info("[Hotwire] {}.{} keeps {}'s object: its class sets it again over its life",
                            declaring.getName(), field.getName(), mod);
                    continue;
                }
                Optional<Object> own;

                boolean before = Tripwire.markHotwireWork(true);
                try {
                    own = replaced.isPresent() ? replaced
                            : original == null ? Optional.empty() : holder == null
                            ? InitialValues.ofStatic(declaring, original, field.getName(), descriptor)
                            : InitialValues.ofInstance(declaring, original, holder, field.getName(), descriptor);
                } catch (RuntimeException e) {
                    LOGGER.info("[Hotwire] {}.{} keeps {}'s object: its setup cannot run again ({})",
                            declaring.getName(), field.getName(), mod, e.toString());
                    retained.add(new FieldReferences.RemainingReference(field, holder, value, false));
                    continue;
                } finally {
                    Tripwire.markHotwireWork(before);
                }
                if ((own.isEmpty() || mod.equals(Owners.findModOf(own.get().getClass())))
                        && StandIns.fits(field.getType())) {
                    own = StandIns.tryOf(field.getType());
                }
                if (own.isEmpty() || mod.equals(Owners.findModOf(own.get().getClass()))) {
                    retained.add(new FieldReferences.RemainingReference(field, holder, value,
                            GameShapes.findKind(value, field.getType()) != null));
                    continue;
                }
                mine.add(new FieldReferences.Replacement(field, holder, value, own.get()));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                if (isModsMixin(e)) {
                    LOGGER.info("[Hotwire] {}.{} could not be looked at for {}'s objects, as a mod's mixin of it"
                            + " failed: {}", owner.getName(), field.getName(), mod, e.toString());
                } else {
                    LOGGER.warn("[Hotwire] {}.{} could not be looked at for {}'s objects", owner.getName(),
                            field.getName(), mod, e);
                }
            }
        }
    }

    static boolean isModsMixin(Throwable thrown) {
        for (Throwable at : Causes.list(thrown)) {
            String type = at.getClass().getName();
            if (type.startsWith("org.spongepowered.asm.mixin.") && type.contains(".throwables.")) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("ReferenceEquality")
    static void checkSameAsGiven(List<FieldReferences.RemainingReference> retained,
            List<FieldReferences.Replacement> mine) {
        for (FieldReferences.RemainingReference one : retained) {
            FieldReferences.Replacement given = mine.stream().filter(removed -> removed.modsValue() == one.value()
                    && (removed.put() == null ? !one.shapes() : one.field().getType().isInstance(removed.put())))
                    .findFirst().orElse(null);
            Object put = given != null ? given.put()
                    : one.shapes() ? GameShapes.make(one.value(), one.field().getType()) : null;
            if (given == null && put == null) {
                LOGGER.info("[Hotwire] {}.{} keeps the mod's object: its class sets nothing plain there",
                        one.field().getDeclaringClass().getName(), one.field().getName());
            } else {
                mine.add(new FieldReferences.Replacement(one.field(), one.holder(), one.value(), put));
            }
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static void carry(@Nullable Object from, @Nullable Object to) {
        try {
            if (from instanceof Map fromMap && to instanceof Map toMap) {
                toMap.clear();
                toMap.putAll(fromMap);
            } else if (from instanceof Collection fromItems && to instanceof Collection toItems) {
                toItems.clear();
                toItems.addAll(fromItems);
            } else if (from instanceof Semaphore fromPermits && to instanceof Semaphore toPermits
                    && fromPermits.availablePermits() > 0) {
                toPermits.release(fromPermits.availablePermits());
            }
        } catch (UnsupportedOperationException e) {
            LOGGER.info("[Hotwire] a {} takes no change; it goes in as it is", to.getClass().getName());
        }
    }
}
