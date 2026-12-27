package azari;

import arc.Core;
import arc.Events;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Lines;
import arc.graphics.g2d.Font;
import arc.util.Align;
import mindustry.ui.Fonts;
import arc.util.Time;
import azari.ai.AzariAI;
import azari.ai.Monitor;
import azari.ai.Observer;
import azari.ai.Scanner;
import azari.chat.Talker;
import azari.social.Bond;
import azari.social.Leash;
import azari.social.Net;
import azari.ui.AzariUI;
import azari.update.Updater;
import mindustry.entities.bullet.BasicBulletType;
import mindustry.game.EventType.*;
import mindustry.game.Team;
import mindustry.gen.*;
import mindustry.graphics.Layer;
import mindustry.graphics.Pal;
import mindustry.mod.Mod;
import mindustry.type.UnitType;
import mindustry.type.Weapon;

import static mindustry.Vars.*;

public class AzariMod extends Mod {
    /** Окно наблюдения за игроком, в тиках (60 = 1 с). */
    private static final float WINDOW = 300f;

    public static AzariMod instance;
    public static UnitType companionType;
    /** true после установки обновления: старый код больше ничего не делает до перезапуска. */
    public static boolean stopped;

    public final Progress progress = new Progress();
    public final Observer observer = new Observer();
    public final Scanner scanner = new Scanner();
    public Updater updater;
    public AzariUI ui;
    public Talker talker;
    public final Bond bond = new Bond();
    public final Leash leash = new Leash();
    private float bondTime, netTime, sampleTime;
    public final Monitor monitor = new Monitor();
    public Unit companion;

    private float window, passive, spawnDelay, saveTime;
    private float[] features;
    private int lastLevel;

    @Override
    public void loadContent() {
        Look.load();
        companionType = new UnitType("companion") {
            @Override
            public void update(Unit unit) {
                super.update(unit);
                Look.update(unit);
            }

            @Override
            public void draw(Unit unit) {
                super.draw(unit);
                Look.drawHat(unit);
            }
        {
            constructor = UnitEntity::create;
            controller = u -> new AzariAI();
            flying = true;
            lowAltitude = true;
            speed = 2.6f;
            accel = 0.08f;
            drag = 0.05f;
            rotateSpeed = 12f;
            health = 200f;
            // на миникарте и большой карте её не видно
            drawMinimap = false;
            hitSize = 8f;
            engineOffset = 6f;
            itemCapacity = 30;
            mineTier = 1;
            mineSpeed = 3.5f;
            buildSpeed = 0.6f;
            fogRadius = 0f;
            // помощник, а не боевая единица: в него не стреляют и им нельзя управлять
            isEnemy = false;
            useUnitCap = false;
            targetable = false;
            hittable = false;
            playerControllable = false;
            logicControllable = false;
            allowedInPayloads = false;
            createWreck = false;
            createScorch = false;
            hidden = true;
            alwaysUnlocked = true;
            engineColor = Look.TEAL;
            trailColor = Look.TEAL;
            trailLength = 7;

            weapons.add(new Weapon() {{
                x = 0f;
                y = 2f;
                mirror = false;
                reload = 25f;
                bullet = new BasicBulletType(3f, 9f) {{
                    lifetime = 50f;
                    buildingDamageMultiplier = 0.1f;
                    frontColor = Color.white;
                    backColor = trailColor = Look.TEAL;
                    hitColor = Look.TEAL;
                }};
            }});
        }};
    }

    @Override
    public void init() {
        instance = this;
        scanner.monitor = monitor;
        progress.load();
        lastLevel = progress.level();
        String version = mods.getMod(AzariMod.class).meta.version;
        updater = new Updater(version);
        talker = new Talker(this);
        bond.seed(progress.xp);
        Net.register(this);
        if (!headless) ui = new AzariUI(this);

        Events.on(WorldLoadEvent.class, e -> {
            observer.reset();
            features = null;
            window = 0f;
            spawnDelay = 60f;
            companion = null;
            talker.reset();
            leash.reset();
            monitor.reset();
            netTime = 60f * 2f;
            talker.llm.forget();
        });
        Events.on(BlockBuildEndEvent.class, e -> {
            if (stopped || headless || player == null || e.unit == null || e.unit != player.unit() || e.tile.block() == null) return;
            if (!e.breaking) observer.built(e.tile.block());
            if (!e.breaking) talker.sawBuild(e.tile.block(), e.tile.worldx(), e.tile.worldy(), false);
        });
        Events.on(BlockBuildBeginEvent.class, e -> {
            if (stopped || !e.breaking || headless || player == null || e.unit == null || e.unit != player.unit()) return;
            var block = e.tile.build instanceof mindustry.world.blocks.ConstructBlock.ConstructBuild c ? c.current : e.tile.block();
            AzariAI ai = ai();
            if (ai != null && ai.builder.mine.contains(e.tile.pos())) {
                // прочитанный отчёт убрать — не обида
                if (e.tile.block() != mindustry.content.Blocks.message) bond.change(null, -120f);
                ai.removedByPlayer(e.tile.pos());
            }
            else talker.sawBuild(block, e.tile.worldx(), e.tile.worldy(), true);
        });
        Events.on(StateChangeEvent.class, e -> {
            if (!stopped) progress.save();
        });
        Events.run(Trigger.update, this::update);
        Events.run(Trigger.draw, this::draw);
    }

