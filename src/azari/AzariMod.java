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
import azari.ai.Observer;
import azari.ai.Scanner;
import azari.chat.Talker;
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
    public Unit companion;

    private float window, passive, spawnDelay, saveTime, toastCooldown;
    private float[] features;
    private Task lastAdvised;
    private int lastLevel;

    @Override
    public void loadContent() {
        companionType = new UnitType("companion") {{
            constructor = UnitEntity::create;
            controller = u -> new AzariAI();
            flying = true;
            lowAltitude = true;
            speed = 2.6f;
            accel = 0.08f;
            drag = 0.05f;
            rotateSpeed = 12f;
            health = 200f;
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

            weapons.add(new Weapon() {{
                x = 0f;
                y = 2f;
                mirror = false;
                reload = 25f;
                bullet = new BasicBulletType(3f, 9f) {{
                    lifetime = 50f;
                    buildingDamageMultiplier = 0.1f;
                }};
            }});
        }};
    }

    @Override
    public void init() {
        instance = this;
        progress.load();
        lastLevel = progress.level();
        String version = mods.getMod(AzariMod.class).meta.version;
        updater = new Updater(version);
        talker = new Talker(this);
        if (!headless) ui = new AzariUI(this);

        Events.on(WorldLoadEvent.class, e -> {
            observer.reset();
            features = null;
            window = 0f;
            spawnDelay = 60f;
            companion = null;
            talker.reset();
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
            talker.sawBuild(block, e.tile.worldx(), e.tile.worldy(), true);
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

    private void update() {
        // на чужом сервере мод ничего не меняет в мире
        if (stopped || !state.isGame() || state.isPaused() || state.isEditor() || net.client()) return;

        if ((spawnDelay -= Time.delta) > 0f) return;
        keepCompanion();
        if (companion == null) return;

        observer.watch();
        talker.update();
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
        toastCooldown -= Time.delta;
    }

    private void keepCompanion() {
        if (companion != null && companion.isValid() && companion.team == team()) return;
        companion = null;
        // копии из сохранения карты убираем, чтобы Азари был один
        Groups.unit.copy(new arc.struct.Seq<>()).each(u -> u.type == companionType, Unitc::remove);
        var core = team().core();
        if (core == null) return;
        companion = companionType.spawn(team(), core.x + 16f, core.y + 16f);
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

    /** Азари заметил проблему и говорит о ней, не слишком часто. */
    public void noticed(Building b, Task task) {
        lastAdvised = task;
        gain(1);
        if (headless || toastCooldown > 0f) return;
        toastCooldown = 1200f;
        String key = task == Task.production ? "azari.alert.production" : b.damaged() ? "azari.alert.damaged" : "azari.alert.ammo";
        ui.toast(Core.bundle.format(key, b.block.localizedName, b.tileX(), b.tileY()));
    }

    /** Имя над головой, как у игрока, и последняя реплика. */
    private void drawName() {
        Font font = Fonts.outline;
        boolean ints = font.usesIntegerPositions();
        font.setUseIntegerPositions(false);
        font.getData().setScale(0.25f / arc.scene.ui.layout.Scl.scl(1f));
        Draw.z(Layer.playerName);
        font.setColor(Color.valueOf("57cdbe"));
        font.draw("Azari", companion.x, companion.y + 11f, Align.center);
        if (talker.bubbleTime > 0f) {
            font.setColor(Color.white);
            font.draw(talker.bubble, companion.x - 60f, companion.y + 22f, 120f, Align.center, true);
        }
        font.getData().setScale(1f);
        font.setColor(Color.white);
        font.setUseIntegerPositions(ints);
        Draw.reset();
    }

    private void draw() {
        AzariAI ai = ai();
        if (stopped || ai == null || !state.isGame()) return;
        drawName();
        if (ai.task != Task.production && ai.task != Task.defense) return;

        // уровень «надзора» задаёт, сколько проблем обводить сразу
        int level = progress.of(ai.task == Task.production ? Skill.eyesProduction : Skill.eyesDefense);
        var list = ai.task == Task.production ? scanner.stalled : scanner.emptyTurrets.any() ? scanner.emptyTurrets : scanner.damaged;
        Color color = ai.task == Task.production ? Pal.accent : Pal.remove;

        Draw.z(Layer.overlayUI);
        for (int i = 0; i < Math.min(level * 2 - 1 + (level == 3 ? 1 : 0), list.size); i++) {
            Building b = list.get(i);
            if (!b.isValid()) continue;
            Lines.stroke(1.5f, color);
            Lines.square(b.x, b.y, b.hitSize() / 2f + 2f + arc.math.Mathf.absin(6f, 2f), 45f);
        }
        Draw.reset();
    }
}
