package com.mojang.brigadier.builder;
import com.mojang.brigadier.Command;
public abstract class ArgumentBuilder<S, T extends ArgumentBuilder<S, T>> {
  public T then(ArgumentBuilder<S, ?> argument) { return null; }
  public T executes(Command<S> command) { return null; }
}