    public Team team() {
        return headless || player == null ? state.rules.defaultTeam : player.team();
    }

    public AzariAI ai() {
        return companion != null && companion.isValid() && companion.controller() instanceof AzariAI a ? a : null;
    }

    /** Время вместе копится и у гостя; он же сообщает своё отношение хосту. */
    private void together() {
        if (headless || !state.isGame() || state.isPaused() || state.isEditor()) return;
        if ((bondTime += Time.delta) >= 60f) {
            bondTime = 0f;
            bond.addOwn(1f);
        }
        if (net.client() && (netTime -= Time.delta) <= 0f) {
            // первое сообщение может уйти раньше, чем хост нас примет, поэтому повторяем часто
            netTime = 60f * 5f;
            Net.sendBond(bond.own());
        }
        if (net.client()) talker.bubbleTime -= Time.delta;
    }

    private void update() {
        if (!stopped) together();
        // на чужом сервере мод ничего не меняет в мире
        if (stopped || !state.isGame() || state.isPaused() || state.isEditor() || net.client()) return;

        if ((spawnDelay -= Time.delta) > 0f) return;
        keepCompanion();
        if (companion == null) return;

        observer.watch();
        talker.update();
        if ((sampleTime += Time.delta) >= 120f) {
            sampleTime = 0f;
            monitor.sample(team(), companion);
        }
        leash.update(this);
        if (features == null) {
            scanner.scan(team(), companion);
            features = observer.features(team(), scanner);
        }

        if ((window += Time.delta) >= WINDOW) {
            window = 0f;
            scanner.scan(team(), companion);
            if (observer.finishWindow(progress.brain, features)) gain(4);
            features = observer.features(team(), scanner);
        }
        if ((passive += Time.delta) >= 600f) {
            passive = 0f;
            gain(1);
        }
        if ((saveTime += Time.delta) >= 3600f) {
            saveTime = 0f;
            progress.save();
        }
    }

    private void keepCompanion() {
        if (companion != null && companion.isValid() && companion.team == team()) return;
        companion = null;
        // копии из сохранения карты убираем, чтобы Азари был один
        Groups.unit.copy(new arc.struct.Seq<>()).each(u -> u.type == companionType, Unitc::remove);
        var core = team().core();
        if (core == null) return;
        companion = companionType.spawn(team(), core.x + 16f, core.y + 16f);
        if (!headless) Look.appear.at(companion.x, companion.y);
        talker.reply(talker.line("join"));
    }

    public void gain(int amount) {
        progress.xp += amount;
        int level = progress.level();
        if (level > lastLevel) {
            lastLevel = level;
            progress.save();
            if (!headless) ui.toast(Core.bundle.format("azari.levelup", level));
        }
    }

    /** Дело принесло пользу: опыт и небольшое подкрепление сети. */
    public void reward(Task task, int xp) {
        gain(xp);
        teach(task, 1f, 0.5f);
    }

    /** Подсказать сети: в нынешней обстановке это дело хорошее (1) или плохое (0). */
    public void teach(Task task, float value, float strength) {
        if (!state.isGame() || task == Task.follow) return;
        float[] target = new float[azari.ai.Brain.OUTPUTS], weight = new float[azari.ai.Brain.OUTPUTS];
        target[task.ordinal()] = value;
        weight[task.ordinal()] = strength;
        progress.brain.learn(observer.features(team(), scanner), target, weight);
    }

    /** За замеченную проблему немного опыта. */
    public void noticed(Building b) {
        gain(1);
    }

    /** Имя над головой, как у игрока, и последняя реплика. */
    private void drawName(Unit who) {
        Font font = Fonts.outline;
        boolean ints = font.usesIntegerPositions();
        font.setUseIntegerPositions(false);
        font.getData().setScale(0.25f / arc.scene.ui.layout.Scl.scl(1f));
        Draw.z(Layer.playerName);
        font.setColor(Color.valueOf("57cdbe"));
        font.draw("Azari", who.x, who.y + 11f, Align.center);
        if (talker.bubbleTime > 0f) {
            font.setColor(Color.white);
            font.draw(talker.bubble, who.x - 60f, who.y + 22f, 120f, Align.center, true);
        }
        font.getData().setScale(1f);
        font.setColor(Color.white);
        font.setUseIntegerPositions(ints);
        Draw.reset();
    }

    private void draw() {
        AzariAI ai = ai();
        if (stopped || !state.isGame()) return;
        // у гостя своей Азари нет: подписываем ту, что ведёт хост
        Unit shown = net.client() ? Groups.unit.find(u -> u.type == companionType) : companion;
        if (shown != null && shown.isValid()) drawName(shown);
        if (ai == null) return;
        // обводит то, о чём только что сообщила
        Draw.z(Layer.overlayUI);
        ai.eachReported(b -> {
            Lines.stroke(1.5f, b.damaged() ? Pal.remove : Pal.accent);
            Lines.square(b.x, b.y, b.hitSize() / 2f + 2f + arc.math.Mathf.absin(6f, 2f), 45f);
        });
        Draw.reset();
    }
}
