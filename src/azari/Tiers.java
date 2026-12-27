package azari;

import arc.Core;

/** Что нужно от самой Азари, чтобы перейти на следующее поколение. */
public class Tiers {
    private static final int[] LEVEL = {0, 0, 5, 10, 16, 24};

    private static Object[] skills(int tier) {
        return switch (tier) {
            case 2 -> new Object[]{Skill.eyesDefense, 1, Skill.repair, 1, Skill.swift, 1};
            case 3 -> new Object[]{Skill.supply, 2, Skill.repair, 2, Skill.fight, 1};
            case 4 -> new Object[]{Skill.fight, 2, Skill.rebuild, 2, Skill.swift, 2};
            default -> new Object[]{Skill.fight, 3, Skill.repair, 3, Skill.rebuild, 3};
        };
    }

    /** Чего не хватает до поколения; пустая строка — всё готово. */
    public static String lacking(Progress progress, int tier) {
        StringBuilder out = new StringBuilder();
        if (progress.level() < LEVEL[tier]) out.append(Core.bundle.format("azari.needLevel", LEVEL[tier]));
        Object[] need = skills(tier);
        for (int i = 0; i < need.length; i += 2) {
            Skill s = (Skill) need[i];
            int level = (Integer) need[i + 1];
            if (progress.of(s) < level) out.append(out.length() == 0 ? "" : ", ").append(s.title()).append(' ').append(level);
        }
        return out.toString();
    }
}
