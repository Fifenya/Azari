package azari.ai;

import arc.math.Mathf;
import arc.math.geom.Point2;
import arc.math.geom.Vec2;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import arc.util.Time;
import azari.AzariMod;
import azari.Content;
import azari.Look;
import azari.Mode;
import azari.Tiers;
import azari.Upgrader;
import azari.Skill;
import azari.Task;
import mindustry.content.Blocks;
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

    /** Чем занята в свободное время. */
    public enum Pastime { stroll, explore, visit, rest, follow, build }

    public final Builder builder = new Builder();
    private Builder.Project project;
    private float buildCooldown = 60f * 20f, stuckTime, reportCooldown = 60f * 8f;
    /** Когда о какой постройке уже говорили. */
    private final ObjectMap<Building, Long> reported = new ObjectMap<>();
    /** О чём был последний доклад: к нему относятся «молодец» и «не то». */
    public Task lastReport;
    /** Последний отчёт о производстве. */
    public String analysis = "";
    private String lastFacts = "";
    private long lastAnalysis;
    private int reportPos = -1;
    /** Стройка по просьбе важнее прочих дел. */
    private boolean ordered;
    /** Работа по просьбе (ремонт, патроны) и сколько ещё её делать. */
    private Task orderTask;
    private float orderTime;
    /** За кем идёт (null — за хозяином). */
    private Player leader;
    /** Реконструктор, в который она сейчас летит. */
    public Upgrader.UpgraderBuild upgrading;
    private float upgradeTime, upgradeCheck = 60f * 15f;
    private long waitSaid, powerSaid;
    /** Когда составлен последний отчёт. */
    public long analysedAt;
    private Factory factory;

    public final Mind mind = new Mind();
    public Pastime pastime = Pastime.stroll;

    private float thinkTime, mineSearchTime, workTime, pastimeTime, followTime;
    private final Vec2 goal = new Vec2();
    private boolean arrived;
    /** Личное пространство: ближе этого к игроку не подлетает. */
    private static final float SPACE = 72f;
    private float side;
    private boolean moving;
    private final Vec2 safe = new Vec2(), step = new Vec2();
    /** До этого времени подносить нечего: в ядре только запас. */
    private long noAmmoUntil;
    private Tile ore;
    private Item oreItem;

    @Override
    public void updateMovement() {
        AzariMod mod = AzariMod.instance;
        if (mod == null || AzariMod.stopped) return;

        mind.update(Time.delta / 60f, task != Task.follow, task == Task.follow && pastime == Pastime.rest);
        pastimeTime -= Time.delta;
        if (followTime > 0f && (followTime -= Time.delta) <= 0f) {
            thinkTime = 0f;
            mod.talker.say(mod.talker.line("followDone"));
        }

        buildCooldown -= Time.delta;
        if ((upgradeCheck -= Time.delta) <= 0f) {
            upgradeCheck = 60f * 5f;
            lookForUpgrade(mod);
        }
        if (upgrading != null && mod.leash.holder == null) {
            upgrade(mod);
            return;
        }
        if ((reportCooldown -= Time.delta) <= 0f) report(mod);

        orderTime -= Time.delta;

        // на поводке у малознакомого вырывается
        Player holder = mod.leash.holder;
        if (holder != null && holder.unit() != null && mod.bond.levelOf(holder) == 0) {
            unit.mineTile = null;
            unit.clearBuilding();
            unit.controlWeapons(false);
            vec.set(unit).sub(holder.unit()).setLength(prefSpeed());
            if (vec.len() > 0.01f) unit.movePref(vec);
            faceMovement();
            return;
        }

        if ((thinkTime -= Time.delta) <= 0f) {
            thinkTime = 180f;
            think(mod);
        }

        if (focus != null && !focus.isValid()) focus = null;
        if (task != Task.supply) unit.mineTile = null;
        if (task != Task.rebuild && !(task == Task.follow && !following() && pastime == Pastime.build)) unit.clearBuilding();
        if (task != Task.fight) unit.controlWeapons(false);

        // груз, не нужный для нового дела, возвращается в ядро
        if (task != Task.supply && task != Task.ammo && unit.stack.amount > 0) deposit();

        switch (task) {
            case supply -> supply(mod);
            case ammo -> ammo(mod);
            case repair -> repair(mod);
            case rebuild -> rebuild(mod);
            case fight -> fight(mod);
            default -> freeTime(mod);
        }

        // поворачивается по движению, только когда действительно летит: на малой скорости это дрожь
        if (unit.vel.len() > 0.4f) faceMovement();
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
            // надзор — это доклад в чат, а не дежурство возле проблемы
            case production, defense -> 0f;
            case supply -> !state.rules.infiniteResources && unit.closestCore() != null && neededOre() != null ? 0.45f : 0f;
            case ammo -> Time.millis() >= noAmmoUntil && s.hungryTurrets.any() ? 0.8f + (s.emptyTurrets.any() ? 0.4f : 0f) : 0f;
            case repair -> s.damaged.any() ? 0.9f : 0f;
            case rebuild -> unit.closestCore() != null && seesPlan(data) ? 0.7f : 0f;
            // в PvP не воюет за игрока
            case fight -> !state.rules.pvp && enemyNear(mod) != null ? 1.3f : 0f;
            case follow -> 0.25f;
        };
    }

    private boolean seesPlan(Teams.TeamData data) {
        for (int i = 0; i < data.plans.size; i++) {
            Teams.BlockPlan plan = data.plans.get(i);
            if (Scanner.sees(unit, plan.x * tilesize, plan.y * tilesize)) return true;
        }
        return false;
    }

    private void think(AzariMod mod) {
        mod.scanner.scan(unit.team, unit);
        Task best = Task.follow;
        if (mod.leash.holder != null) {
            // на поводке идёт за держащим
        } else if (orderTask != null && orderTime > 0f && urgency(mod, orderTask) > 0f) {
            best = orderTask;
        } else if (followTime <= 0f) {
            float[] mood = mod.progress.brain.predict(mod.observer.features(unit.team, mod.scanner));
            // свои желания: устала, соскучилась или стало любопытно
            float bestScore = mind.energy < 0.15f || (pastime == Pastime.rest && mind.energy < 0.9f) ? 1.2f
                    : project != null ? (ordered ? 5f : 0.75f) : mind.social >= 1f ? 0.7f : mind.curiosity >= 1f ? 0.55f : 0.15f;
            for (Task t : Task.values()) {
                if (t == Task.follow || !mod.progress.can(t)) continue;
                float score = urgency(mod, t) * (0.35f + mood[t.ordinal()]) * (t == task ? 1.15f : Mathf.random(0.85f, 1.1f));
                if (score > bestScore) {
                    bestScore = score;
                    best = t;
                }
            }
        }
        if (best != task) {
            task = best;
            focus = null;
            pastimeTime = 0f;
        }
    }

    /** Игрок зовёт с собой. Уставшая откажется. */
    public boolean askFollow(Player who) {
        if (mind.energy < 0.15f) return false;
        leader = who;
        orderTask = null;
        if (project != null) stopProject();
        followTime = 60f * 150f;
        thinkTime = 0f;
        return true;
    }

    public void release() {
        followTime = 0f;
        pastimeTime = 0f;
        thinkTime = 0f;
    }

    public boolean following() {
        return followTime > 0f;
    }

    /** Что она сейчас делает, словами. */
    public String describe() {
        return task != Task.follow ? task.title().toLowerCase() : arc.Core.bundle.get("azari.pastime." + (following() ? Pastime.follow : pastime).name());
    }

    /** Ремонт или патроны по просьбе: даже без навыка, но неспешно. */
    public boolean order(AzariMod mod, Task t) {
        mod.scanner.scan(unit.team, unit);
        if (urgency(mod, t) <= 0f) return false;
        followTime = 0f;
        orderTask = t;
        orderTime = 60f * 60f;
        task = t;
        focus = null;
        thinkTime = 180f;
        return true;
    }

    /** Расчёт и начало добычи по просьбе. */
    public Builder.MinePlan mine(AzariMod mod, Item item) {
        Builder.MinePlan plan = builder.mine(unit, item);
        if (plan.project != null) begin(mod, plan.project);
        return plan;
    }

    public boolean buildTurret(AzariMod mod) {
        Builder.Project turret = builder.requestedTurret(unit);
        if (turret == null) return false;
        begin(mod, turret);
        return true;
    }

    private Factory factory() {
        if (factory == null) factory = new Factory(builder);
        return factory;
    }

    public Factory.Result produce(AzariMod mod, Item item) {
        return run(mod, factory().produce(unit, item));
    }

    public Factory.Result power(AzariMod mod) {
        return run(mod, factory().power(unit));
    }

    public Factory.Result liquid(AzariMod mod, mindustry.type.Liquid liquid) {
        return run(mod, factory().liquid(unit, liquid));
    }

    /** Улучшение конвейеров по просьбе; в result.detail — сколько штук. */
    public Factory.Result upgradeBelts(AzariMod mod) {
        Factory.Result result = factory().upgradeBelts(unit, 200, b -> true);
        if (result.project != null) result.detail = String.valueOf(result.project.left.size);
        return run(mod, result);
    }

    private Factory.Result run(AzariMod mod, Factory.Result result) {
        if (result.project != null) begin(mod, result.project);
        return result;
    }

    private void lookForUpgrade(AzariMod mod) {
        int next = mod.progress.tier + 1;
        if (upgrading != null || next > Content.TIERS || !Tiers.lacking(mod.progress, next).isEmpty()) return;
        Upgrader.UpgraderBuild found = null, waiting = null;
        for (Building b : unit.team.data().buildings) {
            if (!(b instanceof Upgrader.UpgraderBuild u) || ((Upgrader) b.block).tier != next) continue;
            if (u.ready()) found = u;
            else waiting = u;
        }
        if (found != null) {
            upgrading = found;
            upgradeTime = 0f;
            stopProject();
            unit.mineTile = null;
            unit.controlWeapons(false);
            mod.talker.report("upgradeGo", next);
        } else if (waitSaid == 0L || Time.timeSinceMillis(waitSaid) > 10 * 60 * 1000L) {
            // напоминает редко: чего ждёт реконструктор или что его ещё нет
            waitSaid = Time.millis();
            String lack = waiting != null ? waiting.lacking() : Content.reconstructors[next - 2].localizedName;
            mod.talker.report("upgradeWait", next, lack);
        }
    }

    private void upgrade(AzariMod mod) {
        if (!upgrading.isValid() || !upgrading.ready()) {
            upgrading = null;
            return;
        }
        if (!unit.within(upgrading, 6f)) {
            moveTo(upgrading, 1f, 30f);
            faceMovement();
            return;
        }
        unit.vel.scl(0.8f);
        unit.rotation += 6f * Time.delta;
        if (Mathf.chanceDelta(0.2)) Look.work.at(upgrading.x + Mathf.range(10f), upgrading.y + Mathf.range(10f));
        if ((upgradeTime += Time.delta) >= 60f * 4f) {
            upgrading.spend();
            upgrading = null;
            mod.evolve();
        }
    }

    private void begin(AzariMod mod, Builder.Project next) {
        unit.clearBuilding();
        project = next;
        ordered = true;
        followTime = 0f;
        orderTask = null;
        task = Task.follow;
        startProject(mod);
    }

    private Unit friend() {
        if (mod().leash.holder != null) return mod().leash.holder.unit();
        if (following() && leader != null && leader.isAdded() && leader.unit() != null) return leader.unit();
        return !headless && player != null && !player.dead() && player.team() == unit.team ? player.unit() : null;
    }

    private void freeTime(AzariMod mod) {
        focus = null;
        Unit p = friend();
        if (following() || mod.leash.holder != null) {
            arrived = false;
            if (p != null) {
                // стоит, пока держится в удобной полосе; иначе идёт на край личного пространства
                if (unit.within(p, SPACE + 32f)) goTo(unit.x, unit.y);
                else {
                    vec.set(unit).sub(p).setLength(SPACE + 8f).add(p);
                    goTo(vec.x, vec.y);
                }
            }
            return;
        }
        if (pastime == Pastime.build) {
            if (project != null) {
                construct(mod);
                return;
            }
            pastimeTime = 0f;
        }
        if (pastimeTime <= 0f || (pastime == Pastime.stroll && mind.social >= 1f && p != null)) {
            choosePastime(mod, p);
            if (pastime == Pastime.build) return;
        }

        // в гостях держится сбоку от игрока, а не на нём
        if (pastime == Pastime.visit && p != null) goal.trns(side, SPACE).add(p.x, p.y);
        float left = goTo(goal.x, goal.y);

        if (!arrived && left < 32f) {
            arrived = true;
            if (pastime == Pastime.visit) {
                mind.social = 0f;
                mod.talker.remark("visit", 0.5f);
                pastimeTime = Math.min(pastimeTime, 60f * 15f);
            } else if (pastime == Pastime.explore) {
                mind.curiosity = 0f;
                Building seen = indexer.findTile(unit.team, unit.x, unit.y, 80f, b -> true);
                if (seen != null) mod.talker.remark("lookAt", 0.2f, seen.block.localizedName);
            }
        } else if (arrived && !moving) {
            // на месте не замирает: посматривает на игрока или по сторонам
            if (p != null && unit.within(p, 110f)) unit.lookAt(p);
            else unit.lookAt(unit.rotation + Mathf.sin(Time.time / 90f + unit.id, 0.7f, 2f));
        }
    }

    /** Выносит точку за пределы личного пространства игрока и ядра. */
    private void keepClear(Vec2 point) {
        Unit p = friend();
        Building core = unit.closestCore();
        // зоны могут пересекаться, поэтому несколько проходов
        for (int i = 0; i < 6; i++) {
            if (core != null) pushOut(point, core.x, core.y, core.hitSize() / 2f + 44f);
            if (p != null) pushOut(point, p.x, p.y, SPACE - 8f);
        }
    }

    private void pushOut(Vec2 point, float x, float y, float radius) {
        if (!point.within(x, y, radius)) return;
        float dx = point.x - x, dy = point.y - y;
        float angle = dx * dx + dy * dy < 1f ? side : Mathf.angle(dx, dy);
        point.trns(angle, radius + 0.5f).add(x, y);
    }

    /**
     * Единое движение в свободное время: к безопасной точке с плавным торможением.
     * Начинает двигаться издалека, а останавливается вплотную — поэтому не дрожит на границе.
     */
    private float goTo(float x, float y) {
        safe.set(x, y);
        keepClear(safe);
        float distance = unit.dst(safe);
        if (moving && distance < 6f) moving = false;
        else if (!moving && distance > 20f) moving = true;
        if (moving) {
            step.set(safe).sub(unit).setLength(prefSpeed() * Mathf.clamp(distance / 56f, 0.1f, 1f));
            unit.movePref(step);
        }
        return distance;
    }

    private void choosePastime(AzariMod mod, Unit p) {
        arrived = false;
        side = Mathf.random(360f);
        pastimeTime = 60f * Mathf.random(15f, 35f);
        Building core = unit.closestCore();
        boolean initiative = Mode.current().buildsOnHerOwn();
        if (initiative && project == null && buildCooldown <= 0f && core != null && core.items.get(mindustry.content.Items.titanium) >= 300
                && arc.Core.settings.getBool("azari-build", true)) {
            Factory.Result belts = factory().upgradeBelts(unit, 20, b -> builder.mine.contains(b.tile.pos()));
            if (belts.project != null) {
                project = belts.project;
                mod.talker.report("beltUpgrade", project.left.size);
            }
        }
        if (mind.energy >= 0.3f && (project != null || (initiative && buildCooldown <= 0f)) && startProject(mod)) return;
        if (buildCooldown <= 0f) buildCooldown = 60f * 30f; // сейчас строить нечего
        if (mind.energy < 0.5f && core != null) {
            pastime = Pastime.rest;
            pastimeTime = 60f * 40f;
            goal.trns(Mathf.random(360f), core.hitSize() / 2f + 48f).add(core.x, core.y);
            mod.talker.remark("resting", 0.5f);
        } else if (mind.social >= 1f && p != null) {
            pastime = Pastime.visit;
            pastimeTime = 60f * 60f;
        } else if (mind.curiosity >= 1f) {
            pastime = Pastime.explore;
            pastimeTime = 60f * 60f;
            // идёт взглянуть на часть базы, которую сейчас не видно, но не на край света
            Seq<Building> far = unit.team.data().buildings.select(b -> !Scanner.sees(unit, b.x, b.y) && unit.within(b, 150f * tilesize));
            if (far.any()) goal.set(far.random());
            else randomGoal(core, 40f);
        } else {
            pastime = Pastime.stroll;
            randomGoal(core, 25f);
        }
    }

    private void randomGoal(Building core, float tiles) {
        float x = core == null ? unit.x : core.x, y = core == null ? unit.y : core.y;
        goal.set(Mathf.clamp(x + Mathf.range(tiles * tilesize), 0f, world.unitWidth()), Mathf.clamp(y + Mathf.range(tiles * tilesize), 0f, world.unitHeight()));
    }

    private AzariMod mod() {
        return AzariMod.instance;
    }

    /** Заметила проблему — сказала в чат и занимается своим дальше. */
    private void report(AzariMod mod) {
        reportCooldown = 60f * 5f;
        analyse(mod, false);
        var economy = mod.monitor.economy;
        if (mod.progress.can(Task.production) && economy.powerShort() && Time.timeSinceMillis(powerSaid) > 5 * 60 * 1000L) {
            powerSaid = Time.millis();
            lastReport = Task.production;
            mod.talker.report("powerLow", economy.satisfaction());
            reportCooldown = 60f * 30f;
            return;
        }
        if (!mod.progress.can(Task.defense)) return;
        mod.scanner.scan(unit.team, unit);

        Building found = fresh(mod.scanner.damaged.select(mod.monitor::hurt));
        if (found == null) found = fresh(mod.scanner.emptyTurrets.select(mod.monitor::empty));
        if (found == null) return;

        reported.put(found, Time.millis());
        lastReport = Task.defense;
        mod.noticed(found);
        mod.talker.report(found.damaged() ? "damaged" : "noAmmo", found.block.localizedName, found.tileX(), found.tileY());
        reportCooldown = 60f * 90f;
    }

    /** Раз в несколько минут подводит итог наблюдениям за производством и записывает его в «Сообщение». */
    public boolean analyse(AzariMod mod, boolean asked) {
        if (!asked) {
            boolean due = mod.monitor.watched >= 90 && (lastAnalysis == 0L || Time.timeSinceMillis(lastAnalysis) > 10 * 60 * 1000L);
            if (!due || project != null || !mod.progress.can(Task.production)) return false;
        }
        String text = mod.monitor.report(Math.max(1, mod.progress.of(Skill.eyesProduction)));
        if (text == null) return false;
        lastAnalysis = Time.millis();
        lastReport = Task.production;
        analysis = text;
        analysedAt = lastAnalysis;
        // доску обновляем всегда, чтобы отчёт был свежим, а пишем в чат, только если изменилось не одни цифры
        String facts = text.substring(text.indexOf('\n') + 1).replaceAll("[0-9.]+", "");
        boolean same = !asked && facts.equals(lastFacts);
        lastFacts = facts;

        Building board = reportPos == -1 ? null : world.build(reportPos);
        if (board != null && board.block == Blocks.message && board.team == unit.team) {
            board.configureAny(text);
            if (!same) mod.talker.report("reportReady", board.tileX(), board.tileY());
            return true;
        }
        Builder.Project note = project == null ? builder.note(unit, text) : null;
        if (note == null) {
            if (!same) mod.talker.report("reportNoRes");
            return true;
        }
        reportPos = Point2.pack(note.left.first().x, note.left.first().y);
        begin(mod, note);
        return true;
    }

    /** Ближайшая проблема, о которой не говорили последние пять минут. */
    private Building fresh(Seq<Building> list) {
        return list.min(b -> Time.timeSinceMillis(reported.get(b, 0L)) > 5 * 60 * 1000L, b -> unit.dst2(b));
    }

    /** Постройки из свежих докладов, чтобы обвести их на экране. */
    public void eachReported(arc.func.Cons<Building> cons) {
        reported.each((b, at) -> {
            if (b.isValid() && Time.timeSinceMillis(at) < 20000 && (b.damaged() || AzariMod.instance.scanner.stalled.contains(b) || AzariMod.instance.scanner.emptyTurrets.contains(b))) cons.get(b);
        });
    }

    public void reset() {
        builder.reset();
        reported.clear();
        reportPos = -1;
        project = null;
    }

    /** Просьба или собственное желание что-нибудь построить. */
    public boolean startProject(AzariMod mod) {
        if (project == null) {
            project = builder.plan(unit, mod.progress.can(Task.ammo));
            if (project == null) return false;
            builder.started(project);
            if (!project.note && !project.factory) mod.talker.report(project.turret ? "buildTurret" : "buildDrill");
        }
        pastime = Pastime.build;
        pastimeTime = 60f * 90f;
        stuckTime = 0f;
        thinkTime = 0f;
        return true;
    }

    public void stopProject() {
        ordered = false;
        project = null;
        unit.clearBuilding();
        pastimeTime = 0f;
    }

    /** Строит по блоку, как игрок: подлетает, ставит, летит дальше. */
    private void construct(AzariMod mod) {
        while (project != null && project.left.any()) {
            BuildPlan next = project.left.first();
            var tile = world.tile(next.x, next.y);
            if (tile != null && tile.build != null && tile.build.block == next.block && tile.build.team == unit.team) {
                project.left.remove(0);
                builder.mine.add(tile.pos());
                stuckTime = 0f;
                mod.gain(1);
            } else break;
        }
        if (project == null || project.left.isEmpty()) {
            if (project != null) {
                if (project.note) mod.talker.report("reportReady", Point2.x(reportPos), Point2.y(reportPos));
                else mod.talker.report(project.factory ? "factoryDone" : "buildDone");
            }
            finishProject();
            return;
        }
        BuildPlan next = project.left.first();
        if ((stuckTime += Time.delta) > 60f * 25f) {
            mod.talker.report("buildStuck");
            finishProject();
            return;
        }
        if (unit.buildPlan() == null || unit.buildPlan().x != next.x || unit.buildPlan().y != next.y) {
            unit.clearBuilding();
            unit.addBuild(new BuildPlan(next.x, next.y, next.rotation, next.block, next.config));
        }
        unit.updateBuilding = true;
        moveTo(next.tile(), 60f, 30f);
        if (next.tile() == null) finishProject();
    }

    private void finishProject() {
        ordered = false;
        project = null;
        unit.clearBuilding();
        buildCooldown = 60f * Mathf.random(60f, 120f);
        pastimeTime = 0f;
    }

    /** Игрок снёс то, что она построила. */
    public void removedByPlayer(int pos) {
        if (!builder.mine.remove(pos)) return;
        builder.rejected.add(pos);
        if (project != null) finishProject();
        AzariMod.instance.talker.report("buildRemoved");
    }

    private void supply(AzariMod mod) {
        Building core = unit.closestCore();
        if (core == null) return;
        int capacity = 10 * Math.max(1, mod.progress.of(Skill.supply));

        if (unit.stack.amount >= capacity || (unit.stack.amount > 0 && unit.stack.item != oreItem)) {
            unit.mineTile = null;
            moveTo(core, core.hitSize() / 2f + 40f, 30f);
            if (unit.within(core, core.hitSize() / 2f + 56f)) {
                deposit();
                mod.reward(Task.supply, 2);
            }
            return;
        }

        if ((mineSearchTime -= Time.delta) <= 0f || ore == null) {
            mineSearchTime = 120f;
            oreItem = neededOre();
            ore = oreItem == null ? null : indexer.findClosestOre(unit.x, unit.y, oreItem);
            if (ore != null && !unit.within(ore, 90f * tilesize)) ore = null;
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
            freeTime(mod);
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
        moveTo(core, core.hitSize() / 2f + 40f, 30f);
        if (!unit.within(core, core.hitSize() / 2f + 56f)) return;

        Item best = null;
        for (Item item : block.ammoTypes.keys()) {
            if (core.items.get(item) > RESERVE && (best == null || core.items.get(item) > core.items.get(best))) best = item;
        }
        if (best == null) { // нечем заряжать: не зацикливаемся на этой турели
            noAmmoUntil = Time.millis() + 30_000L;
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
            freeTime(mod);
            return;
        }
        moveTo(focus, 40f, 30f);
        if (unit.within(focus, 70f + focus.hitSize()) && !focus.isHealSuppressed()) {
            float share = 0.04f * Math.max(1, mod.progress.of(Skill.repair)) * (1f + 0.5f * (mod.progress.tier - 1)) / 60f;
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
                if (Scanner.sees(unit, plan.x * tilesize, plan.y * tilesize) && Build.validPlace(plan.block, unit.team, plan.x, plan.y, plan.rotation)) {
                    unit.addBuild(new BuildPlan(plan.x, plan.y, plan.rotation, plan.block, plan.config));
                }
            }
        }
        BuildPlan current = unit.buildPlan();
        if (current == null) {
            freeTime(mod);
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
        float range = (20 + 10 * mod.progress.of(Skill.fight) + 4 * (mod.progress.tier - 1)) * tilesize;
        return Units.closestTarget(unit.team, unit.x, unit.y, range, Unitc::isValid, b -> false);
    }

    private void fight(AzariMod mod) {
        Teamc enemy = enemyNear(mod);
        if (enemy == null) {
            unit.controlWeapons(false);
            freeTime(mod);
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
