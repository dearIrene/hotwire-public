package com.terraformersmc.modmenu.api;

public enum UpdateChannel {
    ALPHA,
    BETA,
    RELEASE;

    public static UpdateChannel getUserPreference() {
        try {
            Object option = Class.forName("com.terraformersmc.modmenu.config.ModMenuConfig")
                    .getField("UPDATE_CHANNEL").get(null);
            return (UpdateChannel) option.getClass().getMethod("getValue").invoke(option);
        } catch (ReflectiveOperationException | LinkageError e) {
            return RELEASE;
        }
    }
}
