package azari.ai;

import arc.struct.Seq;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.world.blocks.defense.turrets.ItemTurret;
import mindustry.world.blocks.defense.turrets.Turret;
import mindustry.world.blocks.production.Drill;
import mindustry.world.blocks.production.GenericCrafter;
import mindustry.world.meta.BlockStatus;

import static mindustry.Vars.*;

/** Осмотр базы: что стоит, где нет патронов, что повреждено. */
public class Scanner {
    public final Seq<Building> stalled = new Seq<>(), emptyTurrets = new Seq<>(), hungryTurrets = new Seq<>(), damaged = new Seq<>();
    public int producers, turrets, total, enemies;

    public void scan(Team team) {
        stalled.clear();
        emptyTurrets.clear();
        hungryTurrets.clear();
        damaged.clear();
        producers = turrets = total = 0;

        for (Building b : team.data().buildings) {
            if (!b.isValid()) continue;
            total++;
            if (b.damaged()) damaged.add(b);

            if (b instanceof Drill.DrillBuild drill) {
                producers++;
                if (drill.dominantItem == null || b.status() == BlockStatus.noInput || b.status() == BlockStatus.noOutput) stalled.add(b);
            } else if (b.block instanceof GenericCrafter) {
                producers++;
                if (b.efficiency <= 0f && b.enabled) stalled.add(b);
            } else if (b instanceof Turret.TurretBuild turret) {
                turrets++;
                if (!turret.hasAmmo()) emptyTurrets.add(b);
                if (b instanceof ItemTurret.ItemTurretBuild item && item.totalAmmo < ((ItemTurret) b.block).maxAmmo / 2) hungryTurrets.add(b);
            }
        }

        enemies = 0;
        mindustry.gen.Groups.unit.each(u -> {
            if (u.team != team && u.team != Team.derelict && u.isValid()) enemies++;
        });
    }

    /** 0..1: насколько близко следующая волна. */
    public float waveClose() {
        if (!state.rules.waves || !state.rules.waveTimer || state.rules.waveSpacing <= 0) return 0f;
        return 1f - Math.min(1f, Math.max(0f, state.wavetime / state.rules.waveSpacing));
    }
}
