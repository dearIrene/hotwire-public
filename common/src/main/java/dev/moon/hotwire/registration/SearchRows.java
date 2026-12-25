package dev.moon.hotwire.registration;

import dev.moon.hotwire.redefine.FieldSlots;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

final class SearchRows implements ContainerArrays.Classes {
    enum Kind { OBJECT, LIST, COLLECTION, MAP, ARRAY }

    static final int VALUE = 1;
    static final int ITEM = 1 << 1;
    static final int SMALL_ITEM = 1 << 2;
    static final int MEMBER = 1 << 3;
    static final int SMALL_MEMBER = 1 << 4;
    static final int KEY = 1 << 5;
    static final int SLOT = 1 << 6;
    private static final int ROLES = 8;

    static final int NAMED = 1 << 1;
    static final int OF_ANOTHER = 1 << 2;

    private static final int KNOWN = 1;
    private static final int ASKED = 1 << 1;
    private static final int AS_KEY = 1 << 2;
    private static final int OWN = 1 << 3;
    private static final FieldSlots.Slot[] NO_FIELDS = {};
    private static final Part[] NO_PARTS = {};

    private static final int EVENT_PARTS = 3;

    private static volatile int lastMet = 1 << 10;

    private final IdentityHashMap<Class<?>, Row> rows = new IdentityHashMap<>(lastMet);
    private final ElementOwners owners;
    private final Wrappers wrappers;
    private final ModSearch.Types types;

    private final Set<Class<?>> ofSome;
    private final Set<Class<?>> modelSets;
    private final boolean contentLeft;

    SearchRows(ElementOwners owners, ModSearch.Types types, Set<Class<?>> ofSome, Set<Class<?>> modelSets,
            boolean contentLeft) {
        this.owners = owners;
        this.wrappers = owners.getWrappers();
        this.types = types;
        this.ofSome = ofSome;
        this.modelSets = modelSets;
        this.contentLeft = contentLeft;
    }

    static class Last {
        private @Nullable Row row;
    }

    static final class Part extends Last {
        final FieldSlots.Slot field;

        private @Nullable Object value;
        private int steps;

        Part(FieldSlots.Slot field) {
            this.field = field;
        }

        void hasRead(Object value, int steps) {
            this.value = value;
            this.steps = steps;
        }

        @SuppressWarnings("ReferenceEquality")
        boolean isRead(Object value, int steps) {
            return value == this.value && this.steps >= steps;
        }
    }

    Row of(Object one) {
        return this.of(one.getClass());
    }

    Row of(Class<?> type) {
        Row row = this.rows.get(type);
        if (row == null) {
            row = new Row(type);
            this.rows.put(type, row);
        }
        return row;
    }

    Row of(Object one, Last at) {
        Row last = at.row;
        if (last != null && last.type == one.getClass()) {
            return last;
        }
        Row row = this.of(one);
        at.row = row;
        return row;
    }

    int end() {
        lastMet = this.rows.size();
        return this.rows.size();
    }

    @Override
    public int tell(Class<?> type, int as) {
        Row row = this.of(type);
        if (!row.isPlain(as)) {
            return 0;
        }
        return ContainerArrays.PLAIN | (as == KEY && type == String.class ? NAMED : 0)
                | (as == VALUE && row.ofAnother ? OF_ANOTHER : 0);
    }

    private boolean canHoldCollection(Class<?> held) {
        return this.types.ofCollections().test(held);
    }

    private boolean isRead(FieldSlots.Slot field) {
        return !field.isPlainOnly() && canLeadOn(field.getType()) && this.canHoldCollection(field.getType());
    }

    private static boolean canLeadOn(Class<?> held) {
        return held != String.class && held != Class.class && held != Boolean.class && held != Character.class
                && !(Number.class.isAssignableFrom(held) && held.getName().startsWith("java."))
                && !(held.isArray() && held.getComponentType().isPrimitive());
    }

    final class Row {
        final Class<?> type;
        final Kind kind;
        private final int facts;

        final @Nullable String mod;
        final boolean ofAnother;
        final boolean ofGame;

        final boolean shut;
        final boolean modelSet;
        final boolean multimap;
        final boolean fixed;

        int lookedUp;
        private int asks;

        private int plain;
        private Wrappers.@Nullable Traits traits;
        private @Nullable Boolean copiedEvent;
        private FieldSlots.Slot @Nullable [] fields;
        private Part @Nullable [] parts;
        private Part @Nullable [] holding;
        private Part @Nullable [] wrapping;
        private Part @Nullable [] wrappingItself;

        private Row(Class<?> type) {
            this.type = type;
            this.facts = RowFacts.of(type);
            this.kind = this.is(RowFacts.LIST) ? Kind.LIST : this.is(RowFacts.COLLECTION) ? Kind.COLLECTION
                    : this.is(RowFacts.MAP) ? Kind.MAP : this.is(RowFacts.ARRAY) ? Kind.ARRAY : Kind.OBJECT;
            this.mod = Owners.findModOrShipper(type);
            this.ofAnother = this.is(RowFacts.OF_ANOTHER);
            this.ofGame = this.is(RowFacts.OF_GAME);
            this.multimap = this.is(RowFacts.MULTIMAP);
            this.fixed = this.is(RowFacts.FIXED);
            this.shut = this.kind == Kind.OBJECT ? this.is(RowFacts.CLOSED)
                    : this.is(RowFacts.NOTHING_TO_TAKE) || (this.getAsks() & OWN) != 0 || Owners.isOfOffMod(type);
            this.modelSet = this.ofGame && SearchRows.this.modelSets.contains(type);
        }

