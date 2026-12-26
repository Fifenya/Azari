package azari.ai;

import arc.math.Mathf;
import azari.Task;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.world.Block;
import mindustry.type.Category;

import java.util.Arrays;

import static mindustry.Vars.player;

/**
 * Наблюдает за игроком. Раз в окно превращает «что ты делал» в урок для сети:
 * вход — состояние базы, ответ — чем занялся игрок в этой обстановке.
 */
public class Observer {
    private boolean builtProduction, builtDefense, mined, shot;
    /** Что игрок делал в прошлом окне (часть входов сети). */
    private boolean wasProduction, wasDefense, wasMining, wasShooting;

    public void reset() {
        builtProduction = builtDefense = mined = shot = false;
        wasProduction = wasDefense = wasMining = wasShooting = false;
    }

    public void built(Block block) {
        if (block.category == Category.turret || block.category == Category.defense) builtDefense = true;
        else builtProduction = true;
    }

    /** Вызывается каждый кадр. */
    public void watch() {
        if (player == null || player.dead()) return;
        Unit u = player.unit();
        if (u.mineTile != null) mined = true;
        if (u.isShooting && !u.activelyBuilding()) shot = true;
    }

    public float[] features(Team team, Scanner scan) {
        Building core = team.core();
        float stock = 0f, health = 0f;
        if (core != null) {
            stock = Mathf.clamp((core.items.get(mindustry.content.Items.copper) + core.items.get(mindustry.content.Items.lead)) / 1000f);
            health = 1f - Mathf.clamp(core.healthf());
        }
        return new float[]{
            stock,
            Mathf.clamp(scan.stalled.size / (float) Math.max(1, scan.producers)),
            Mathf.clamp(scan.emptyTurrets.size / (float) Math.max(1, scan.turrets)),
            Mathf.clamp(scan.damaged.size * 5f / Math.max(1, scan.total)),
            Mathf.clamp(scan.enemies / 10f),
            scan.waveClose(),
            wasProduction ? 1f : 0f,
            wasDefense ? 1f : 0f,
            wasMining ? 1f : 0f,
            wasShooting ? 1f : 0f,
            Mathf.clamp(team.data().plans.size / 10f),
            health
        };
    }

    /** Закрывает окно наблюдения. Возвращает false, если учиться было не на чем. */
    public boolean finishWindow(Brain brain, float[] features) {
        boolean active = builtProduction || builtDefense || mined || shot;
        float[] target = new float[Brain.OUTPUTS], weight = new float[Brain.OUTPUTS];

        if (active) {
            Arrays.fill(weight, 0.25f); // то, чем игрок не занимался, — слабый «минус»
            if (builtProduction) set(target, weight, Task.production, Task.supply);
            if (builtDefense) set(target, weight, Task.defense, Task.ammo, Task.repair);
            if (mined) set(target, weight, Task.supply);
            if (shot) set(target, weight, Task.fight, Task.ammo);
            brain.learn(features, target, weight);
        }

        wasProduction = builtProduction;
        wasDefense = builtDefense;
        wasMining = mined;
        wasShooting = shot;
        builtProduction = builtDefense = mined = shot = false;
        return active;
    }

    private static void set(float[] target, float[] weight, Task... tasks) {
        for (Task t : tasks) {
            target[t.ordinal()] = 1f;
            weight[t.ordinal()] = 1f;
        }
    }
}
