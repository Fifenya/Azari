package azari.ai;

import arc.math.Mathf;
import arc.struct.Seq;
import arc.util.Time;
import azari.AzariMod;
import azari.Skill;
import azari.Task;
import mindustry.content.Fx;
import mindustry.content.Items;
import mindustry.entities.Units;
import mindustry.entities.units.AIController;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Teams;
import mindustry.gen.*;
import mindustry.type.Item;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.defense.turrets.ItemTurret;

import static mindustry.Vars.*;

/** Тело компаньона: выбирает дело (правила срочности × мнение сети) и выполняет его. */
public class AzariAI extends AIController {
    /** Запас в ядре, ниже которого Азари не берёт патроны. */
    private static final int RESERVE = 50;

    public Task task = Task.follow;
    /** То, на что Азари сейчас смотрит. */
    public Building focus;

    private float thinkTime, mineSearchTime, workTime;
    private Tile ore;
    private Item oreItem;

    @Override
    public void updateMovement() {
        AzariMod mod = AzariMod.instance;
        if (mod == null || AzariMod.stopped) return;

        if ((thinkTime -= Time.delta) <= 0f) {
            thinkTime = 180f;
            think(mod);
        }

        if (focus != null && !focus.isValid()) focus = null;
        if (task != Task.supply) unit.mineTile = null;
        if (task != Task.rebuild) unit.clearBuilding();
        if (task != Task.fight) unit.controlWeapons(false);

        // груз, не нужный для нового дела, возвращается в ядро
        if (task != Task.supply && task != Task.ammo && unit.stack.amount > 0) deposit();

        switch (task) {
            case production -> watch(mod.scanner.stalled);
            case defense -> watch(mod.scanner.emptyTurrets.any() ? mod.scanner.emptyTurrets : mod.scanner.damaged);
            case supply -> supply(mod);
            case ammo -> ammo(mod);
            case repair -> repair(mod);
            case rebuild -> rebuild(mod);
            case fight -> fight(mod);
            default -> follow();
        }

        if (!unit.moving()) unit.lookAt(unit.prefRotation());
        faceMovement();
    }

    @Override
    public void updateTargeting() {
        // оружием управляет только дело «бой»
        if (task == Task.fight) updateWeapons();
    }

    @Override
    public float prefSpeed() {
        AzariMod mod = AzariMod.instance;
        return unit.speed() * (1f + (mod == null ? 0 : mod.progress.of(Skill.swift)) * 0.2f);
    }

    /** Насколько дело нужно прямо сейчас, 0 — делать нечего. */
    public float urgency(AzariMod mod, Task t) {
        Scanner s = mod.scanner;
        Teams.TeamData data = unit.team.data();
        return switch (t) {
            case production -> s.stalled.any() ? 0.6f + Mathf.clamp(s.stalled.size / 10f) * 0.4f : 0f;
            case defense -> s.emptyTurrets.any() || s.damaged.any() ? 0.6f + Mathf.clamp(s.enemies / 5f + s.waveClose()) * 0.4f : 0f;
            case supply -> unit.closestCore() != null && neededOre() != null ? 0.45f : 0f;
            case ammo -> s.hungryTurrets.any() ? 0.8f + (s.emptyTurrets.any() ? 0.4f : 0f) : 0f;
            case repair -> s.damaged.any() ? 0.9f : 0f;
            case rebuild -> data.plans.isEmpty() || unit.closestCore() == null ? 0f : 0.7f;
            case fight -> enemyNear(mod) != null ? 1.3f : 0f;
            case follow -> 0.25f;
        };
    }

    private void think(AzariMod mod) {
        mod.scanner.scan(unit.team);
        Task best = Task.follow;
        if (!mod.stayClose) {
            float[] mood = mod.progress.brain.predict(mod.observer.features(unit.team, mod.scanner));
            float bestScore = 0f;
            for (Task t : Task.values()) {
                if (!mod.progress.can(t)) continue;
                float score = urgency(mod, t) * (0.35f + mood[t.ordinal()]) * (t == task ? 1.15f : 1f);
                if (score > bestScore) {
                    bestScore = score;
                    best = t;
                }
            }
        }
        if (best != task) {
            task = best;
            focus = null;
        }
    }

    private void follow() {
        focus = null;
        Unit p = !headless && player != null && !player.dead() && player.team() == unit.team ? player.unit() : null;
        if (p != null) moveTo(p, 48f, 40f);
        else if (unit.closestCore() != null) moveTo(unit.closestCore(), 60f, 40f);
    }

    private void watch(Seq<Building> list) {
        if (focus == null || !list.contains(focus)) {
            focus = list.min(b -> unit.dst2(b));
            if (focus != null) AzariMod.instance.noticed(focus, task);
        }
        if (focus == null) follow();
        else moveTo(focus, 32f, 40f);
    }

    private void supply(AzariMod mod) {
        Building core = unit.closestCore();
        if (core == null) return;
        int capacity = 10 * Math.max(1, mod.progress.of(Skill.supply));

        if (unit.stack.amount >= capacity || (unit.stack.amount > 0 && unit.stack.item != oreItem)) {
            unit.mineTile = null;
            moveTo(core, 40f, 30f);
            if (unit.within(core, 80f)) {
                deposit();
                mod.reward(Task.supply, 2);
            }
            return;
        }

        if ((mineSearchTime -= Time.delta) <= 0f || ore == null) {
            mineSearchTime = 120f;
            oreItem = neededOre();
            ore = oreItem == null ? null : indexer.findClosestOre(core.x, core.y, oreItem);
        }
        if (ore == null) return;

        moveTo(ore, unit.type.mineRange / 2f, 20f);
        if (unit.within(ore, unit.type.mineRange) && unit.validMine(ore)) unit.mineTile = ore;
    }

