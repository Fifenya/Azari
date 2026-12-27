package azari;

import arc.Core;
import arc.util.Log;
import azari.ai.Brain;

import java.io.*;

/** Опыт, навыки и веса сети. Хранятся в настройках игры и растут от карты к карте. */
public class Progress {
    private static final String KEY = "azari-save";
    private static final int FORMAT = 1;

    public final Brain brain = new Brain(System.nanoTime());
    public final int[] levels = new int[Skill.values().length];
    public int xp;
    /** Поколение Азари, 1..5. */
    public int tier = 1;

    public static int xpForLevel(int level) {
        return 10 * level * (level + 3); // 40, 100, 180, 280...
    }

    public int level() {
        int level = 0;
        while (xp >= xpForLevel(level + 1)) level++;
        return level;
    }

    public int points() {
        int spent = 0;
        for (Skill s : Skill.values()) spent += levels[s.ordinal()] * s.cost;
        return level() - spent;
    }

    public int of(Skill skill) {
        return levels[skill.ordinal()];
    }

    public boolean unlocked(Skill skill) {
        if (skill.requires.length == 0) return true;
        for (Skill s : skill.requires) if (of(s) > 0) return true;
        return false;
    }

    public boolean canUpgrade(Skill skill) {
        return unlocked(skill) && of(skill) < Skill.MAX_LEVEL && points() >= skill.cost;
    }

    public boolean upgrade(Skill skill) {
        if (!canUpgrade(skill)) return false;
        levels[skill.ordinal()]++;
        save();
        return true;
    }

    /** Может ли компаньон заниматься этим делом. Следовать за игроком можно всегда. */
    public boolean can(Task task) {
        if (task == Task.follow) return true;
        for (Skill s : Skill.values()) if (s.task == task) return of(s) > 0;
        return false;
    }

    public void save() {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(FORMAT);
            out.writeInt(xp);
            out.writeInt(levels.length);
            for (int v : levels) out.writeInt(v);
            brain.write(out);
            out.writeInt(tier);
            Core.settings.put(KEY, bytes.toByteArray());
        } catch (IOException e) {
            Log.err("[Azari] save failed", e);
        }
    }

    public void load() {
        byte[] data = Core.settings.getBytes(KEY);
        if (data == null) return;
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
            if (in.readInt() != FORMAT) return;
            xp = in.readInt();
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                int v = in.readInt();
                if (i < levels.length) levels[i] = v;
            }
            brain.read(in);
            // в сохранениях до 1.6 поколения нет
            if (in.available() >= 4) tier = Math.max(1, Math.min(Content.TIERS, in.readInt()));
        } catch (IOException e) {
            Log.err("[Azari] load failed", e);
        }
    }

    public void reset() {
        xp = 0;
        tier = 1;
        java.util.Arrays.fill(levels, 0);
        brain.reset();
        save();
    }
}
