package com.mcduel.mixin;

import java.util.List;
import net.minecraft.client.GuiMessage;
import net.minecraft.client.gui.components.ChatComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Read the client's actual history, including replacements, deletions and clears. */
@Mixin(ChatComponent.class)
public interface ChatMessages {
    @Accessor("allMessages") List<GuiMessage> mcduel$messages();
}