    /** Чего в ядре меньше всего: медь или свинец. */
    private Item neededOre() {
        Building core = unit.closestCore();
        if (core == null) return null;
        Item best = null;
        for (Item item : new Item[]{Items.copper, Items.lead}) {
            if (!indexer.hasOre(item) || core.acceptStack(item, 1, unit) == 0) continue;
            if (best == null || core.items.get(item) < core.items.get(best)) best = item;
        }
        return best;
    }

    private void ammo(AzariMod mod) {
        Building core = unit.closestCore();
        if (core == null) return;
        if (!(focus instanceof ItemTurret.ItemTurretBuild) || !mod.scanner.hungryTurrets.contains(focus)) {
            focus = mod.scanner.hungryTurrets.min(b -> (mod.scanner.emptyTurrets.contains(b) ? 0f : 1e9f) + unit.dst2(b));
        }
        if (!(focus instanceof ItemTurret.ItemTurretBuild turret)) {
            follow();
            return;
        }
        ItemTurret block = (ItemTurret) turret.block;

        if (unit.stack.amount > 0 && block.ammoTypes.containsKey(unit.stack.item)) {
            moveTo(turret, 24f, 30f);
            if (unit.within(turret, 60f)) {
                int amount = turret.acceptStack(unit.stack.item, unit.stack.amount, unit);
                if (amount > 0) {
                    turret.handleStack(unit.stack.item, amount, unit);
                    unit.stack.amount -= amount;
                    mod.reward(Task.ammo, 2);
                }
                mod.scanner.hungryTurrets.remove(turret);
                focus = null;
            }
            return;
        }

        if (unit.stack.amount > 0) deposit();
        moveTo(core, 40f, 30f);
        if (!unit.within(core, 80f)) return;

        Item best = null;
        for (Item item : block.ammoTypes.keys()) {
            if (core.items.get(item) > RESERVE && (best == null || core.items.get(item) > core.items.get(best))) best = item;
        }
        if (best == null) { // нечем заряжать: не зацикливаемся на этой турели
            mod.scanner.hungryTurrets.clear();
            focus = null;
            thinkTime = 0f;
            return;
        }
        int take = Math.min(10 * Math.max(1, mod.progress.of(Skill.ammo)), core.items.get(best) - RESERVE);
        core.items.remove(best, take);
        unit.stack.set(best, take);
    }

    private void repair(AzariMod mod) {
        if (focus == null || !focus.damaged()) {
            if (focus != null) mod.reward(Task.repair, 2);
            focus = mod.scanner.damaged.min(b -> b.isValid() && b.damaged(), b -> unit.dst2(b));
        }
        if (focus == null) {
            follow();
            return;
        }
        moveTo(focus, 40f, 30f);
        if (unit.within(focus, 70f + focus.hitSize()) && !focus.isHealSuppressed()) {
            float share = 0.04f * mod.progress.of(Skill.repair) / 60f;
            focus.heal(focus.maxHealth * share * Time.delta);
            if ((workTime += Time.delta) >= 30f) {
                workTime = 0f;
                Fx.healBlockFull.at(focus.x, focus.y, 0f, mindustry.graphics.Pal.heal, focus.block);
            }
        }
    }

    private void rebuild(AzariMod mod) {
        Teams.TeamData data = unit.team.data();
        if (unit.plans.isEmpty()) {
            int limit = mod.progress.of(Skill.rebuild) * 2;
            for (int i = 0; i < data.plans.size && unit.plans.size < limit; i++) {
                Teams.BlockPlan plan = data.plans.get(i);
                if (Build.validPlace(plan.block, unit.team, plan.x, plan.y, plan.rotation)) {
                    unit.addBuild(new BuildPlan(plan.x, plan.y, plan.rotation, plan.block, plan.config));
                }
            }
        }
        BuildPlan current = unit.buildPlan();
        if (current == null) {
            follow();
            return;
        }
        unit.updateBuilding = true;
        if (current.tile() != null && current.tile().build != null && current.tile().block() == current.block) {
            unit.plans.removeFirst();
            mod.reward(Task.rebuild, 2);
            return;
        }
        moveTo(current.tile(), unit.type.buildRange - 40f, 20f);
    }

    private Teamc enemyNear(AzariMod mod) {
        float range = (20 + 10 * mod.progress.of(Skill.fight)) * tilesize;
        return Units.closestTarget(unit.team, unit.x, unit.y, range, Unitc::isValid, b -> false);
    }

    private void fight(AzariMod mod) {
        Teamc enemy = enemyNear(mod);
        if (enemy == null) {
            unit.controlWeapons(false);
            follow();
            return;
        }
        target = enemy;
        moveTo(enemy, unit.type.range * 0.75f, 30f);
        unit.lookAt(enemy);
    }

    private void deposit() {
        Building core = unit.closestCore();
        if (core == null || unit.stack.amount <= 0) return;
        int amount = core.acceptStack(unit.stack.item, unit.stack.amount, unit);
        if (amount > 0) Call.transferItemTo(unit, unit.stack.item, amount, unit.x, unit.y, core);
        unit.clearItem();
    }
}
