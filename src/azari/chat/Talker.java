package azari.chat;

import arc.Core;
import arc.Events;
import arc.func.Cons;
import arc.math.Mathf;
import arc.struct.ObjectMap;
import arc.util.Strings;
import arc.util.Time;
import arc.util.Timer;
import azari.AzariMod;
import azari.Task;
import azari.ai.AzariAI;
import azari.ai.Scanner;
import mindustry.game.EventType.*;
import mindustry.gen.Building;
import mindustry.gen.Call;
import mindustry.gen.Player;
import mindustry.world.Block;

import static mindustry.Vars.*;

/** Голос Азари: отвечает в чате и иногда комментирует то, что видит. */
public class Talker {
    private static final String TAUGHT = "azari-phrases";
    /** Минимальная пауза между репликами по своей инициативе, в тиках. */
    private static final float QUIET = 60f * 45f;

    private final AzariMod mod;
    private final ObjectMap<String, String> taught = new ObjectMap<>();
    public final LLM llm = new LLM();
    private final Phrases phrases = loadPhrases();
    private long lastAsked;
    private float cooldown, watchTime;
    private String lastHeard = "";
    private long lastHeardAt;
    private int lastEnemies;

    /** Последняя реплика: рисуется над головой. */
    public String bubble = "";
    public float bubbleTime;
    /** Сюда реплики попадают в одиночной игре (свой чат мода). */
    public Cons<String> localChat = line -> {};

    public Talker(AzariMod mod) {
        this.mod = mod;
        load();

        // на хосте сообщения приходят из обычного чата игры
        Events.on(PlayerChatEvent.class, e -> {
            if (AzariMod.stopped || !net.server() || e.message == null || !Intents.mentions(e.message)) return;
            hear(e.message, e.player);
        });
        Events.on(BlockDestroyEvent.class, e -> {
            Building b = e.tile.build;
            if (b != null && b.team == mod.team() && sees(b.x, b.y)) remark("destroyed", 0.5f, b.block.localizedName);
        });
        Events.on(WaveEvent.class, e -> remark("wave", 0.7f, state.wave));
    }

    public void reset() {
        cooldown = 60f * 20f;
        bubbleTime = 0f;
        lastEnemies = 0;
    }

    private boolean sees(float x, float y) {
        return mod.companion != null && Scanner.sees(mod.companion, x, y);
    }

    /** Игрок что-то построил или сломал у неё на глазах. */
    public void sawBuild(Block block, float x, float y, boolean breaking) {
        if (sees(x, y)) remark(breaking ? "youBreak" : "youBuild", 0.25f, block.localizedName);
    }

    public void update() {
        cooldown -= Time.delta;
        bubbleTime -= Time.delta;
        if ((watchTime -= Time.delta) > 0f || cooldown > 0f || mod.companion == null) return;
        watchTime = 60f * 6f;

        var scan = mod.scanner;
        int enemies = scan.enemies;
        if (enemies > 0 && lastEnemies == 0) remark("enemies", 0.9f, enemies);
        lastEnemies = enemies;

        if (player == null || player.dead() || !sees(player.x, player.y)) return;
        var u = player.unit();
        if (u.mineTile != null && u.mineTile.drop() != null) remark("youMine", 0.2f, u.mineTile.drop().localizedName);
        else if (u.isShooting && !u.activelyBuilding()) remark("youShoot", 0.2f);
        else if (mod.companion.within(player, 80f)) remark("together", 0.05f);
    }

    /** Реплика по своей инициативе: не всегда и не слишком часто. */
    public void remark(String id, float chance, Object... args) {
        if (AzariMod.stopped || cooldown > 0f || mod.companion == null || !state.isGame() || !Core.settings.getBool("azari-talk", true)) return;
        if (!Mathf.chance(chance)) return;
        say(line(id, args));
    }

    /** Случайный вариант фразы из перевода; варианты разделены знаком |. */
    public String line(String id, Object... args) {
        // по-русски — большой набор из файла, на других языках — короткий из перевода
        String text = Core.settings.getString("locale", "default").startsWith("ru") || (Core.settings.getString("locale", "default").equals("default") && java.util.Locale.getDefault().getLanguage().equals("ru"))
                ? phrases.random(id) : null;
        if (text == null) {
            String[] variants = Core.bundle.get("azari.say." + id).split("\\|");
            text = variants[Mathf.random(variants.length - 1)];
        }
        for (int i = 0; i < args.length; i++) text = text.replace("{" + i + "}", String.valueOf(args[i]));
        return text;
    }

