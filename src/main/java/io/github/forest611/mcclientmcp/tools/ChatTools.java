package io.github.forest611.mcclientmcp.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.forest611.mcclientmcp.McClientMcpMod;
import io.github.forest611.mcclientmcp.event.ChatClicks;
import io.github.forest611.mcclientmcp.event.EventFilter;
import io.github.forest611.mcclientmcp.event.EventLog;
import io.github.forest611.mcclientmcp.mcp.Args;
import io.github.forest611.mcclientmcp.mcp.Schema;
import io.github.forest611.mcclientmcp.mcp.ToolException;
import io.github.forest611.mcclientmcp.mcp.ToolRegistry;
import io.github.forest611.mcclientmcp.mixin.ScreenInvoker;
import io.github.forest611.mcclientmcp.util.Client;
import io.github.forest611.mcclientmcp.util.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.SignableCommand;
import net.minecraft.util.StringUtil;
import org.apache.commons.lang3.StringUtils;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

final class ChatTools {
    private static final String KINDS = "chat (player chat), system (plugin and server messages), action_bar, title, subtitle";

    private ChatTools() {
    }

    static void register(ToolRegistry registry) {
        registry.registerInstant("send_chat",
                "Sends a chat message as the player. A message starting with '/' is sent as a command, as in the chat box.",
                Schema.of().reqStr("message", "Text to send (max 256 characters)"),
                args -> send(args.requireString("message"), false));

        registry.registerInstant("send_command",
                "Runs a command as the player (not the console). The leading '/' is optional. "
                        + "Replies arrive as messages: follow with wait_message using the returned event_seq as after_seq.",
                Schema.of().reqStr("command", "Command line, e.g. \"time query daytime\""),
                args -> send(args.requireString("command"), true));

        registry.registerInstant("messages",
                "Messages the client received, oldest first, with formatting stripped. Kinds: " + KINDS + ". "
                        + "Clickable parts are listed under 'clicks' and hover texts under 'hover' / 'hovers' (see click_chat).",
                Schema.of()
                        .integer("after_seq", "Only messages with a larger seq (default 0 = everything still in memory)")
                        .add("kinds", Schema.typed("array", "Message kinds to include (default all)"), false)
                        .str("pattern", "Java regex searched in the text")
                        .integer("limit", "Maximum number of messages, keeping the newest (default 100)"),
                ChatTools::messages);

        registry.registerInstant("click_chat",
                "Clicks a clickable part of a received chat message, as a player would with the chat open. Message events list "
                        + "their clickable parts under 'clicks' (index, text, action, value, hover) and hover-only parts under "
                        + "'hovers'. Result outcome: command_sent | confirmation_required (the game asks before sending a command "
                        + "it cannot parse or that needs elevated permission: 'screen' lists the buttons, use click_button) | "
                        + "blocked_signed_argument (the game refuses clicked commands with signed arguments such as /msg) | "
                        + "suggested (suggest_command only fills the chat box: send 'value' with send_command if wanted) | "
                        + "custom_action_sent | dialog_opened | not_performed (open_url, copy_to_clipboard and open_file act "
                        + "outside the game and are only reported) | no_effect.",
                Schema.of()
                        .reqInteger("seq", "seq of the message event (from messages, wait_message or events)")
                        .integer("index", "Which clickable part, as numbered in the message's 'clicks' (default 0)")
                        .str("text", "Instead of index: click the first clickable part whose text contains this"),
                ChatTools::clickChat);

        registry.register("wait_message",
                "Waits for a message whose text matches a regex and returns it. On timeout the error lists the messages that "
                        + "did arrive. Messages after 'after_seq' but before this call also count.",
                Schema.of()
                        .reqStr("pattern", "Java regex searched (find) in the message text; quote literal text with \\\\Q...\\\\E if needed")
                        .add("kinds", Schema.typed("array", "Message kinds to consider (default all): " + KINDS), false)
                        .integer("after_seq", "Consider messages with a larger seq (default: only messages from now on)")
                        .integer("timeout_ticks", "Give up after this many ticks (default 100 = 5 s)"),
                args -> new EventTools.WaitEventOp(messageFilter(args, true), args, true));
    }

