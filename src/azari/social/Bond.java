package azari.social;

import arc.Core;
import arc.struct.ObjectMap;
import mindustry.gen.Player;

import static mindustry.Vars.*;

/**
 * Отношения с игроками. Мера — секунды, проведённые вместе, плюс похвала и обиды.
 * Свою меру каждый хранит у себя (это отношение «его» Азари); на сервере она сообщается хосту.
 */
public class Bond {
    private static final String KEY = "azari-bond";
    /** Пороги уровней в секундах: 10 минут, 1 час, 5 часов. */
    private static final int[] LEVELS = {600, 3600, 18000};
    private static final float MAX = 1_000_000f;

    /** Присланное гостями, по uuid. */
    private final ObjectMap<String, Float> guests = new ObjectMap<>();

    public static int level(float seconds) {
        int level = 0;
        while (level < LEVELS.length && seconds >= LEVELS[level]) level++;
        return level;
    }

    /** Отношение «своей» Азари к хозяину этого компьютера. */
    public float own() {
        return Core.settings.getFloat(KEY, 0f);
    }

    /** При первом запуске 1.4 прошлая игра не пропадает: опыт переводится во время. */
    public void seed(int xp) {
        if (!Core.settings.has(KEY)) Core.settings.put(KEY, xp * 6f);
    }

    public void addOwn(float seconds) {
        Core.settings.put(KEY, Math.max(0f, Math.min(MAX, own() + seconds)));
    }

    private boolean isOwner(Player p) {
        return p == null || p == player;
    }

    public float of(Player p) {
        return isOwner(p) ? own() : guests.get(p.uuid(), 0f);
    }

    public int levelOf(Player p) {
        return level(of(p));
    }

    public void received(Player p, float seconds) {
        if (Float.isNaN(seconds)) return;
        guests.put(p.uuid(), Math.max(0f, Math.min(MAX, seconds)));
    }

    /** Изменить отношение после поступка; гостю изменение отправляется, чтобы сохранилось у него. */
    public void change(Player p, float seconds) {
        if (isOwner(p)) addOwn(seconds);
        else {
            received(p, of(p) + seconds);
            Net.sendDelta(p, seconds);
        }
    }
}
