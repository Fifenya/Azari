package azari.ai;

import arc.Core;
import arc.math.Mathf;
import arc.math.geom.Position;
import arc.struct.ObjectIntMap;
import arc.struct.ObjectSet;
import arc.struct.Seq;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.type.Item;
import mindustry.world.blocks.power.PowerGraph;

import static mindustry.Vars.*;

/** Приток ресурсов в ядро и состояние энергосетей. */
public class Economy {
    /** Окно для притока: 30 замеров по 2 секунды. */
    private static final int WINDOW = 30;

    private final Seq<ObjectIntMap<Item>> history = new Seq<>();
    /** Последние 15 замеров энергии: {выработка, расход}. */
    private final Seq<float[]> power = new Seq<>();
    /** Энергия в секунду по видимым сетям. */
    public float produced, needed, stored, capacity;
    /** Сколько замеров подряд энергии не хватает. */
    private int shortage;

    public void reset() {
        history.clear();
        power.clear();
        produced = needed = stored = capacity = 0f;
        shortage = 0;
    }

    public void sample(Team team, Position eyes) {
        // игра считает доставки только для команды по умолчанию
        if (team == state.rules.defaultTeam) {
            ObjectIntMap<Item> now = new ObjectIntMap<>();
            for (var e : state.stats.coreItemCount) now.put(e.key, e.value);
            history.add(now);
            if (history.size > WINDOW + 1) history.remove(0);
        }

        ObjectSet<PowerGraph> graphs = new ObjectSet<>();
        for (Building b : team.data().buildings) {
            if (b.power != null && Scanner.sees(eyes, b.x, b.y)) graphs.add(b.power.graph);
        }
        float made = 0f, used = 0f;
        stored = capacity = 0f;
        for (PowerGraph g : graphs) {
            made += g.getLastPowerProduced() * 60f;
            used += g.getLastPowerNeeded() * 60f;
            stored += g.getLastPowerStored();
            capacity += g.getLastCapacity();
        }
        // батареи с запасом ещё не дефицит
        shortage = used > made * 1.02f && stored < used * 2f ? shortage + 1 : 0;
        // показываем среднее: заводы берут ток рывками
        power.add(new float[]{made, used});
        if (power.size > 15) power.remove(0);
        produced = needed = 0f;
        for (float[] p : power) {
            produced += p[0] / power.size;
            needed += p[1] / power.size;
        }
    }

    public boolean hasPower() {
        return needed > 0.01f || produced > 0.01f;
    }

    /** Нехватка держится не меньше 20 секунд. */
    public boolean powerShort() {
        return shortage >= 10;
    }

    public int satisfaction() {
        return needed <= 0.01f ? 100 : Mathf.round(Mathf.clamp(produced / needed) * 100f);
    }

    /** Приток по конвейерам в секунду, самые крупные первыми; null, пока не накопилось наблюдений. */
    public String rates(int limit, boolean titled) {
        if (history.size < 4) return null;
        ObjectIntMap<Item> first = history.first(), last = history.peek();
        float seconds = (history.size - 1) * 2f;
        Seq<Item> items = content.items().select(i -> last.get(i) > first.get(i));
        items.sort(i -> first.get(i) - last.get(i));
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < Math.min(limit, items.size); i++) {
            Item item = items.get(i);
            float rate = (last.get(item) - first.get(item)) / seconds;
            out.append(i == 0 ? "" : ", ").append(item.localizedName).append(' ').append(arc.util.Strings.fixed(rate, 1));
        }
        return out.length() == 0 ? Core.bundle.get("azari.rates.none") : Core.bundle.format(titled ? "azari.rates.perSecond" : "azari.rates.short", out);
    }

    public String power() {
        if (!hasPower()) return Core.bundle.get("azari.power.none");
        String text = Core.bundle.format("azari.power.line", Mathf.round(produced), Mathf.round(needed), satisfaction());
        if (capacity > 0f) text += Core.bundle.format("azari.power.battery", Mathf.round(100f * stored / capacity));
        return text;
    }
}
