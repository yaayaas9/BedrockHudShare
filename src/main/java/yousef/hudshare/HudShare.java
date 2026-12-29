package yousef.hudshare;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import org.geysermc.geyser.session.GeyserSession;

/**
 * The one place that talks to a Bedrock player's HUD packs. The packs remember their newest message by copying the text
 * on screen when they notice it, and once more a moment later. If another message is there by then, they copy that one
 * and go blank. So all small HUDs and Geyser's cooldown bar share one message: whichever one gets copied, everything
 * is in it. Only the map's big pictures go out alone, with a pause before and after them.
 *
 * <p>Small message: "crs:", "htb:" or "non:" and a number from 10 to 26 for the cooldown bar, then every HUD's tokens, each
 * with that HUD's own letter in front, dots up to 320 characters, and last the coordinates.
 */
public final class HudShare implements ModInitializer {
    private static final String KEY = "cooldown";
    private static final int TOKENS = 320;
    /** Real time, because after a hiccup a server runs several ticks at once. */
    private static final long PAUSE = 140;
    private static final long PICTURE_EVERY = 290;
    private static final long SMALL_EVERY = 140;
    /**
     * A picture would freeze the cooldown bar. So in a fight pictures wait until nobody has swung for a moment. If that
     * takes too long they go out right after a bar is over, and only if someone never stops clicking, during one.
     */
    private static final long SWING_AGAIN = 400;
    private static final long AFTER_BAR_WAIT = 1500;
    private static final long COOLDOWN_WAIT = 5000;
    /** The message that hides the bar is repeated, because if the game missed it the bar would stay on screen. */
    private static final long[] HIDE_AGAIN = {200, 500};
    /** In a fight the next swing can come any moment, and right after a picture its bar would start late. */
    private static final long FIGHT = 3000;
    private static final long FIGHT_PICTURE_EVERY = 600;
    private static final long SPARE_EVERY = 3000;
    private static final long SMALL_AGAIN = 2000;
    private static final long PICTURE_AGAIN = 5000;
    /** Just after joining, messages get lost while the screen loads. */
    private static final long EARLY = 20000;
    private static final long EARLY_AGAIN = 1000;
    /** Replaces a picture that isn't shown any more, so the game doesn't have to hold on to it. */
    private static final String EMPTY = "-";
    private static final Map<GeyserSession, HudShare> ALL = new ConcurrentHashMap<>();

    private record Part(String raw, String tokens, String text) {}

    private static final class Picture {
        String wanted = "";
        String shown = "";
        long sent = -1_000_000;
        boolean spare;
    }

    private final Map<String, Part> parts = new TreeMap<>();
    private final Map<String, Picture> pictures = new LinkedHashMap<>();
    private String cooldown = "non:10";
    private String shown = "";
    private String built;
    private String shownCooldown = "";
    private long smallSent = -1_000_000;
    private long pictureSent = -1_000_000;
    private long waitingSince = -1;
    private long lastCooling = -1_000_000;
    private long ready = -1;
    private boolean sending;
    private long hiddenAt;
    private int hides = HIDE_AGAIN.length;

    @Override
    public void onInitialize() {
        new TurnAll().register();
        ServerTickEvents.END_SERVER_TICK.register(server -> ALL.forEach((session, share) -> {
            if (session.isClosed()) {
                ALL.remove(session);
            } else {
                session.ensureInEventLoop(() -> share.pump(session, System.nanoTime() / 1_000_000));
            }
        }));
    }

    private static HudShare of(GeyserSession session) {
        return ALL.computeIfAbsent(session, k -> new HudShare());
    }

    /**
     * What a small HUD shows. Call on the session's thread, as often as you like. The tokens must already have the HUD's
     * own letter in front of each one. Text is for a HUD that draws the pack's characters; only one can.
     */
    public static void small(GeyserSession session, String key, String raw, String tokens, String text) {
        HudShare share = of(session);
        Part old = share.parts.get(key);
        if (old == null || !old.tokens.equals(tokens) || !old.text.equals(text) || !old.raw.equals(raw)) {
            share.parts.put(key, new Part(raw, tokens, text));
            share.built = null;
        }
    }

    /** What another HUD last asked to show, or "" if it isn't there. */
    public static String raw(GeyserSession session, String key) {
        HudShare share = ALL.get(session);
        Part part = share == null ? null : share.parts.get(key);
        return part == null ? "" : part.raw;
    }

    /** A picture, or null to take it away. A spare one only goes out now and then. */
    public static void picture(GeyserSession session, String key, String text, boolean spare) {
        Picture picture = of(session).pictures.computeIfAbsent(key, k -> new Picture());
        picture.spare = spare;
        picture.wanted = text != null ? text : picture.shown.isEmpty() ? "" : EMPTY;
    }

