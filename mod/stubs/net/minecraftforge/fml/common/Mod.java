package net.minecraftforge.fml.common;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * COMPILE-ONLY stand-in for Forge's own @Mod annotation, so this project can be built without
 * downloading Forge. It is NOT put into the mod jar: inside the game, Forge provides the real
 * one, and Forge finds our mod by the annotation's name in the class file.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Mod {
    String value();
}