    private static Phrases loadPhrases() {
        try (var in = Talker.class.getResourceAsStream("/phrases/ru.txt")) {
            return new Phrases(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            arc.util.Log.err("[Azari] phrases", e);
            return new Phrases("");
        }
    }

    /** Ответ на реплику игрока: от ИИ, если он настроен, иначе заготовленный. */
    private void answer(String text, Player from, String scripted) {
        if (!llm.ready() || llm.busy || Time.timeSinceMillis(lastAsked) < 3000) {
            reply(scripted);
            return;
        }
        lastAsked = Time.millis();
        String name = from != null ? Strings.stripColors(from.name) : Core.settings.getString("name", "");
        llm.ask(prompt(scripted), (name.isEmpty() ? "" : name + ": ") + text,
                said -> {
                    if (!AzariMod.stopped && state.isGame()) say(said);
                },
                error -> {
                    if (!AzariMod.stopped && state.isGame()) say(scripted);
                });
    }

    /** Кто такая Азари и что она сейчас видит. */
    private String prompt(String scripted) {
        AzariAI ai = mod.ai();
        var scan = mod.scanner;
        var core = mod.team().core();
        StringBuilder items = new StringBuilder();
        if (core != null) content.items().each(i -> {
            if (core.items.get(i) > 0) items.append(i.localizedName).append(' ').append(core.items.get(i)).append(", ");
        });
        return Core.bundle.format("azari.ai.system",
                ai == null ? "?" : ai.describe(), ai == null ? 100 : (int) (ai.mind.energy * 100), mod.progress.level(),
                scan.stalled.size, scan.emptyTurrets.size, scan.damaged.size, scan.enemies, state.wave,
                items.length() == 0 ? "-" : items.toString(), scripted);
    }

    /** Сообщение по делу: проблема или собственная стройка. Паузу болтовни не ждёт. */
    public void report(String id, Object... args) {
        if (AzariMod.stopped || mod.companion == null || !state.isGame() || !Core.settings.getBool("azari-talk", true)) return;
        say(line(id, args));
    }

    public void say(String text) {
        cooldown = QUIET;
        bubble = text;
        bubbleTime = 60f * 5f;
        String message = "[#57cdbe]Azari[white]: " + text;
        if (net.server()) Call.sendMessage(message);
        else if (!headless) localChat.get(message);
    }

    /** Отвечает с паузой, как будто печатает. */
    public void reply(String text) {
        Timer.schedule(() -> Core.app.post(() -> {
            if (!AzariMod.stopped && state.isGame()) say(text);
        }), Mathf.random(0.8f, 2f));
    }

    public void hear(String raw, Player from) {
        String text = Strings.stripColors(raw).trim();
        // на хосте одно сообщение может прийти дважды
        if (text.equals(lastHeard) && Time.timeSinceMillis(lastHeardAt) < 500) return;
        lastHeard = text;
        lastHeardAt = Time.millis();

        AzariAI ai = mod.ai();
        if (ai == null) return;
        // приказывать и учить может только хозяин игры
        boolean owner = from == null || from == player;
        String known = taught.get(Intents.normalize(text));
        if (known != null) {
            reply(known);
            return;
        }

        switch (Intents.match(text)) {
            case teach -> {
                if (!owner) return;
                String[] lesson = Intents.lesson(text);
                if (taught.size >= 100 && !taught.containsKey(lesson[0])) {
                    reply(line("memoryFull"));
                    return;
                }
                taught.put(lesson[0], lesson[1].length() > 150 ? lesson[1].substring(0, 150) : lesson[1]);
                save();
                reply(line("learned"));
            }
            case follow -> answer(text, from, !owner ? line("notYou") : ai.askFollow() ? line("follow") : line("tooTired"));
            case free -> {
                if (!owner) return;
                ai.release();
                answer(text, from, line("free"));
            }
            case build -> {
                if (!owner) return;
                Core.settings.put("azari-build", true);
                answer(text, from, ai.startProject(mod) ? line("willBuild") : line("cantBuild"));
            }
            case stopBuild -> {
                if (!owner) return;
                Core.settings.put("azari-build", false);
                ai.stopProject();
                answer(text, from, line("noBuild"));
            }
            case doing -> answer(text, from, line("doing", ai.describe()));
            case where -> answer(text, from, line("where", mod.companion.tileX(), mod.companion.tileY()));
            case see -> answer(text, from, line("see", mod.scanner.stalled.size, mod.scanner.emptyTurrets.size, mod.scanner.damaged.size, mod.scanner.enemies));
            case howAreYou -> answer(text, from, line(ai.mind.energy < 0.3f ? "tired" : ai.mind.curiosity > 0.8f ? "curious" : "fine"));
            case level -> answer(text, from, line("level", mod.progress.level(), mod.progress.points()));
            case who -> answer(text, from, line("who"));
            case thanks -> answer(text, from, line("welcome"));
            case praise, scold -> {
                if (!owner) return;
                boolean good = Intents.match(text) == Intents.Intent.praise;
                Task rated = ai.task != Task.follow ? ai.task : ai.lastReport;
                if (rated != null) for (int i = 0; i < 4; i++) mod.teach(rated, good ? 1f : 0f, 1f);
                answer(text, from, line(good ? "praised" : "scolded"));
            }
            case help -> answer(text, from, line("help"));
            case bye -> answer(text, from, line("bye"));
            case greet -> answer(text, from, line("greet"));
            default -> answer(text, from, line("unknown"));
        }
    }

    private void load() {
        for (String row : Core.settings.getString(TAUGHT, "").split("\n")) {
            int tab = row.indexOf('\t');
            if (tab > 0) taught.put(row.substring(0, tab), row.substring(tab + 1));
        }
    }

    private void save() {
        StringBuilder out = new StringBuilder();
        taught.each((k, v) -> out.append(k).append('\t').append(v.replace('\n', ' ')).append('\n'));
        Core.settings.put(TAUGHT, out.toString());
    }

    public void forget() {
        taught.clear();
        save();
    }
}
