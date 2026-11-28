package io.github.forest611.mcclientmcp.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.ClickEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Screen.class)
public interface ScreenInvoker {
    /** What the game does when a click event in chat is clicked; {@code screen} is the screen to return to. */
    @Invoker("defaultHandleGameClickEvent")
    static void mcclientmcp$handleGameClickEvent(ClickEvent clickEvent, Minecraft minecraft, Screen screen) {
        throw new AssertionError();
    }
}