    /** Geyser is about to send something to its own pack. Returns true if it travels with the others instead. */
    public static boolean take(GeyserSession session, String key, String value) {
        HudShare share = of(session);
        if (share.sending || !key.equals(KEY)) {
            return false;
        }
        int number = 0;
        for (int i = 4; i < value.length(); i++) {
            number = number * 10 + value.charAt(i) - '0';
        }
        share.built = null;
        share.cooldown = value.substring(0, 3) + ":" + (10 + Math.clamp(number, 0, 16));
        share.pump(session, System.nanoTime() / 1_000_000);
        return true;
    }

    void pump(GeyserSession session, long now) {
        if (session.isClosed() || !session.getUpstream().isInitialized() || !session.isSpawned() || !session.integratedPackActive()) {
            return;
        }
        if (ready < 0) {
            ready = now;
        }
        boolean early = now - ready < EARLY;
        boolean cooling = !cooldown.startsWith("non") || !cooldown.equals(shownCooldown);
        if (cooling) {
            lastCooling = now;
        }
        Map.Entry<String, Picture> picture = duePicture(now, early);
        waitingSince = picture == null ? -1 : waitingSince < 0 ? now : waitingSince;
        long waited = picture == null ? 0 : now - waitingSince;
        boolean room = !cooling && (now - lastCooling >= SWING_AGAIN || waited >= AFTER_BAR_WAIT) || waited >= COOLDOWN_WAIT;
        if (picture != null && room) {
            // Small ones hold back until this is out
            if (now - smallSent >= PAUSE && now - pictureSent >= PAUSE) {
                picture.getValue().shown = picture.getValue().wanted;
                picture.getValue().sent = now;
                pictureSent = now;
                waitingSince = -1;
                send(session, picture.getKey(), picture.getValue().shown);
            }
            return;
        }
        String text = text();
        // The game reads the newest message all the time, so a big one is always followed by a small one
        boolean due = !text.equals(shown) || pictureSent > smallSent
            || hides < HIDE_AGAIN.length && now - hiddenAt >= HIDE_AGAIN[hides] || now - smallSent >= (early ? EARLY_AGAIN : SMALL_AGAIN);
        // Every step of the bar goes out at once. Skipping one that came a little early shows as a hitch
        long every = cooldown.equals(shownCooldown) ? SMALL_EVERY : 0;
        if (due && now - pictureSent >= PAUSE && now - smallSent >= every) {
            sendSmall(session, now);
        }
    }

    private void sendSmall(GeyserSession session, long now) {
        if (!cooldown.equals(shownCooldown)) {
            hiddenAt = now;
            hides = cooldown.startsWith("non") ? 0 : HIDE_AGAIN.length;
        } else if (hides < HIDE_AGAIN.length && now - hiddenAt >= HIDE_AGAIN[hides]) {
            hides++;
        }
        shown = text();
        shownCooldown = cooldown;
        smallSent = now;
        send(session, KEY, shown);
    }

    private Map.Entry<String, Picture> duePicture(long now, boolean early) {
        if (now - pictureSent < (now - lastCooling < FIGHT ? FIGHT_PICTURE_EVERY : PICTURE_EVERY - PAUSE)) {
            return null;
        }
        Map.Entry<String, Picture> best = null;
        for (Map.Entry<String, Picture> entry : pictures.entrySet()) {
            Picture picture = entry.getValue();
            long since = now - picture.sent;
            boolean due = !picture.wanted.isEmpty() && !(now - lastCooling < FIGHT && picture.spare) && (picture.wanted.equals(picture.shown)
                ? !picture.wanted.equals(EMPTY) && since >= (early ? EARLY_AGAIN : PICTURE_AGAIN)
                : since >= (picture.spare ? SPARE_EVERY : PICTURE_EVERY));
            // The one that has waited longest, so none is left behind
            if (due && (best == null || picture.sent < best.getValue().sent)) {
                best = entry;
            }
        }
        return best;
    }

    /** This is asked for every tick, so it is only put together again after something changed. */
    private String text() {
        if (built != null) {
            return built;
        }
        StringBuilder out = new StringBuilder(TOKENS + 64).append(cooldown);
        List<String> last = new ArrayList<>(1);
        for (Part part : parts.values()) {
            out.append(part.tokens);
            if (!part.text.isEmpty()) {
                last.add(part.text);
            }
        }
        // Without coordinates the dots aren't needed, and a short message is less work for a weak device
        if (!last.isEmpty() && out.length() <= TOKENS) {
            out.repeat('.', TOKENS - out.length());
            last.forEach(out::append);
        }
        built = out.toString();
        return built;
    }

    private void send(GeyserSession session, String key, String text) {
        sending = true;
        try {
            session.sendJsonUIData(key, text);
        } finally {
            sending = false;
        }
    }
}
