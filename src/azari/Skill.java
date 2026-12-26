package azari;

import arc.Core;

/** Древо навыков: каждый открывает дело и усиливается до 3 уровня. */
public enum Skill {
    eyesProduction(Task.production, 1),
    eyesDefense(Task.defense, 1),
    supply(Task.supply, 1, eyesProduction),
    ammo(Task.ammo, 1, eyesDefense),
    repair(Task.repair, 1, eyesProduction, eyesDefense),
    rebuild(Task.rebuild, 2, repair),
    fight(Task.fight, 2, ammo),
    swift(null, 1, eyesProduction, eyesDefense);

    public static final int MAX_LEVEL = 3;

    public final Task task;
    public final int cost;
    /** Достаточно любого из этих навыков. */
    public final Skill[] requires;

    Skill(Task task, int cost, Skill... requires) {
        this.task = task;
        this.cost = cost;
        this.requires = requires;
    }

    public String title() {
        return Core.bundle.get("azari.skill." + name());
    }

    public String description() {
        return Core.bundle.get("azari.skill." + name() + ".description");
    }
}
