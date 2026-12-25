package dev.moon.hotwire.registration;

import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.seam.Game;
import java.lang.reflect.Member;
import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

final class RowFacts {
    private static final int KNOWN = 1;
    static final int LIST = 1 << 1;
    static final int COLLECTION = 1 << 2;
    static final int MAP = 1 << 3;
    static final int ARRAY = 1 << 4;
    static final int PROXY = 1 << 5;
    static final int HIDDEN = 1 << 6;
    static final int RECORD = 1 << 7;

    static final int MEMBER = 1 << 8;
    static final int OF_GAME = 1 << 9;

    static final int PLAIN_GAME = 1 << 10;
    static final int OF_ANOTHER = 1 << 11;

    static final int CLOSED = 1 << 12;

    static final int NODE = 1 << 13;
    static final int LEFT_TO_OTHERS = 1 << 14;
    static final int MULTIMAP = 1 << 15;

    static final int COUNTED = 1 << 16;

    static final int FIXED = 1 << 17;

    static final int LAZY = 1 << 18;

    static final int COPIED = 1 << 19;
    static final int FASTUTIL = 1 << 20;
    static final int NOTHING_TO_TAKE = 1 << 21;

    private RowFacts() {
    }

    static int of(Class<?> type) {
        return Owners.findFacts(type, RowFacts::find);
    }

    private static int find(Class<?> type) {
        int kind = List.class.isAssignableFrom(type) ? LIST : Collection.class.isAssignableFrom(type) ? COLLECTION
                : Map.class.isAssignableFrom(type) ? MAP : Object[].class.isAssignableFrom(type) ? ARRAY : 0;
        String mod = Owners.findModOf(type);
        boolean proxy = Proxy.isProxyClass(type);
        boolean ofGame = GameNames.isGame(type.getName());
        boolean node = CollectionReferences.isOneConfigNode(type);
        int facts = KNOWN | kind | when(proxy, PROXY) | when(type.isHidden(), HIDDEN) | when(type.isRecord(), RECORD)
                | when(type == Class.class || Member.class.isAssignableFrom(type), MEMBER) | when(ofGame, OF_GAME)
                | when(ofGame && !type.isHidden() && !type.isRecord() && !proxy
                        && (mod == null || mod.equals(GameNames.MINECRAFT)), PLAIN_GAME)
                | when(Wrappers.isOfAnotherMod(type), OF_ANOTHER) | when(node, NODE)
                | when(node || ClassKinds.isClass(type, Game.REGISTRY), CLOSED)
                | when(ClassKinds.isClass(type, Game.LEFT_TO_OTHERS), LEFT_TO_OTHERS)
                | when(mod != null || EnumMap.class.isAssignableFrom(type) || GuavaCaches.isCacheType(type), COPIED);
        if (kind == 0) {
            return facts | when(FixedMultimaps.isFixedType(type), MULTIMAP) | when(MultimapParts.isOne(type), COUNTED);
        }
        return facts | when(kind == LIST && CollectionParts.isNeverChanged(type), FIXED)
                | when(CollectionParts.isLazy(type), LAZY) | when(FastutilArrays.isReadType(type), FASTUTIL)
                | when(CollectionParts.holdsNothingToTake(type), NOTHING_TO_TAKE);
    }

    private static int when(boolean is, int bit) {
        return is ? bit : 0;
    }
}
