package azari;

/** Дела компаньона. Порядок совпадает с выходами нейросети. */
public enum Task {
    production, defense, supply, ammo, repair, rebuild, fight, follow;

    public String title() {
        return arc.Core.bundle.get("azari.task." + name());
    }
}
