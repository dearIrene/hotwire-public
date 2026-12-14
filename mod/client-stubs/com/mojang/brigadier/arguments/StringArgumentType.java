package com.mojang.brigadier.arguments;
public class StringArgumentType implements ArgumentType<String> {
  public static StringArgumentType word() { return null; }
  public static StringArgumentType greedyString() { return null; }
}
