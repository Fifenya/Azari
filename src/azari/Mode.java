package azari;

import arc.Core;

import static mindustry.Vars.state;

/** Режим мира и то, как он меняет поведение Азари. */
public enum Mode {
    survival, attack, sandbox, pvp, campaign;

    public static Mode current() {
        if (state.rules.pvp) return pvp;
        if (state.isCampaign()) return campaign;
        if (state.rules.infiniteResources) return sandbox;
        return state.rules.attackMode ? attack : survival;
    }

    public String title() {
        return Core.bundle.get("azari.mode." + name());
    }

    /** В песочнице и PvP без просьбы ничего не строит: не захламляет и не играет за игрока. */
    public boolean buildsOnHerOwn() {
        return this != sandbox && this != pvp;
    }

    /** Сколько каждого ресурса оставлять в ядре при собственных стройках. */
    public int reserve() {
        return this == campaign ? 200 : 100;
    }
}