        boolean is(int fact) {
            return (this.facts & fact) != 0;
        }

        private int getAsks() {
            int known = this.asks;
            if (known == 0) {
                known = this.findAsks();
                this.asks = known;
            }
            return known;
        }

        private int findAsks() {
            ElementOwners owners = SearchRows.this.owners;
            Class<?> type = this.type;
            boolean plainGame = this.is(RowFacts.PLAIN_GAME);
            boolean own = (plainGame ? owners.findOwnOwner(type) : owners.findOwnerAmong(type)) != null;
            boolean some = SearchRows.this.ofSome.contains(type);
            boolean asKey = own || some || type == Class.class
                    || (SearchRows.this.contentLeft && this.is(RowFacts.RECORD));
            String nested = plainGame ? null : Owners.findNestedModOf(type);
            boolean asked = some || (!plainGame && (own || this.is(RowFacts.HIDDEN | RowFacts.RECORD
                    | RowFacts.PROXY | RowFacts.MEMBER) || (nested != null && owners.isAmong(nested))
                    || owners.canRecordAnother(type)));
            return KNOWN | (asked ? ASKED : 0) | (asKey ? AS_KEY : 0) | (own ? OWN : 0);
        }

        boolean isAsked() {
            return (this.getAsks() & ASKED) != 0;
        }

        boolean isAskedAsKey() {
            return (this.getAsks() & AS_KEY) != 0;
        }

        boolean isPlain(int as) {
            int known = this.plain;
            if ((known & as << ROLES) == 0) {
                known |= as << ROLES | (this.findPlain(as) ? as : 0);
                this.plain = known;
            }
            return (known & as) != 0;
        }

        private boolean findPlain(int as) {
            if (as == KEY) {
                return !this.isAskedAsKey();
            }
            if (as == SLOT) {
                return !this.isAsked() && !this.isAskedAsKey();
            }
            if (this.kind != Kind.OBJECT || this.isAsked()) {
                return false;
            }
            return switch (as) {
                case VALUE -> !this.isAskedAsKey() && (this.ofAnother
                        ? !this.getTraits().isAsked() && this.getParts().length == 0 : !this.isWrapping());
                case ITEM -> this.ofAnother || !this.isWrapping();
                case SMALL_ITEM -> this.ofAnother ? !this.getTraits().isAsked() : !this.isWrapping();
                case SMALL_MEMBER -> !this.ofAnother || !this.getTraits().isAsked();
                default -> true;
            };
        }

        boolean isWrapping() {
            return this.getWrapping(LookRoots.WRAPPED_STEPS).length != 0;
        }

        Wrappers.Traits getTraits() {
            Wrappers.Traits known = this.traits;
            if (known == null) {
                known = SearchRows.this.wrappers.traitsOf(this.type);
                this.traits = known;
            }
            return known;
        }

        boolean isCopiedEvent() {
            Boolean known = this.copiedEvent;
            if (known == null) {
                known = this.kind == Kind.OBJECT && this.getParts().length >= EVENT_PARTS
                        && CopiedEvents.isOne(this.type);
                this.copiedEvent = known;
            }
            return known;
        }

        FieldSlots.Slot[] getFields() {
            FieldSlots.Slot[] known = this.fields;
            if (known == null) {
                List<FieldSlots.Slot> found = new ArrayList<>();
                if (!this.type.isArray()) {
                    for (FieldSlots.Slot field : Fields.getReferenceFields(this.type, false)) {
                        if (!field.isPlainOnly() && canLeadOn(field.getType())) {
                            found.add(field);
                        }
                    }
                }
                known = found.toArray(NO_FIELDS);
                this.fields = known;
            }
            return known;
        }

        Part[] getParts() {
            Part[] known = this.parts;
            if (known == null) {
                List<Part> found = new ArrayList<>();
                for (FieldSlots.Slot field : this.getFields()) {
                    Class<?> held = field.getType();
                    if (SearchRows.this.canHoldCollection(held) || !Modifier.isFinal(held.getModifiers())
                            || Fields.getReferenceFields(held, false).stream().anyMatch(SearchRows.this::isRead)) {
                        found.add(new Part(field));
                    }
                }
                known = found.toArray(NO_PARTS);
                this.parts = known;
            }
            return known;
        }

        Part[] getHolding() {
            Part[] known = this.holding;
            if (known == null) {
                List<Part> found = new ArrayList<>();
                for (Part part : this.getParts()) {
                    if (SearchRows.this.isRead(part.field)) {
                        found.add(part);
                    }
                }
                known = found.toArray(NO_PARTS);
                this.holding = known;
            }
            return known;
        }

        Part[] getWrapping(int steps) {
            Part[] known = steps > 1 ? this.wrapping : this.wrappingItself;
            if (known == null) {
                Set<Class<?>> itself = SearchRows.this.types.ofWrappers();
                List<Part> found = new ArrayList<>();
                for (FieldSlots.Slot field : itself.isEmpty() ? NO_FIELDS : this.getFields()) {
                    Class<?> held = field.getType();
                    if (!held.isArray() && !Collection.class.isAssignableFrom(held)
                            && !Map.class.isAssignableFrom(held) && (steps > 1 || itself.contains(held))) {
                        found.add(new Part(field));
                    }
                }
                known = found.toArray(NO_PARTS);
                if (steps > 1) {
                    this.wrapping = known;
                } else {
                    this.wrappingItself = known;
                }
            }
            return known;
        }
    }
}
