package io.github.forest611.mcclientmcp.event;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.forest611.mcclientmcp.util.Describe;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The clickable and hoverable parts of received messages. The parts are described in the message event; the click
 * events themselves are kept here, keyed by the event's sequence number, so that they can be triggered later.
 */
public final class ChatClicks {
    private static final int MAX_MESSAGES = 256;

    /** A run of text sharing one click event and one hover event. */
    public record Part(String text, ClickEvent click, HoverEvent hover) {
    }

    private static final Map<Long, List<Part>> clickable = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, List<Part>> eldest) {
            return size() > MAX_MESSAGES;
        }
    };

    private ChatClicks() {
    }

    public static List<Part> parts(Component message) {
        List<Part> parts = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        Style[] current = {Style.EMPTY};
        message.visit((style, segment) -> {
            boolean sameEvents = Objects.equals(style.getClickEvent(), current[0].getClickEvent())
                    && Objects.equals(style.getHoverEvent(), current[0].getHoverEvent());
            if (!sameEvents) {
                flush(parts, text, current[0]);
                current[0] = style;
            }
            text.append(segment);
            return Optional.empty();
        }, Style.EMPTY);
        flush(parts, text, current[0]);
        return parts;
    }

    private static void flush(List<Part> parts, StringBuilder text, Style style) {
        if (!text.isEmpty() && (style.getClickEvent() != null || style.getHoverEvent() != null)) {
            parts.add(new Part(text.toString(), style.getClickEvent(), style.getHoverEvent()));
        }
        text.setLength(0);
    }

    /** Adds {@code clicks} and {@code hovers} to a message event's data; returns the parts that can be clicked. */
    public static List<Part> describe(Component message, JsonObject data) {
        List<Part> clicks = new ArrayList<>();
        JsonArray clicksJson = new JsonArray();
        JsonArray hoversJson = new JsonArray();
        for (Part part : parts(message)) {
            JsonObject json = new JsonObject();
            if (part.click() != null) {
                json.addProperty("index", clicks.size());
            }
            json.addProperty("text", part.text());
            if (part.click() != null) {
                describeClick(part.click(), json);
            }
            if (part.hover() != null) {
                describeHover(part.hover(), json);
            }
            if (part.click() != null) {
                clicks.add(part);
                clicksJson.add(json);
            } else {
                hoversJson.add(json);
            }
        }
        if (!clicksJson.isEmpty()) {
            data.add("clicks", clicksJson);
        }
        if (!hoversJson.isEmpty()) {
            data.add("hovers", hoversJson);
        }
        return clicks;
    }

    public static void describeClick(ClickEvent click, JsonObject json) {
        json.addProperty("action", click.action().getSerializedName());
        switch (click) {
            case ClickEvent.RunCommand run -> json.addProperty("value", run.command());
            case ClickEvent.SuggestCommand suggest -> json.addProperty("value", suggest.command());
            case ClickEvent.OpenUrl url -> json.addProperty("value", url.uri().toString());
            case ClickEvent.CopyToClipboard copy -> json.addProperty("value", copy.value());
            case ClickEvent.ChangePage page -> json.addProperty("value", page.page());
            case ClickEvent.ShowDialog dialog -> json.addProperty("value",
                    dialog.dialog().unwrapKey().map(key -> key.location().toString()).orElse("inline"));
            case ClickEvent.Custom custom -> {
                json.addProperty("value", custom.id().toString());
                custom.payload().map(Tag::toString).ifPresent(payload -> json.addProperty("payload", payload));
            }
            default -> {
            }
        }
    }

    private static void describeHover(HoverEvent hover, JsonObject json) {
        switch (hover) {
            case HoverEvent.ShowText text -> json.addProperty("hover", text.value().getString());
            case HoverEvent.ShowItem item -> json.add("hover_item", Describe.item(item.item()));
            case HoverEvent.ShowEntity entity -> {
                JsonObject info = new JsonObject();
                info.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(entity.entity().type).toString());
                info.addProperty("uuid", entity.entity().uuid.toString());
                entity.entity().name.ifPresent(name -> info.addProperty("name", name.getString()));
                json.add("hover_entity", info);
            }
            default -> {
            }
        }
    }

    public static void remember(long seq, List<Part> clicks) {
        if (!clicks.isEmpty()) {
            clickable.put(seq, clicks);
        }
    }

    /** @return the clickable parts of the message recorded as event {@code seq}, or null if there are none (any more) */
    public static List<Part> get(long seq) {
        return clickable.get(seq);
    }
}
