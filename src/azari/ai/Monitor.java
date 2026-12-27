package azari.ai;

import arc.Core;
import arc.math.Mathf;
import arc.math.geom.Position;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.world.blocks.defense.turrets.Turret;
import mindustry.world.blocks.production.Drill;
import mindustry.world.blocks.production.GenericCrafter;
import mindustry.world.meta.BlockStatus;

import static mindustry.Vars.*;

/**
 * Долгое наблюдение: раз в две секунды отмечает, что из увиденного работает.
 * Короткая пауза завода — не простой: выводы делаются только по истории.
 */
public class Monitor {
    /** Сколько замеров подряд нужно, чтобы назвать что-то проблемой: минута, 20 с, 8 с. */
    private static final int STALLED = 30, EMPTY = 10, HURT = 4;
    private static final int MEMORY = 180;

    private static class Stat {
        int samples, working, idle, empty, hurt;
        boolean starved;
    }

    private final ObjectMap<Building, Stat> stats = new ObjectMap<>();
    public final Economy economy = new Economy();
    /** Замеров всего (по 2 секунды). */
    public int watched;

    public void reset() {
        stats.clear();
        economy.reset();
        watched = 0;
    }

    private static boolean producer(Building b) {
        return b instanceof Drill.DrillBuild || b.block instanceof GenericCrafter;
    }

    public void sample(Team team, Position eyes) {
        watched++;
        economy.sample(team, eyes);
        for (Building b : team.data().buildings) {
            if (!b.isValid() || !Scanner.sees(eyes, b.x, b.y)) continue;
            boolean turret = b instanceof Turret.TurretBuild;
            if (!turret && !producer(b) && !b.damaged() && !stats.containsKey(b)) continue;
            Stat s = stats.get(b, Stat::new);
            s.hurt = b.damaged() ? s.hurt + 1 : 0;
            if (turret) s.empty = ((Turret.TurretBuild) b).hasAmmo() ? 0 : s.empty + 1;
            if (!producer(b) || !b.enabled) continue;
            boolean works = b instanceof Drill.DrillBuild d ? d.lastDrillSpeed > 0f : b.efficiency > 0f;
            s.samples++;
            if (works) {
                s.working++;
                s.idle = 0;
            } else {
                s.idle++;
                s.starved = b.status() == BlockStatus.noInput;
            }
            // старые наблюдения постепенно забываются
            if (s.samples >= MEMORY) {
                s.samples /= 2;
                s.working /= 2;
            }
        }
        if (watched % 30 == 0) for (Building b : stats.keys().toSeq()) if (!b.isValid()) stats.remove(b);
    }

    public boolean stalled(Building b) {
        Stat s = stats.get(b);
        return s != null && s.idle >= STALLED;
    }

    public boolean empty(Building b) {
        Stat s = stats.get(b);
        return s != null && s.empty >= EMPTY;
    }

    public boolean hurt(Building b) {
        Stat s = stats.get(b);
        return s != null && s.hurt >= HURT;
    }

    /** Отчёт об эффективности или null, если наблюдать было не за чем. */
    public String report(int problemsShown) {
        float drills = 0, factories = 0;
        int drillCount = 0, factoryCount = 0, emptyTurrets = 0;
        Seq<Building> weak = new Seq<>();
        for (var e : stats) {
            Building b = e.key;
            Stat s = e.value;
            if (!b.isValid()) continue;
            if (s.empty >= EMPTY) emptyTurrets++;
            if (s.samples < 15) continue;
            float share = s.working / (float) s.samples;
            if (b instanceof Drill.DrillBuild) {
                drills += share;
                drillCount++;
            } else {
                factories += share;
                factoryCount++;
            }
            if (share < 0.7f) weak.add(b);
        }
        String rates = economy.rates(4, true);
        if (drillCount + factoryCount == 0 && !economy.hasPower() && rates == null) return null;

        // первая строка показывает свежесть отчёта
        var now = java.time.LocalTime.now();
        StringBuilder out = new StringBuilder(Core.bundle.format("azari.report.title",
                String.format("%02d:%02d", now.getHour(), now.getMinute()), state.wave, Math.max(1, watched / 30)));
        if (rates != null) out.append('\n').append(rates);
        if (economy.hasPower()) out.append('\n').append(economy.power());
        if (drillCount > 0) out.append('\n').append(Core.bundle.format("azari.report.drills", Mathf.round(drills * 100 / drillCount), drillCount));
        if (factoryCount > 0) out.append('\n').append(Core.bundle.format("azari.report.factories", Mathf.round(factories * 100 / factoryCount), factoryCount));
        weak.sort(b -> stats.get(b).working / (float) stats.get(b).samples);
        for (int i = 0; i < Math.min(problemsShown, weak.size); i++) {
            Building b = weak.get(i);
            Stat s = stats.get(b);
            out.append('\n').append(Core.bundle.format(s.starved ? "azari.report.starved" : "azari.report.weak",
                    b.block.localizedName, b.tileX(), b.tileY(), Mathf.round(100f * s.working / s.samples)));
        }
        if (weak.isEmpty() && drillCount + factoryCount > 0) out.append('\n').append(Core.bundle.get("azari.report.good"));
        if (emptyTurrets > 0) out.append('\n').append(Core.bundle.format("azari.report.turrets", emptyTurrets));
        // блок «Сообщение» вмещает 400 знаков: режем по целым строкам
        if (out.length() > 400) out.setLength(out.lastIndexOf("\n", 400));
        return out.toString();
    }
}
