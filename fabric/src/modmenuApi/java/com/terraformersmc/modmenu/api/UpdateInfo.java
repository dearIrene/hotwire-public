package com.terraformersmc.modmenu.api;

import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

public interface UpdateInfo {
    boolean isUpdateAvailable();

    default @Nullable Component getUpdateMessage() {
        return null;
    }

    String getDownloadLink();

    UpdateChannel getUpdateChannel();
}