    /**
     * Clicks a clickable part of a chat message through the game's own click handling, so that what the game refuses
     * or asks to confirm is refused or asked here too.
     */
    private static JsonObject clickChat(Args args) throws ToolException {
        Minecraft mc = Client.mc();
        LocalPlayer player = Client.player();
        long seq = args.longValue("seq", -1);
        if (!args.has("seq")) {
            throw ToolException.invalidArgs("missing required argument 'seq'");
        }
        List<ChatClicks.Part> parts = ChatClicks.get(seq);
        if (parts == null) {
            throw new ToolException("no_target", "event " + seq + " is not a message with clickable parts, or it is too old "
                    + "(the newest 256 clickable messages are kept)");
        }
        ChatClicks.Part part = choose(parts, args);
        if (mc.screen != null && !(mc.screen instanceof ChatScreen)) {
            JsonObject details = new JsonObject();
            details.add("screen", Screens.summary(mc.screen));
            throw new ToolException("wrong_screen", "chat cannot be clicked while another screen is open; close it first", details);
        }

        ClickEvent click = part.click();
        Screen returnTo = mc.screen;
        JsonObject result = new JsonObject();
        result.addProperty("text", part.text());
        ChatClicks.describeClick(click, result);
        String outcome;
        switch (click) {
            case ClickEvent.RunCommand run -> {
                String command = Commands.trimOptionalPrefix(run.command());
                boolean signed = SignableCommand.hasSignableArguments(
                        player.connection.getCommands().parse(command, player.connection.getSuggestionsProvider()));
                ScreenInvoker.mcclientmcp$handleGameClickEvent(click, mc, returnTo);
                // The game silently refuses clicked commands whose arguments must be signed (e.g. /msg, /say).
                outcome = signed ? "blocked_signed_argument" : mc.screen != returnTo ? "confirmation_required" : "command_sent";
            }
            case ClickEvent.SuggestCommand suggest -> {
                ScreenInvoker.mcclientmcp$handleGameClickEvent(click, mc, returnTo);
                outcome = "suggested";
            }
            case ClickEvent.Custom custom -> {
                ScreenInvoker.mcclientmcp$handleGameClickEvent(click, mc, returnTo);
                outcome = "custom_action_sent";
            }
            case ClickEvent.ShowDialog dialog -> {
                ScreenInvoker.mcclientmcp$handleGameClickEvent(click, mc, returnTo);
                outcome = mc.screen != returnTo ? "dialog_opened" : "no_effect";
            }
            // These act outside the game (browser, system clipboard, local files), so they are reported, not performed.
            case ClickEvent.OpenUrl url -> outcome = "not_performed";
            case ClickEvent.CopyToClipboard copy -> outcome = "not_performed";
            case ClickEvent.OpenFile file -> outcome = "not_performed";
            default -> {
                ScreenInvoker.mcclientmcp$handleGameClickEvent(click, mc, returnTo);
                outcome = "no_effect";
            }
        }
        result.addProperty("outcome", outcome);
        if (mc.screen != null && mc.screen != returnTo) {
            result.add("screen", Screens.full(mc.screen, false));
        }
        return result;
    }

    private static ChatClicks.Part choose(List<ChatClicks.Part> parts, Args args) throws ToolException {
        String text = args.string("text", null);
        if (text != null) {
            for (ChatClicks.Part part : parts) {
                if (part.text().contains(text)) {
                    return part;
                }
            }
        } else {
            int index = args.integer("index", 0);
            if (index >= 0 && index < parts.size()) {
                return parts.get(index);
            }
        }
        JsonObject details = new JsonObject();
        JsonArray available = new JsonArray();
        for (ChatClicks.Part part : parts) {
            available.add(part.text());
        }
        details.add("clickable_texts", available);
        throw new ToolException("no_target", "the message has no such clickable part", details);
    }

    private static JsonObject send(String text, boolean command) throws ToolException {
        String normalized = StringUtil.trimChatMessage(StringUtils.normalizeSpace(text.trim()));
        boolean asCommand = command || normalized.startsWith("/");
        if (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (normalized.isEmpty()) {
            throw ToolException.invalidArgs("nothing to send");
        }
        if (asCommand) {
            Client.player().connection.sendCommand(normalized);
        } else {
            Client.player().connection.sendChat(normalized);
        }
        JsonObject result = new JsonObject();
        result.addProperty("sent", (asCommand ? "/" : "") + normalized);
        return result;
    }

    private static EventFilter messageFilter(Args args, boolean patternRequired) throws ToolException {
        Pattern pattern = EventFilter.compile(patternRequired ? args.requireString("pattern") : args.string("pattern", null));
        Set<String> kinds = new HashSet<>(args.stringList("kinds"));
        EventFilter base = EventFilter.ofTypes(Set.of("message"), pattern);
        return kinds.isEmpty() ? base : base.and(event -> kinds.contains(event.data().get("kind").getAsString()));
    }

    private static JsonObject messages(Args args) throws ToolException {
        EventFilter filter = messageFilter(args, false);
        int limit = Math.max(1, args.integer("limit", 100));
        EventLog log = McClientMcpMod.events();
        JsonArray array = new JsonArray();
        for (EventLog.Event event : log.after(args.longValue("after_seq", 0))) {
            if (filter.test(event)) {
                array.add(event.toJson());
            }
        }
        boolean truncated = array.size() > limit;
        while (array.size() > limit) {
            array.remove(0);
        }
        JsonObject result = new JsonObject();
        result.add("messages", array);
        result.addProperty("count", array.size());
        result.addProperty("truncated", truncated);
        result.addProperty("last_seq", log.lastSeq());
        return result;
    }
}
