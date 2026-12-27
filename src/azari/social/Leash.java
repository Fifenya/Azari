package azari.social;

import arc.util.Log;
import arc.util.Time;
import azari.AzariMod;
import mindustry.gen.Groups;
import mindustry.gen.Player;
import mindustry.gen.Unit;

import java.lang.reflect.Field;
import java.util.Map;

import static mindustry.Vars.*;

/** Замечает поводок из мода Fifenya/MindustryLeashMod, не завися от него при сборке. */
public class Leash {
    private Map<?, ?> leashes;
    private boolean looked;
    private float check, nag;

    /** Кто держит поводок, или null. */
    public Player holder;

    public void reset() {
        holder = null;
        looked = false;
        leashes = null;
    }

    private void find() {
        looked = true;
        var other = mods.getMod("leash-mod");
        if (other == null || other.main == null) return;
        try {
            Field f = other.main.getClass().getClassLoader().loadClass("fifenya.leash.LeashManager").getDeclaredField("leashes");
            f.setAccessible(true);
            leashes = (Map<?, ?>) f.get(null);
        } catch (Exception e) {
            Log.warn("[Azari] leash mod changed: @", e.toString());
        }
    }

    private Player current(Unit companion) {
        if (!looked) find();
        if (leashes == null) return null;
        try {
            Object data = leashes.get("u:" + companion.id);
            if (data == null) return null;
            Field f = data.getClass().getDeclaredField("ownerPlayerId");
            f.setAccessible(true);
            int id = f.getInt(data);
            Player found = Groups.player.find(p -> p.id == id);
            return found != null ? found : player;
        } catch (Exception e) {
            leashes = null;
            return null;
        }
    }

    public void update(AzariMod mod) {
        nag -= Time.delta;
        if ((check -= Time.delta) > 0f) return;
        check = 20f;
        Player now = current(mod.companion);

        if (now != holder) {
            Player before = holder;
            holder = now;
            if (now != null) react(mod, now);
            else mod.talker.report("leashOff", name(before));
        } else if (now != null && nag <= 0f && mod.bond.levelOf(now) < 2) {
            react(mod, now);
        }
    }

    private void react(AzariMod mod, Player who) {
        nag = 60f * 100f;
        String[] ids = {"leashAngry", "leashGrumpy", "leashCalm", "leashHappy"};
        mod.talker.report(ids[mod.bond.levelOf(who)], name(who));
    }

    public static String name(Player p) {
        String n = p == null ? "" : arc.util.Strings.stripColors(p.name).trim();
        return n.isEmpty() ? "друг" : n;
    }
}
